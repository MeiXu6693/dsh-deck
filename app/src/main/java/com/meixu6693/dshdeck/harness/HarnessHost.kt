package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.task.WebPhoneTurns
import java.io.File
import java.nio.file.Files

/** Launches Harness in Deck's ARM64 sandbox. The SDK's data directory survives runtime replacement. */
internal class HarnessHost(
    private val context: Context,
    private val sandbox: AndroidSandbox,
    private val runtime: File,
) {
    /**
     * One-time migration for the first Web shell: a pre-Web session stored /root as
     * its workspace. That made every bash/search call traverse the runtime rootfs and
     * fail the /workspace boundary. Sessions are not compatible; keep provider/profile.
     */
    private fun resetLegacyWebWorkspace(home: File?) {
        if (home == null) return
        val marker = File(home, ".deck-web-workspace-v2")
        if (marker.exists()) return
        val workspace = File(home, "storages/workspace.json")
        val legacy = runCatching { workspace.takeIf(File::isFile)?.readText() }.getOrNull()
            ?.let { it.contains("\"/root\"") || it.contains(":\"/root\"") || it.contains("\"/root/") } == true
        if (legacy) {
            val stamp = System.currentTimeMillis()
            val backup = File(home, ".deck-web-legacy-$stamp").apply { mkdirs() }
            val moved = listOf(
                workspace to File(backup, "workspace.json"),
                File(home, "sessions") to File(backup, "sessions"),
                File(home, "storages/session_projcache") to File(backup, "session_projcache"),
            ).map { (from, to) -> !from.exists() || from.renameTo(to) }
            if (moved.all { it }) marker.writeText("migrated-to-/workspace; legacy=" + backup.name)
        } else {
            marker.writeText("fresh-workspace")
        }
    }

    suspend fun open(
        workspace: String,
        cwd: String,
        environment: Map<String, String>,
        profile: Profile = Profile.Acp,
        sharedWorkspaces: Boolean = false,
    ): Process {
        val config = Files.createTempDirectory(context.cacheDir.toPath(), "deck-harness-").toFile()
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
                )
            }
            val assets = buildList {
                addAll(listOf(profile.patch, "android-session-publish.cjs", "deck-opencode-headers.mjs"))
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) addAll(listOf(
                    "deck-host-control.mjs", "deck-phone-sessions.mjs",
                    "deck-android-sandbox.mjs", "deck-android-bash.mjs", "deck-android-subprocess.mjs",
                    "deck-fs-search.mjs", "deck-fs-search-core.mjs",
                ))
            }
            for (name in assets) {
                context.assets.open("harness/$name").use { input ->
                    File(config, name).outputStream().use { input.copyTo(it) }
                }
            }
            val home = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                HarnessSkillLibrary(context).recoverForHost()
                HarnessSkillLibrary.hostHome(context).apply {
                    check(isDirectory || mkdirs()) { "Harness data directory is unavailable" }
                }
            } else null
            if (profile.isWebProfile) resetLegacyWebWorkspace(home)
            if (profile == Profile.Sdk) HarnessPluginBootstrap(context).installDefaults("sdk")
            if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) HarnessPluginBootstrap(context).installDefaults("web")
            val hostEnvironment = buildMap {
                putAll(environment)
                // Inside PRoot HOME is /root, which the app uid cannot write, so the Web host's
                // default workspace creation fails on first open. Point HOME at the shared workspace.
                if (profile.isWebProfile) put("HOME", "/workspace")
                put("DSH_HOME", if (home == null) "/workspace/.dsh" else "/opt/deck-dsh-home")
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) put("DECK_ANDROID_SANDBOX_SOCKET", "/opt/deck-config/sandbox.sock")
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) put("DECK_SESSION_CONTROLLER_SHIM", "0")
                webPhones?.let { putAll(it.environment) }
            }
            val argv = buildList {
                add("/opt/deck-harness/bin/node"); add("--require"); add("/opt/deck-config/android-session-publish.cjs")
                add("/opt/deck-harness/node_modules/@deepseek-ai/dsh/lib/bin.js")
                add("--profile"); add(profile.id); add("--patch"); add("/opt/deck-config/${profile.patch}")
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) addAll(listOf("--host", "127.0.0.1", "--port", "0", "--no-open"))
            }
            val process = sandbox.openProcess(workspace, argv, cwd, hostEnvironment, runtime, config, home, sharedHarnessWorkspaces = sharedWorkspaces)
            val control = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) HarnessHostControl(File(config, "control.sock")) else null
            val bash = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                HarnessBashSandbox(
                    context, sandbox, checkNotNull(control), File(config, "sandbox.sock"),
                    if (profile.isWebProfile || !sharedWorkspaces) sandbox.workspaceRoot(workspace) else null,
                ).also { it.start() }
            } else null
            return Process(process, config, control, bash, webPhones)
        } catch (failure: Throwable) {
            webPhones?.close()
            config.deleteRecursively()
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
                config.deleteRecursively()
            }
        }
    }

    enum class Profile(val id: String, val patch: String) {
        Acp("acp", "deck-acp.yml"),
        Sdk("sdk", "deck-sdk.yml"),
        Web("web", "deck-web.yml"),
        WebMin("web", "deck-web-min.yml"),
        WebVerify("web", "deck-web-verify.yml"),
    }
}

/** Web profiles run the DSH web server, which owns session activation. */
private val HarnessHost.Profile.isWebProfile: Boolean
    get() = this == HarnessHost.Profile.Web || this == HarnessHost.Profile.WebMin || this == HarnessHost.Profile.WebVerify
