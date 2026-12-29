package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts
import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.SharedGuestRuntime
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.about.AppUpdateChannelRule
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.core.prompt.GuestPrompts
import com.meixu6693.dshdeck.task.WebPhoneTurns
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Launches the selected DSH host inside the shared guest store. */
internal class HarnessHost(
    private val context: Context,
    private val sandbox: AndroidSandbox,
) {
    suspend fun open(
        workspace: String,
        cwd: String,
        environment: Map<String, String>,
        profile: Profile = Profile.Acp,
        sharedWorkspaces: Boolean = false,
        phoneMounts: NativeDirectoryMounts? = null,
        protectedChannels: Map<String, Any?> = emptyMap(),
        rescue: Boolean = false,
    ): Process {
        require(phoneMounts == null || profile == Profile.Web)
        val release = HarnessRuntime(context).acquireHost()
        val guestRuntime = release.selection.root
        var webPhones: WebPhoneBridge? = null
        var terminals: AndroidTerminals? = null
        var storage: PhoneStorage? = null
        try {
            if (rescue) {
                require(profile == Profile.Web && environment.isEmpty() && protectedChannels.isEmpty())
                val slot = RescueProfile.slot(context)
                val process = sandbox.openProcess(
                    workspace, RescueProfile.arguments(guestRuntime, slot), cwd,
                    RescueProfile.environment(context, guestRuntime, slot), RescueProfile.overlay(context),
                    dshHome = true, sharedHarnessWorkspaces = sharedWorkspaces, phoneMounts = phoneMounts,
                )
                return Process(process, null, sandbox, release)
            }
            if (profile == Profile.Web) {
                if (SharedGuestRuntime.capabilities.phoneStorage) {
                    storage = PhoneStorage { com.meixu6693.dshdeck.cap.phone.PhoneServices.of(context).hub }
                }
                webPhones = WebPhoneBridge.open(
                    WorkspaceKey.parse(workspace),
                    cwd.ifBlank { "/workspace" },
                    WebPhoneTurns.producer(context),
                    PhoneControlSettings.get(context),
                )
                terminals = AndroidTerminals(context)
            }
            val configPath = AndroidSandbox.HARNESS_CONFIG
            val config = withContext(Dispatchers.IO) {
                buildMap<String, ByteArray> {
                    profile.forEachConfig(context, configPath) { name, bytes -> put(name, bytes) }
                }
            }
            val hasHome = profile.hasHome
            if (hasHome) {
                HarnessSkillLibrary(context).recoverForHost()
                val store = DshHomeStores.get(context)
                try {
                    store.initializeProfile(profile.id)
                    store.ensureDefaultBundle(guestRuntime)
                } catch (failure: java.io.IOException) {
                    if (profile != Profile.Web) throw failure
                    throw ProfileUnavailable(failure)
                }
            }
            val controlName = "deck-control-" + UUID.randomUUID()
            val controlAuthorization = UUID.randomUUID().toString()
            val channels = linkedMapOf<String, Any?>().apply {
                putAll(protectedChannels)
                put("version", 1)
                put("profile", profile.id)
                if (hasHome) {
                    put("control", mapOf("url" to "@$controlName", "authorization" to controlAuthorization))
                }
                terminals?.let { put("terminal", it.channel) }
                storage?.let { put("storage", it.channel) }
                webPhones?.let {
                    put("hostId", it.hostId)
                    put("phone", mapOf("url" to it.phoneUrl, "authorization" to it.phoneAuthorization))
                }
            }
            val hostEnvironment = profile.environment(guestRuntime, sharedWorkspaces, environment)
            val argv = profile.arguments(guestRuntime)
            val startupFiles = mapOf(
                "/tmp/.deck-phone-secret-${profile.id}.json" to encodeChannels(channels),
            )
            val process = sandbox.openProcess(
                workspace, argv, cwd, hostEnvironment, config, dshHome = hasHome,
                sharedHarnessWorkspaces = sharedWorkspaces, phoneMounts = phoneMounts, startupFiles = startupFiles,
            )
            val control = if (hasHome) HarnessHostControl(controlName, controlAuthorization) else null
            return Process(process, control, sandbox, release, webPhones, storage, terminals)
        } catch (failure: Throwable) {
            release.close()
            terminals?.close()
            storage?.close()
            webPhones?.close()
            throw failure
        }
    }

    class ProfileUnavailable(cause: Exception) : java.io.IOException("无法加载 DSH Web 配置或插件", cause)

    class Process(
        private val process: SandboxProcess,
        val control: HarnessHostControl?,
        private val sandbox: AndroidSandbox,
        private val release: HarnessRuntime.HostRelease,
        val webPhones: WebPhoneBridge? = null,
        private val storage: PhoneStorage? = null,
        private val terminals: AndroidTerminals? = null,
    ) : SandboxProcess by process {
        val selection get() = release.selection
        val webHostId: String? get() = webPhones?.hostId

        fun bashReady() = isAlive() && sandbox.status() is com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus.Ready

        override fun awaitExit(): Int = process.awaitExit().also { release.close() }

        override fun close() {
            try {
                process.close()
                release.close()
            } finally {
                terminals?.close()
                storage?.close()
                webPhones?.close()
            }
        }
    }

    enum class Profile(val id: String, val patch: String) {
        Acp("acp", "deck-acp.yml"),
        Sdk("sdk", "deck-sdk.yml"),
        Web("web", "deck-web.yml");

        val hasHome get() = this != Acp

        fun environment(root: String, shared: Boolean, extra: Map<String, String>): Map<String, String> {
            require(this != Web || extra.isEmpty()) { "Web uses DSH provider configuration" }
            val ca = "${AndroidSandbox.HARNESS_CONFIG}/ca-certificates.pem"
            return buildMap {
                putAll(extra)
                put("DECK_SHARED_WORKSPACES", if (shared) "1" else "0")
                if (this@Profile == Web) {
                    put("HOME", "/workspace")
                    put("DECK_SESSION_CONTROLLER_SHIM", "0")
                    put("DECK_WEB_COMPILE_CACHE", "/var/cache/deck-web")
                    if (BuildConfig.APPLICATION_ID == AppUpdateChannelRule.DEV_PACKAGE || BuildConfig.APPLICATION_ID == "com.meixu6693.dshdeck.jx") {
                        put("DECK_WEB_STARTUP_TIMING", "1")
                    }
                }
                put("DSH_HOME", if (hasHome) "/opt/deck-dsh-home" else "/workspace/.dsh")
                if (hasHome) {
                    put("DECK_ATTACHMENT_HOME", "/opt/deck-dsh-home")
                    put("DECK_ALARM_PROJECTION", "1")
                }
                put("DECK_HARNESS_RUNTIME", root)
                put("DECK_WORK_ROOT", "/workspace")
                put("NODE_EXTRA_CA_CERTS", ca)
                put("SSL_CERT_FILE", ca)
            }
        }

        fun arguments(root: String): List<String> = buildList {
            val config = AndroidSandbox.HARNESS_CONFIG
            add("/usr/bin/node")
            add("--require")
            add("$config/deck-cua-compat.cjs")
            add("--require")
            add("$config/android-session-publish.cjs")
            add("$root/node_modules/@deepseek-ai/dsh/lib/bin.js")
            add("--profile")
            add(id)
            add("--patch")
            add("$config/$patch")
            if (this@Profile == Web) addAll(listOf("--host", "127.0.0.1", "--port", "0", "--no-open"))
        }

        fun forEachConfig(context: Context, guestPath: String, write: (String, ByteArray) -> Unit) {
            val assets = buildList {
                addAll(listOf(
                    patch, "android-session-publish.cjs", "ca-certificates.pem", "deck-runtime.mjs",
                    "deck-host-control.mjs", "deck-settings-sessions.mjs",
                    "deck-phone-channel.cjs",
                    "deck-cua-compat.cjs",
                ))
                if (this@Profile == Web) {
                    add("deck-sandbox-context.mjs")
                    add("deck-android-terminal.mjs")
                    if (SharedGuestRuntime.capabilities.phoneStorage) add("deck-storage.py")
                }
            }
            for (name in assets) {
                context.assets.open("harness/$name").use { input ->
                    val bytes = if (name == patch || name.endsWith(".mjs")) {
                        val template = input.bufferedReader().readText()
                        val rendered = GuestPrompts.current.renderHarness(template)
                        (if (name == patch) rendered.replace("__DECK_CONFIG__", guestPath) else rendered).encodeToByteArray()
                    } else input.readBytes()
                    write(name, bytes)
                }
            }
        }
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
