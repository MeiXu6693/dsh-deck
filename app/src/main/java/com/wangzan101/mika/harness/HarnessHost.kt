package com.wangzan101.mika.harness

import android.content.Context
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.core.cap.sandbox.SandboxProcess
import java.io.File
import java.nio.file.Files

/** Launches Harness in Mika's ARM64 sandbox. The SDK's data directory survives runtime replacement. */
internal const val WEB_PORT = 43199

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
        val config = Files.createTempDirectory(context.cacheDir.toPath(), "mika-harness-").toFile()
        try {
            val assets = buildList {
                addAll(listOf(profile.patch, "android-session-publish.cjs", "mika-opencode-headers.mjs"))
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) addAll(listOf(
                    "mika-host-control.mjs", "mika-phone-sessions.mjs",
                    "mika-android-sandbox.mjs", "mika-android-bash.mjs", "mika-android-subprocess.mjs",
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
            if (profile == Profile.Sdk) HarnessPluginBootstrap(context).installDefaults("sdk")
            if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) HarnessPluginBootstrap(context).installDefaults("web")
            val hostEnvironment = buildMap {
                putAll(environment)
                put("DSH_HOME", if (home == null) "/workspace/.dsh" else "/opt/mika-dsh-home")
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) put("MIKA_ANDROID_SANDBOX_SOCKET", "/opt/mika-config/sandbox.sock")
            }
            val argv = buildList {
                add("/opt/mika-harness/bin/node"); add("--require"); add("/opt/mika-config/android-session-publish.cjs")
                add("/opt/mika-harness/node_modules/@deepseek-ai/dsh/lib/bin.js")
                add("--profile"); add(profile.id); add("--patch"); add("/opt/mika-config/${profile.patch}")
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) addAll(listOf("--host", "127.0.0.1", "--port", WEB_PORT.toString(), "--no-open"))
            }
            val process = sandbox.openProcess(workspace, argv, cwd, hostEnvironment, runtime, config, home, sharedHarnessWorkspaces = sharedWorkspaces)
            val control = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) HarnessHostControl(File(config, "control.sock")) else null
            val bash = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                HarnessBashSandbox(
                    context, sandbox, checkNotNull(control), File(config, "sandbox.sock"),
                    if (sharedWorkspaces) null else sandbox.workspaceRoot(workspace),
                ).also { it.start() }
            } else null
            return Process(process, config, control, bash)
        } catch (failure: Throwable) {
            config.deleteRecursively()
            throw failure
        }
    }

    class Process(
        private val process: SandboxProcess,
        private val config: File,
        val control: HarnessHostControl?,
        private val bash: HarnessBashSandbox?,
    ) : SandboxProcess by process {
        fun bashStatus(): HarnessBashSandbox.Status? = bash?.status()

        override fun close() {
            try {
                bash?.close()
                process.close()
            } finally {
                config.deleteRecursively()
            }
        }
    }

    enum class Profile(val id: String, val patch: String) {
        Acp("acp", "mika-acp.yml"),
        Sdk("sdk", "mika-sdk.yml"),
        Web("web", "mika-web.yml"),
        WebMin("web", "mika-web-min.yml"),
        WebVerify("web", "mika-web-verify.yml"),
    }
}
