package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.DirectHost
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import org.json.JSONObject

/** Installs DSH and the current Deck Web plugins. Node and npm ship with Deck. */
internal class HarnessNpmInstaller(private val context: Context) {
    enum class Phase { Preparing, Installing, Done }

    suspend fun resolveVersion(channel: HarnessChannel): String = resolveTaggedVersion(PACKUMENT, channel.tag)

    suspend fun webPluginsAreCurrent(runtime: File?): Boolean {
        val installed = HarnessPluginBootstrap.installedVersions(runtime)
        if (installed.size != HarnessPluginBootstrap.names.size) return false
        return installed.all { (name, version) ->
            version == resolveTaggedVersion("${MirrorRoute.NPM_OFFICIAL}/$name", "latest")
        }
    }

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
        keepPluginSeeds: File? = null,
        onPhase: (Phase, NpmInstallProgress) -> Unit): String {
        check(VERSION.matches(version)) { "Invalid npm install version" }
        deckInstallLog(context, "install start channel=${channel.tag} version=$version")
        android.util.Log.i(TAG, "install channel=${channel.tag} version=$version")
        val staging = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "npm-runtime-").toFile()
        val config = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "npm-config-").toFile()
        return try {
            onPhase(Phase.Preparing, NpmInstallProgress())
            RuntimePreparer.ensure(context, retryFailed = true)?.join()
            val installed = withContext(Dispatchers.IO) {
                val packages = listOf("@deepseek-ai/dsh@$version") +
                    if (keepPluginSeeds == null) HarnessPluginBootstrap.names.map { "$it@latest" } else emptyList()
                runNpm(staging, config, packages, onPhase)
                if (keepPluginSeeds != null) HarnessPluginBootstrap.copySeeds(keepPluginSeeds, staging)
                else check(HarnessPluginBootstrap.hasInstalledPlugins(staging)) { "npm did not install the required Deck Web plugins" }
                val actual = packageVersion(File(staging, "node_modules/@deepseek-ai/dsh/package.json"))
                check(actual == version) { "Expected DSH $version, installed $actual" }
                actual
            }
            File(staging, "version").writeText(installed + "\n")
            File(staging, "channel").writeText(channel.tag + "\n")
            onPhase(Phase.Done, NpmInstallProgress())
            val adopted = HarnessRuntime(context).adopt(staging)
            HarnessSettings(context).updateChannel = channel
            android.util.Log.i(TAG, "adopted runtime $adopted")
            adopted
        } catch (failure: Throwable) {
            deckInstallLog(context, "install failed: " + failure + "\n" + failure.stackTraceToString())
            android.util.Log.e(TAG, "runtime install failed: " + failure.message, failure)
            staging.deleteRecursively()
            throw failure
        } finally {
            config.deleteRecursively()
        }
    }

    /** Stage one plugin with npm, then publish it into the active runtime and its Web profile. */
    suspend fun updatePlugin(
        runtime: File,
        name: String,
        version: String,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ) {
        require(name in HarnessPluginBootstrap.names && VERSION.matches(version))
        val staging = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "npm-plugin-").toFile()
        val config = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "npm-config-").toFile()
        try {
            onPhase(Phase.Preparing, NpmInstallProgress())
            RuntimePreparer.ensure(context, retryFailed = true)?.join()
            runNpm(staging, config, listOf("$name@$version"), onPhase)
            onPhase(Phase.Done, NpmInstallProgress())
            check(HarnessRuntime(context).active() == runtime) { "运行时已改变，请重新检查更新" }
            HarnessPluginBootstrap(HarnessSkillLibrary.hostHome(context))
                .applyUpdate(runtime, File(staging, "node_modules/$name"), name, version)
        } finally {
            staging.deleteRecursively()
            config.deleteRecursively()
        }
    }

    private suspend fun runNpm(
        staging: File,
        config: File,
        packages: List<String>,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ) = coroutineScope {
        val dirs = SandboxDirs(context)
        val bionic = DirectHost.hasBionicNode(dirs)
        val sandbox = AndroidSandbox(context, SandboxState.get(context))
        check((sandbox.status() as? SandboxStatus.Ready)?.network == true) { "Sandbox network unavailable" }
        val npmPath = "usr/lib/node_modules/npm/bin/npm-cli.js"
        check(File(dirs.rootfs, npmPath).isFile) { "Bundled npm is unavailable" }
        val npmCli = if (bionic) File(dirs.rootfs, npmPath).absolutePath else "/$npmPath"
        val certs = File(config, "ca-certificates.pem")
        context.assets.open("harness/ca-certificates.pem").use { input ->
            certs.outputStream().use { output -> input.copyTo(output) }
        }
        File(config, "npm-cache").mkdirs()
        val registries = MirrorRoute.npmRegistries()
        var lastFailure = ""
        for ((index, registry) in registries.withIndex()) {
            if (index > 0) {
                File(staging, "node_modules").deleteRecursively()
                File(staging, "package-lock.json").delete()
            }
            deckInstallLog(context, "npm install registry=$registry")
            android.util.Log.i(TAG, "npm install registry=$registry")
            // 先只解析依赖树拿总包数；失败就当未知，不影响后面的安装。
            val expected = expectedPackages(sandbox, staging, config, npmCli, registry, packages, bionic)
            val argv = buildList {
                addAll(listOf("/usr/bin/node", npmCli, "install", "--save-exact", "--ignore-scripts", "--no-audit", "--no-fund"))
                addAll(listOf("--loglevel=http", "--color=false", "--progress=false"))
                addAll(listOf("--prefix=/opt/deck-harness", "--cache=/opt/deck-config/npm-cache", "--registry=$registry"))
                if (bionic) addAll(listOf("--os=linux", "--cpu=arm64", "--libc=musl"))
                addAll(packages)
            }
            val process = sandbox.openProcess(
                workspace = WORKSPACE, argv = argv, cwd = CWD,
                environment = mapOf(
                    "NODE_EXTRA_CA_CERTS" to "/opt/deck-config/ca-certificates.pem",
                    "npm_config_update_notifier" to "false",
                ),
                harnessRuntime = staging, harnessConfig = config,
            )
            val fetchLog = NpmFetchLog(registry.substringAfter("://"))
            val monitor = launch {
                while (isActive) {
                    onPhase(Phase.Installing, fetchLog.snapshot(countPackages(staging), expected))
                    delay(1_000)
                }
            }
            val result = try {
                runNpmProcess(process, fetchLog)
            } finally {
                monitor.cancel()
            }
            if (result.exitCode == 0) {
                if (bionic && packages.any { it.startsWith("@deepseek-ai/dsh@") }) {
                    HostRuntimePatches.apply(context, staging)
                    val problems = HostRuntimePatches.verify(context, staging)
                    check(problems.isEmpty()) { "Android runtime patches incomplete: " + problems.joinToString("; ") }
                }
                return@coroutineScope
            }
            lastFailure = "npm install exited ${result.exitCode}: ${result.tail}"
        }
        error(lastFailure)
    }

    private data class NpmResult(val exitCode: Int, val tail: String)

    private suspend fun runNpmProcess(
        process: com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess,
        fetchLog: NpmFetchLog,
    ): NpmResult {
        try {
            val tail = ArrayDeque<String>()
            val reader = Thread {
                runCatching {
                    process.stderr.bufferedReader().forEachLine { line ->
                        if (fetchLog.record(line)) return@forEachLine
                        synchronized(tail) {
                            tail.addLast(line)
                            while (tail.size > 20) tail.removeFirst()
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            Thread { runCatching { process.stdout.bufferedReader().forEachLine { } } }.apply { isDaemon = true; start() }
            val code = withTimeoutOrNull(INSTALL_TIMEOUT_MS) { process.awaitExit() }
            check(code != null) { "npm install timed out" }
            reader.join(1_000)
            val error = synchronized(tail) { tail.takeLast(8).joinToString(" | ") }
            android.util.Log.i(TAG, "npm exit=$code tail=$error")
            return NpmResult(code, error)
        } finally {
            process.close()
        }
    }

    /**
     * 先只解析依赖树（--package-lock-only），拿到这一轮要装多少个包，给进度条当分母。
     * 失败、超时都返回 0：界面退回不确定态，绝不能因为算不出总数挡住真正的安装。
     */
    private suspend fun expectedPackages(
        sandbox: AndroidSandbox,
        staging: File,
        config: File,
        npmCli: String,
        registry: String,
        packages: List<String>,
        bionic: Boolean,
    ): Int {
        return try {
            val argv = buildList {
                addAll(listOf("/usr/bin/node", npmCli, "install", "--package-lock-only", "--save-exact", "--ignore-scripts", "--no-audit", "--no-fund"))
                addAll(listOf("--loglevel=warn", "--color=false", "--progress=false"))
                addAll(listOf("--prefix=/opt/deck-harness", "--cache=/opt/deck-config/npm-cache", "--registry=$registry"))
                if (bionic) addAll(listOf("--os=linux", "--cpu=arm64", "--libc=musl"))
                addAll(packages)
            }
            val process = sandbox.openProcess(
                workspace = WORKSPACE, argv = argv, cwd = CWD,
                environment = mapOf(
                    "NODE_EXTRA_CA_CERTS" to "/opt/deck-config/ca-certificates.pem",
                    "npm_config_update_notifier" to "false",
                ),
                harnessRuntime = staging, harnessConfig = config,
            )
            val code = try {
                Thread { runCatching { process.stdout.bufferedReader().forEachLine { } } }.apply { isDaemon = true; start() }
                Thread { runCatching { process.stderr.bufferedReader().forEachLine { } } }.apply { isDaemon = true; start() }
                withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { process.awaitExit() }
            } finally {
                process.close()
            }
            if (code == 0) countLockedPackages(File(staging, "package-lock.json")) else 0
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            deckInstallLog(context, "package-lock-only failed: " + failure.message)
            0
        }
    }

    /** package-lock 里登记了多少个包（扣掉根项目本身）。 */
    private fun countLockedPackages(lock: File): Int {
        if (!lock.isFile) return 0
        return runCatching {
            val packages = JSONObject(lock.readText()).optJSONObject("packages") ?: return@runCatching 0
            (packages.length() - 1).coerceAtLeast(0)
        }.getOrDefault(0)
    }

    private fun countPackages(staging: File): Int {
        val modules = File(staging, "node_modules")
        if (!modules.isDirectory) return 0
        return modules.listFiles()?.sumOf { entry ->
            if (entry.name.startsWith("@")) entry.listFiles()?.size ?: 0 else 1
        } ?: 0
    }

    private fun packageVersion(file: File): String {
        check(file.isFile) { "npm install did not produce @deepseek-ai/dsh" }
        return JSONObject(file.readText()).getString("version")
    }

    /** 直连兜底:VPN 的本地代理端口会变,代理拒绝时不能让整个首启失败。 */
    private val httpDirect by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    @Volatile
    private var proxyBroken = false

    private fun request(url: String) = Request.Builder().url(url).header("Accept", "application/json").build()

    /** 小请求(版本、校验和):代理 8 秒不通就判定坏掉,本次进程后续全部直连。 */
    private fun openSmall(url: String): okhttp3.Response = openSmall(request(url))

    private fun openSmall(request: Request): okhttp3.Response {
        if (!proxyBroken) {
            val call = http.newCall(request)
            try {
                call.timeout().timeout(8, TimeUnit.SECONDS)
                return call.execute()
            } catch (failure: java.io.IOException) {
                proxyBroken = true
                deckInstallLog(context, "proxy failed, direct from now: " + failure.message)
            }
        }
        return httpDirect.newCall(request).execute()
    }

    private companion object {
        val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")
        const val PACKUMENT = MirrorRoute.NPM_OFFICIAL + "/@deepseek-ai%2Fdsh"
        const val TAG = "DeckNpmRuntime"
        const val WORKSPACE = "c:harness-host"
        const val CWD = "/workspace"
        const val INSTALL_TIMEOUT_MS = 20L * 60 * 1000
        /** 只解析依赖树的超时：解析不出来就退回不确定态，不能拖住安装。 */
        const val RESOLVE_TIMEOUT_MS = 90L * 1000
        val http by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
