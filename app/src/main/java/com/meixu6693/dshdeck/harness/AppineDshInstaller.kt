package com.meixu6693.dshdeck.harness

import android.util.Log
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import com.meixu6693.dshdeck.cap.sandbox.GuestBackend
import com.meixu6693.dshdeck.cap.sandbox.SharedGuestRuntime
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import java.io.File

/** Stages one release in a fresh guest directory. No access to the active selection. */
internal class AppineDshInstaller(
    private val store: File,
    private val root: String,
    private val configuredProxy: String,
) {
    private val guest = SharedGuestRuntime
    private val env = GuestEnvironment.base(
        home = "$root/.home", network = false, extra = mapOf("DSH_HOME" to "$root/.check"),
    )

    fun configureDns(servers: List<String>) {
        val resolvers = servers.joinToString("") { "nameserver $it\n" }
        guest.writeFile(store, "/etc/resolv.conf", resolvers.encodeToByteArray(), 420)
    }

    suspend fun bootstrap(archive: ByteArray, manifest: ByteArray) {
        guest.writeFile(store, "$root/npm.tgz", archive)
        val bootstrap = guest.run(store, listOf("/bin/sh", "-c", DshInstall.unpack), root, env, 60_000)
        check(!bootstrap.timedOut && bootstrap.exitCode == 0 &&
            bootstrap.output.decodeToString().trim() == DshInstall.NPM_VERSION) { "npm CLI preparation failed" }
        guest.writeFile(store, "$root/package.json", manifest)
    }

    suspend fun installPackages(
        order: List<String>,
        lock: ByteArray?,
        progressChanged: (NpmInstallProgress) -> Unit,
    ) {
        require(order.size == MirrorRoute.npmRegistries().size && order.containsAll(MirrorRoute.npmRegistries()))
        if (lock != null) guest.writeFile(store, "$root/package-lock.json", lock)
        val command = if (lock != null) "ci" else "install"
        // npm verifies tarball integrity. Do not run dependency install scripts or
        // forward profile credentials. A failed attempt cannot select this directory.
        var refresh = false
        var retryCode: String? = null
        MirrorRoute.first(order) { registry ->
            val progress = NpmFetchLog(registry, retryCode)
            progressChanged(progress.snapshot(0))
            val npmEnv = GuestEnvironment.base(
                home = "$root/.home", network = true, proxy = DshInstall.proxy(configuredProxy, registry),
                extra = mapOf("npm_config_cache" to "/var/cache/deck-npm", "DSH_HOME" to "$root/.check"),
            )
            val host = java.net.URI(registry).host
            Log.i("DeckNpmRuntime", "npm start command=$command host=$host refresh=$refresh")
            val args = DshInstall.npm(registry, lock != null, refresh)
            val outcome = guest.run(store, args, root, npmEnv, 900_000) { line ->
                if (progress.record(line)) progressChanged(progress.snapshot(0))
            }
            val counts = progress.snapshot(0)
            Log.i("DeckNpmRuntime", "npm end command=$command host=$host exit=${outcome.exitCode} " +
                "elapsedMs=${outcome.durationMs} metadata=${counts.metadata} archives=${counts.archives} " +
                "timersMs=${progress.timings()}")
            if (outcome.timedOut || outcome.exitCode != 0) {
                val failure = RuntimeInstallFailure.fromNpm(outcome.output, outcome.timedOut)
                retryCode = failure.npmCode ?: "UNKNOWN"
                Log.w("DeckNpmRuntime", "npm failure host=$host code=${failure.npmCode ?: "unknown"} timedOut=${outcome.timedOut}")
                // Both registries can still have yesterday's metadata in the shared npm cache.
                refresh = lock == null && (failure.staleMetadataPossible || counts.archives == 0 && counts.metadata > 0)
                throw failure
            }
        }
    }

    suspend fun verifiedDigest(script: String, pins: String): String {
        val validation = guest.run(store, listOf("/usr/bin/node", "-e", script, "verify-install", pins), root, env, 60_000)
        if (validation.timedOut || validation.exitCode != 0) throw RuntimeInstallFailure(R.string.channel_setup_verify)
        if (BundledRuntime.backend == GuestBackend.Janux) {
            // --dump-config alone doesn't load the Web plugin loader's optional native binding.
            val nativeCheck = """
                const { packages } = require('./package-lock.json')
                if (packages['node_modules/node-addon-require-builtin']) {
                    require('node-addon-require-builtin').getBindingInfo()
                }
            """.trimIndent()
            val binding = guest.run(store, listOf("/usr/bin/node", "-e", nativeCheck), root, env, 30_000)
            if (binding.timedOut || binding.exitCode != 0) {
                Log.w("DeckNpmRuntime", "Janux Node binding check failed (exit ${binding.exitCode})")
                throw RuntimeInstallFailure(R.string.channel_setup_verify)
            }
        }
        val cli = guest.run(store, listOf("/usr/bin/node", "node_modules/@deepseek-ai/dsh/lib/bin.js",
            "--profile", "web", "--dump-config"), root, env, 90_000)
        if (cli.timedOut || cli.exitCode != 0 || cli.output.isEmpty()) throw RuntimeInstallFailure(R.string.channel_setup_verify)
        return checkNotNull(guest.readFile(store, "$root/verified.sha256")).decodeToString()
    }
}
