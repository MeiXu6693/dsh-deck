package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.cap.sandbox.SharedAppineRuntime
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.settings.NetProxyStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.core.net.NetProxy
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject

/** Install the selected npm release using Node and npm inside the Appine store. */
internal class HarnessNpmInstaller(private val context: Context) {
    enum class Phase { Preparing, Installing, Done }

    suspend fun resolveVersion(channel: HarnessChannel): String = resolveTaggedVersion(PACKUMENT, channel.tag)

    suspend fun resolvePluginVersion(name: String): String {
        require(name in HarnessPluginBootstrap.names)
        return resolveTaggedVersion("${MirrorRoute.NPM_OFFICIAL}/$name", "latest")
    }

    private suspend fun resolveTaggedVersion(packument: String, tag: String): String = withContext(Dispatchers.IO) {
        MirrorRoute.first(MirrorRoute.candidates(packument, policy = MirrorRoute.Policy.Npm)) { url ->
            openSmall(url).use { response ->
                check(response.isSuccessful) { "npm registry HTTP " + response.code }
                val body = checkNotNull(response.body).string()
                val version = JSONObject(body).getJSONObject("dist-tags").getString(tag)
                check(VERSION.matches(version)) { "Invalid npm dist-tag version" }
                android.util.Log.i(TAG, "npm metadata source=${response.request.url.host}, version=$version")
                version
            }
        }
    }

    suspend fun install(channel: HarnessChannel, onPhase: (Phase, NpmInstallProgress) -> Unit): String =
        install(channel, resolveVersion(channel), onPhase = onPhase)

    suspend fun install(
        channel: HarnessChannel,
        version: String,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ): String = installLock.withLock {
        require(DshInstall.version.matches(version))
        onPhase(Phase.Preparing, NpmInstallProgress())
        RuntimePreparer.ensure(context, retryFailed = true)?.join()
        withContext(Dispatchers.IO) {
            val dirs = SandboxDirs(context)
            val runtime = HarnessRuntime(context)
            val status = SandboxState.get(context).status.value
            check(status is SandboxStatus.Ready && status.network) { "Appine requires network access for npm" }
            dirs.tree.shared {
                val generation = checkNotNull(runtime.generation()) { "Appine base is not ready" }
                val active = runtime.activeIdentity
                if (active?.version == version) {
                    runtime.recordChannel(active, channel)
                } else {
                    val id = UUID.randomUUID().toString().replace("-", "")
                    val root = "/opt/deck-releases/$id"
                    val guest = SharedAppineRuntime
                    val store = dirs.rootfs
                    val configuredProxy = NetProxyStore.get(context).get()
                    val env = AppineEnvironment.base(
                        home = "$root/.home", network = false,
                        extra = mapOf("DSH_HOME" to "$root/.check"),
                    )
                    val dns = AndroidSandbox(context, SandboxState.get(context)).harnessDns()
                    guest.writeFile(store, "/etc/resolv.conf", dns.joinToString("") { "nameserver $it\n" }.encodeToByteArray(), 420)
                    onPhase(Phase.Installing, NpmInstallProgress())
                    val archive = npmArchive()
                    guest.writeFile(store, "$root/npm.tgz", archive)
                    val bootstrap = guest.run(store, listOf("/bin/sh", "-c", DshInstall.unpack), root, env, 60_000)
                    check(!bootstrap.timedOut && bootstrap.exitCode == 0 &&
                        bootstrap.output.decodeToString().trim() == "11.21.3") { "npm CLI preparation failed" }
                    guest.writeFile(store, "$root/package.json", DshInstall.manifest(version))
                    // npm verifies tarball integrity. Do not run dependency install scripts or
                    // forward profile credentials. A failed attempt cannot select this directory.
                    MirrorRoute.first(MirrorRoute.npmRegistries()) { registry ->
                        val progress = NpmFetchLog(registry)
                        onPhase(Phase.Installing, progress.snapshot(0))
                        val npmEnv = AppineEnvironment.base(
                            home = "$root/.home", network = true, proxy = DshInstall.proxy(configuredProxy, registry),
                            extra = mapOf("npm_config_cache" to "/var/cache/deck-npm", "DSH_HOME" to "$root/.check"),
                        )
                        val outcome = guest.run(store, DshInstall.npm(registry), root, npmEnv, 900_000) { line ->
                            if (progress.record(line)) onPhase(Phase.Installing, progress.snapshot(0))
                        }
                        check(!outcome.timedOut && outcome.exitCode == 0) {
                            "npm install failed (exit " + outcome.exitCode + ", timeout=" + outcome.timedOut + ")"
                        }
                    }
                    onPhase(Phase.Preparing, NpmInstallProgress())
                    val validation = guest.run(store, listOf("/usr/bin/node", "-e", DshInstall.verify, version,
                        BundledRuntime.KOFFI_VERSION), root, env, 60_000)
                    check(!validation.timedOut && validation.exitCode == 0) { "DSH package validation failed (exit " + validation.exitCode + ")" }
                    val cli = guest.run(store, listOf("/usr/bin/node", "node_modules/@deepseek-ai/dsh/lib/bin.js",
                        "--profile", "web", "--dump-config"), root, env, 90_000)
                    check(!cli.timedOut && cli.exitCode == 0 && cli.output.isNotEmpty()) { "DSH Web configuration check failed" }
                    val digest = checkNotNull(guest.readFile(store, "$root/verified.sha256")).decodeToString()
                    currentCoroutineContext().ensureActive()
                    runtime.activate(DshSelection(generation, id, HarnessRuntimeIdentity(version, digest, channel)))
                }
                HarnessSettings(context).updateChannel = channel
                onPhase(Phase.Done, NpmInstallProgress())
                version
            }
        }
    }

