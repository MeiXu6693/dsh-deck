package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.task.WebPhoneTurns
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Launches the selected DSH host inside the shared Appine store. */
internal class HarnessHost(
    private val context: Context,
    private val sandbox: AndroidSandbox,
    @Suppress("unused") private val runtime: File? = null,
) {
    suspend fun open(
        workspace: String,
        cwd: String,
        environment: Map<String, String>,
        profile: Profile = Profile.Acp,
        sharedWorkspaces: Boolean = false,
        protectedChannels: Map<String, Any?> = emptyMap(),
    ): Process {
        val selection = withContext(Dispatchers.IO) {
            checkNotNull(HarnessRuntime(context).selection) { "Choose and install a DSH channel first." }
        }
        val guestRuntime = selection.root
        val config = withContext(Dispatchers.IO) { HarnessCache.create(context.cacheDir) }
        var webPhones: WebPhoneBridge? = null
        try {
            if (profile.isWebProfile) {
                webPhones = WebPhoneBridge.open(
                    WorkspaceKey.parse(workspace),
                    cwd.ifBlank { "/workspace" },
                    WebPhoneTurns.producer(context),
                    PhoneControlSettings.get(context),
                )
            }
            val configPath = "/opt/deck-config"
            val assets = buildList {
                addAll(listOf(
                    profile.patch, "android-session-publish.cjs", "ca-certificates.pem", "deck-runtime.mjs",
                    "deck-host-control.mjs", "deck-settings-sessions.mjs", "deck-phone-channel.cjs",
                ))
                if (profile.isWebProfile) {
                    add("deck-sandbox-context.mjs")
                    add("deck-cua-preferences.mjs")
                }
                if (profile == Profile.Web || profile == Profile.WebMin) add("deck-register-bundle.cjs")
            }
            for (name in assets) {
                context.assets.open("harness/$name").use { input ->
                    val out = File(config, name)
                    if (name == profile.patch) {
                        out.writeText(input.bufferedReader().readText().replace("__DECK_CONFIG__", configPath))
                    } else {
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
            }
            val home = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                HarnessSkillLibrary(context).recoverForHost()
                HarnessSkillLibrary.hostHome(context).apply {
                    check(isDirectory || mkdirs()) { "Harness data directory is unavailable" }
                }
            } else null
            if (home != null && profile.isWebProfile) seedCuaPreferences(home, profile.id, configPath)
            val sandboxKey = UUID.randomUUID().toString() + UUID.randomUUID()
            val controlName = "deck-control-$sandboxKey"
            val channels = linkedMapOf<String, Any?>().apply {
                putAll(protectedChannels)
                put("version", 1)
                put("profile", profile.id)
                if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                    put("controlSocket", "@$controlName")
                }
                webPhones?.let {
                    put("hostId", it.hostId)
                    put("phone", mapOf("url" to it.phoneUrl, "authorization" to it.phoneAuthorization))
                }
            }
            val hostEnvironment = buildMap {
                putAll(environment)
                put("DECK_SHARED_WORKSPACES", if (sharedWorkspaces) "1" else "0")
                if (profile.isWebProfile) put("HOME", "/workspace")
                put("DSH_HOME", if (home == null) "/workspace/.dsh" else "/opt/deck-dsh-home")
                if (home != null) put("DECK_ATTACHMENT_HOME", "/opt/deck-dsh-home")
                put("DECK_HARNESS_RUNTIME", guestRuntime)
                put("DECK_WORK_ROOT", "/workspace")
                put("DECK_HARNESS_VERSION", selection.identity.version)
                put("NODE_EXTRA_CA_CERTS", "/opt/deck-config/ca-certificates.pem")
                put("SSL_CERT_FILE", "/opt/deck-config/ca-certificates.pem")
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) put("DECK_SESSION_CONTROLLER_SHIM", "0")
            }
            val argv = buildList {
                add("/usr/bin/node")
                add("--require"); add("/opt/deck-config/android-session-publish.cjs")
                add("$guestRuntime/node_modules/@deepseek-ai/dsh/lib/bin.js")
                add("--profile"); add(profile.id)
                add("--patch"); add("/opt/deck-config/${profile.patch}")
                if (profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) {
                    val testPort = if (BuildConfig.DEBUG) {
                        runCatching { File(context.filesDir, "web-test-port").readText().trim().toInt() }.getOrNull()
                    } else null
                    val testHost = if (BuildConfig.DEBUG) {
                        runCatching { File(context.filesDir, "web-test-host").readText().trim() }.getOrNull()?.takeIf(String::isNotEmpty)
                    } else null
                    if (testPort != null) addAll(listOf("--host", testHost ?: "127.0.0.1", "--port", testPort.toString(), "--no-open"))
                    else addAll(listOf("--host", "127.0.0.1", "--port", "0", "--no-open"))
                }
            }
            val startupFiles = mapOf(
                "/tmp/.deck-phone-secret-${profile.id}.json" to encodeChannels(channels),
            )
            val process = sandbox.openProcess(
                workspace, argv, cwd, hostEnvironment, runtime, config, home,
                sharedHarnessWorkspaces = sharedWorkspaces, startupFiles = startupFiles,
            )
            val control = if (profile == Profile.Sdk || profile == Profile.Web || profile == Profile.WebMin || profile == Profile.WebVerify) HarnessHostControl(controlName) else null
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
        val webPhones: WebPhoneBridge? = null,
    ) : SandboxProcess by process {
        val webHostId: String? get() = webPhones?.hostId

        fun bashStatus(): HarnessBashSandbox.Status? = bash?.status()

        override fun close() {
            android.util.Log.i("HarnessHost", "Process.close" + "\n" + android.util.Log.getStackTraceString(Throwable()))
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

private fun channelJsonValue(value: Any?): Any? = when (value) {
    is Map<*, *> -> JSONObject().also { obj ->
        value.forEach { (key, item) -> obj.put(key.toString(), channelJsonValue(item)) }
    }
    is Iterable<*> -> JSONArray().also { array ->
        value.forEach { array.put(channelJsonValue(it)) }
    }
    else -> value
}

private fun encodeChannels(channels: Map<String, Any?>): ByteArray =
    JSONObject().also { root ->
        channels.forEach { (key, value) -> root.put(key, channelJsonValue(value)) }
    }.toString().toByteArray(Charsets.UTF_8)

private val HarnessHost.Profile.isWebProfile: Boolean
    get() = this == HarnessHost.Profile.Web || this == HarnessHost.Profile.WebMin || this == HarnessHost.Profile.WebVerify

/**
 * Keep DSH's official CUA host preferences behind a host-only row in the profile patch.
 *
 * The base bundle row (`ui-cua`) cannot be renamed by a patch and also carries the
 * desktop client, so deck-web.yml disables it. A replacement row must live in the
 * profile's own patch layer for DSH's configuration editor to accept writes; this
 * function adds it idempotently without disturbing existing decisions or overrides.
 */
private fun seedCuaPreferences(home: File, profileId: String, configPath: String) {
    val dir = File(home, "profiles/$profileId")
    if (!dir.isDirectory && !dir.mkdirs()) return
    val patch = File(dir, "cordis.patch.yml")
    val current = if (patch.isFile) patch.readText() else ""
    if (Regex("(?m)^\\s*-\\s*id:\\s*deck-cua-preferences\\s*$").containsMatchIn(current)) return
    val base = current.lines()
        .filterNot { it.trim() == "[]" }
        .joinToString("\n")
        .trimEnd()
    val builder = StringBuilder(base)
    if (builder.isNotEmpty()) builder.append('\n')
    builder.append("- insert:\n")
        .append("    - id: deck-cua-preferences\n")
        .append("      name: file://").append(configPath).append("/deck-cua-preferences.mjs\n")
        .append("      disabled: false\n")
    val tmp = File(dir, ".cordis.patch.yml.tmp")
    tmp.writeText(builder.toString())
    java.nio.file.Files.move(
        tmp.toPath(),
        patch.toPath(),
        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
    )
}
