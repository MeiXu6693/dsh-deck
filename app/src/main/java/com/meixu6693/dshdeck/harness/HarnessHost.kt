package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.DirectHost
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.task.WebPhoneTurns
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Launches Harness in Deck's ARM64 sandbox. The SDK's data directory survives runtime replacement. */
internal class HarnessHost(
    private val context: Context,
    private val sandbox: AndroidSandbox,
    private val runtime: File,
) {
    suspend fun open(
        workspace: String,
        cwd: String,
        environment: Map<String, String>,
        profile: Profile = Profile.Acp,
        sharedWorkspaces: Boolean = false,
    ): Process {
        val config = withContext(Dispatchers.IO) { HarnessCache.create(context.cacheDir) }
        if (DirectHost.enabled(context)) {
            // 直跑前把 Android 版 addon、rg 平台包、GNU bash/CPython 都就位;失败只记录,不挡住 host。
            withContext(Dispatchers.IO) {
                runCatching { Toolbox.ensure(context) }
                runCatching { HostRuntimePatches.apply(context, runtime) }
            }
        }
        var webPhones: WebPhoneBridge? = null
        try {
            // A Web host serves several DSH sessions. One phone endpoint is shared; the host and its
            // workspace are registered here, and every DSH session gets its own Android turn the first
            // time it calls a phone tool (task-side WebPhoneTurns produces the turn). No static fallback:
            // an unregistered session or a failed production answers phone_unavailable_for_session.
            if (profile.isWebProfile && "DECK_PHONE_MCP_URL" !in environment) {
                webPhones = WebPhoneBridge.open(
                    WorkspaceKey.parse(workspace),
                    cwd.ifBlank { "/workspace" },
                    WebPhoneTurns.producer(context),
                    PhoneControlSettings.get(context),
                )
            }
            val usesPluginManager = profile == Profile.Sdk || profile.isWebProfile
            val direct = DirectHost.enabled(context)
            val configPath = if (direct) config.canonicalPath else "/opt/deck-config"
            val assets = buildList {
                addAll(listOf(
                    profile.patch, "android-session-publish.cjs", "ca-certificates.pem", "deck-runtime.mjs",
                    // Host-spawned CLI tools (forge's gh/glab) run through the launcher and this shim.
                    "deck-alpine-tools.sh",
                ))
                if (profile.isWebProfile) addAll(listOf("deck-sandbox-context.mjs", "deck-phone-sessions.mjs"))
                if (usesPluginManager) add("deck-pnpm-preload.cjs")
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) addAll(listOf(
                    "deck-host-control.mjs", "deck-settings-sessions.mjs",
                    "deck-android-sandbox.mjs", "deck-android-bash.mjs", "deck-android-subprocess.mjs",
                    "deck-android-policy.mjs", "deck-android-fs.mjs", "deck-terminal.mjs",
                    "deck-fs-search.mjs", "deck-fs-search-core.mjs",
                ))
            }
            for (name in assets) {
                context.assets.open("harness/$name").use { input ->
                    val out = File(config, name)
                    if (name == profile.patch) {
                        // Only bundled YAML has this explicit deployment placeholder.
                        out.writeText(input.bufferedReader().readText().replace("__DECK_CONFIG__", configPath))
                    } else {
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
            }
            val dirs = SandboxDirs(context)
            val bionic = DirectHost.hasBionicNode(dirs)
            if (usesPluginManager || bionic) {
                Toolbox.extractAssetZip(context, "harness/pnpm.zip", File(config, "pnpm"))
            }
            if (bionic) Toolbox.registerCommands(dirs, config)
            val home = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                HarnessSkillLibrary(context).recoverForHost()
                HarnessSkillLibrary.hostHome(context).apply {
                    check(isDirectory || mkdirs()) { "Harness data directory is unavailable" }
                }
            } else null
            if (home != null) {
                withContext(Dispatchers.IO) {
                    HostRuntimePatches.attachmentStorage(runtime, DirectHost.hasBionicNode(SandboxDirs(context)))
                }
            }
            if (profile.isWebProfile && home != null) {
                HostRuntimePatches.webSettingsDocument(runtime)
                HostRuntimePatches.webComposerVoice(runtime)
                HostRuntimePatches.webComposerShare(runtime)
                HostRuntimePatches.webPreviewSessions(runtime)
                // 运行环境安装时已经把组合包带进来了；这里把它注册进 Web profile。
                // 旧 profile 的顶层 touch/phone 需要迁移：删掉旧依赖与目录，再重装一次组合包，
                // 这样组合包内部的 phone/touch 才会随 npm 一起落到 node_modules 里。
                val bootstrap = HarnessPluginBootstrap(home)
                val migrated = bootstrap.dropLegacyBundles()
                if (migrated) File(home, "profiles/web/node_modules/dsh-deck-bridge").deleteRecursively()
                if (migrated || bootstrap.profileVersion("dsh-deck-bridge") == null) {
                    val installer = HarnessNpmInstaller(context)
                    val version = runCatching { installer.resolvePluginVersion("dsh-deck-bridge") }.getOrNull()
                    if (version != null) {
                        runCatching { installer.updatePlugin(runtime, "dsh-deck-bridge", version) { _, _ -> } }
                            .onFailure { android.util.Log.w("HarnessHost", "Deck bundle install failed", it) }
                    }
                }
                bootstrap.installDefaults(runtime)
                // Off-by-default plugins must remain configurable from DSH's plugin page.
                HarnessPluginDefaults.seed(context, home, profile.id)
            }
            val sandboxKey = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID()
            val hostEnvironment = buildMap {
                putAll(environment)
                put("DECK_ANDROID_SANDBOX_KEY", sandboxKey)
                put("DECK_SHARED_WORKSPACES", if (sharedWorkspaces) "1" else "0")
                if (profile.isWebProfile && home != null) {
                    val bridge = File(home, "profiles/web/node_modules/dsh-deck-bridge")
                    val patch = File(bridge, "cordis.patch.yml")
                    if (patch.isFile && patch.useLines { lines -> lines.any { it.trim() == "name: dsh-deck-phone" } }) {
                        put("DECK_BUNDLED_PHONE", "1")
                    }
                }
                // Inside PRoot HOME is /root, which the app uid cannot write, so the Web host's
                // default workspace creation fails on first open. Point HOME at the shared workspace.
                if (profile.isWebProfile) put("HOME", "/workspace")
                put("DSH_HOME", if (home == null) "/workspace/.dsh" else "/opt/deck-dsh-home")
                if (home != null) put("DECK_ATTACHMENT_HOME", "/opt/deck-dsh-home")
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) put("DECK_ANDROID_SANDBOX_SOCKET", "/opt/deck-config/sandbox.sock")
                // Termux 版 Node 的 OpenSSL 只认 Termux 私有路径下的 CA,Android 上没有;
                // 随 APK 带一份 Mozilla 根证书,直跑时由 DirectHost 换成真实路径。
                put("NODE_EXTRA_CA_CERTS", "/opt/deck-config/ca-certificates.pem")
                put("SSL_CERT_FILE", "/opt/deck-config/ca-certificates.pem")
                // DSH restarts must inherit the package-manager preload.
                if (usesPluginManager) {
                    put("DECK_PNPM_CLI", "/opt/deck-config/pnpm/bin/pnpm.mjs")
                    put("NODE_OPTIONS", buildString {
                        append("--require $configPath/deck-pnpm-preload.cjs")
                    })
                }
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) put("DECK_SESSION_CONTROLLER_SHIM", "0")
                webPhones?.let { putAll(it.environment) }
            }
            val argv = buildList {
                add(if (File(runtime, "bin/node").isFile) "/opt/deck-harness/bin/node" else "/usr/bin/node")
                add("--require"); add("/opt/deck-config/android-session-publish.cjs")
                add("/opt/deck-harness/node_modules/@deepseek-ai/dsh/lib/bin.js")
                add("--profile"); add(profile.id); add("--patch"); add("/opt/deck-config/${profile.patch}")
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                    // 调试构建可以用 files/web-test-port 临时把 Web 后端开到局域网,方便宿主侧直连调试。
                    val testPort = if (BuildConfig.DEBUG) {
                        runCatching { File(context.filesDir, "web-test-port").readText().trim().toInt() }.getOrNull()
                    } else null
                    // DSH 拒绝 0.0.0.0:必须给一个具体地址。调试时用 web-test-host 指定手机局域网 IP。
                    val testHost = if (BuildConfig.DEBUG) {
                        runCatching { File(context.filesDir, "web-test-host").readText().trim() }.getOrNull()?.takeIf(String::isNotEmpty)
                    } else null
                    if (testPort != null) addAll(listOf("--host", testHost ?: "127.0.0.1", "--port", testPort.toString(), "--no-open"))
                    else addAll(listOf("--host", "127.0.0.1", "--port", "0", "--no-open"))
                }
            }
            val process = sandbox.openProcess(workspace, argv, cwd, hostEnvironment, runtime, config, home, sharedHarnessWorkspaces = sharedWorkspaces)
            val control = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) HarnessHostControl(File(config, "control.sock")) else null
            val bash = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                val workspaceRoot = if (sharedWorkspaces) null else sandbox.workspaceRoot(workspace)
                HarnessBashSandbox(
                    context, sandbox, checkNotNull(control)::sessionCwd, File(config, "sandbox.sock"),
                    workspaceRoot, sandboxKey,
                ).also { it.start() }
            } else null
            return Process(process, config, control, bash, webPhones)
        } catch (failure: Throwable) {
            webPhones?.close()
            com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor.deleteTree(config)
            throw failure
        }
    }

    class Process(
        private val process: SandboxProcess,
        private val config: File,
        val control: HarnessHostControl?,
        private val bash: HarnessBashSandbox?,
        /** Phone endpoint of a Web host; host/workspace and per-session turns are registered here. */
        val webPhones: WebPhoneBridge? = null,
    ) : SandboxProcess by process {
        /** DECK_WEB_HOST_ID advertised to the Web host. */
        val webHostId: String? get() = webPhones?.hostId

        fun bashStatus(): HarnessBashSandbox.Status? = bash?.status()

        override fun close() {
            android.util.Log.i("HarnessHost", "Process.close webHostId=" + webHostId + "\n" + android.util.Log.getStackTraceString(Throwable()))
            try {
                bash?.close()
                process.close()
            } finally {
                webPhones?.close()
                com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor.deleteTree(config)
            }
        }
    }

    enum class Profile(val id: String, val patch: String) {
        Acp("acp", "deck-acp.yml"),
        Sdk("sdk", "deck-sdk.yml"),
        Web("web", "deck-web.yml"),
        WebMin("web", "deck-web.yml"),
        WebVerify("web", "deck-web-verify.yml"),
    }
}

/** Web profiles run the DSH web server, which owns session activation. */
private val HarnessHost.Profile.isWebProfile: Boolean
    get() = this == HarnessHost.Profile.Web || this == HarnessHost.Profile.WebMin || this == HarnessHost.Profile.WebVerify