    /**
     * Stage one plugin with the bundled pnpm through the Appine guest runtime, then let the
     * existing host bootstrap place it into the active runtime and Web profile.
     */
    suspend fun updatePlugin(
        runtime: File,
        name: String,
        version: String,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ) {
        require(name in HarnessPluginBootstrap.names && VERSION.matches(version))
        RuntimePreparer.ensure(context, retryFailed = true)?.join()
        throw IllegalStateException(
            "Plugin package installation must run through the DSH plugin page inside the Appine guest; " +
                "the fixed single-APK runtime is not mutated from the Android host.",
        )
    }

    /** Retrieve the pinned npm CLI only after selection. Never trust an unverified archive. */
    private suspend fun npmArchive(): ByteArray = MirrorRoute.first(MirrorRoute.npmRegistries()) { registry ->
        openSmall(registry + DshInstall.NPM_PATH).use { response ->
            check(response.isSuccessful) { "npm CLI download failed (HTTP " + response.code + ")" }
            val bytes = java.io.ByteArrayOutputStream()
            checkNotNull(response.body).byteStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    check(bytes.size() + n <= 12 * 1024 * 1024) { "npm CLI exceeds size limit" }
                    bytes.write(buf, 0, n)
                }
            }
            val archive = bytes.toByteArray()
            check(MessageDigest.isEqual(MessageDigest.getInstance("SHA-512").digest(archive),
                Base64.getDecoder().decode(DshInstall.NPM_SHA512))) { "npm CLI checksum mismatch" }
            archive
        }
    }

    private val configuredHttp by lazy { NetProxy.shared.client(http.newBuilder()) }

    private fun openSmall(url: String): okhttp3.Response {
        val request = Request.Builder().url(url).build()
        val client = if (NetProxyStore.get(context).get().isBlank()) http else configuredHttp
        return client.newCall(request).execute()
    }

    private companion object {
        val installLock = Mutex()
        val VERSION = DshInstall.version
        const val PACKUMENT = MirrorRoute.NPM_OFFICIAL + "/@deepseek-ai%2Fdsh"
        const val TAG = "DeckNpmRuntime"
        val http by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
