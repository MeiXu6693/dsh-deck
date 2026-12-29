package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SharedGuestRuntime
import com.meixu6693.dshdeck.cap.sandbox.StoreFsClient
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

internal sealed interface DshConfigRead {
    data class Present(val text: String, val revision: String) : DshConfigRead
    data class Empty(val revision: String) : DshConfigRead
    data object Missing : DshConfigRead
    data class Failed(val message: String) : DshConfigRead
}

internal data class DshConfigSave(val ok: Boolean, val error: String? = null)

/**
 * Narrow Android-layer interface to the DSH user directory in the active Appine
 * store. Callers name a profile or a rescue document, never a store path.
 */
internal interface DshHomeStore {
    suspend fun readRescueFile(file: RescueFile, backup: Boolean = false): RescueDocument
    suspend fun saveRescueFile(file: RescueFile, revision: String, text: String): Boolean
    suspend fun initializeProfile(profile: String)
    suspend fun ensureDefaultBundle(runtimeRoot: String)
    suspend fun readConfig(profile: String): DshConfigRead
    suspend fun saveConfig(profile: String, revision: String, text: String, keepPrevious: Boolean): DshConfigSave
    suspend fun readPreviousConfig(profile: String): String?
    suspend fun readAlarm(): Long?
}

internal const val DEFAULT_PROFILE_MANIFEST =
    "{\n  \"name\": \"dsh-profile-web\",\n  \"private\": true,\n  \"dependencies\": {},\n" +
        "  \"dsh\": {\n    \"profile\": {\n      \"bundles\": [\n        \"@deepseek-ai/dsh-base\",\n        \"@deepseek-ai/dsh-web-app\"\n      ]\n    }\n  }\n}\n"

internal object DshHomeStores {
    private var cached: Pair<String, DshHomeStore>? = null

    fun get(context: Context): DshHomeStore {
        val app = context.applicationContext
        val generation = HarnessRuntime(app).generation()
            ?: throw IOException("The DSH runtime store is not ready")
        synchronized(this) {
            cached?.let { (key, store) -> if (key == generation) return store }
            val script = app.assets.open("harness/deck-store-fs.cjs").use { it.readBytes() }
            val register = app.assets.open(DshInstall.REGISTER_ASSET).use { it.readBytes() }
            val store = AppineDshHomeStore(
                dirs = SandboxDirs(app),
                runtime = SharedGuestRuntime,
                script = script,
                registerScriptBytes = register,
                boundGeneration = generation,
                currentGeneration = { HarnessRuntime(app).generation() },
            )
            cached = generation to store
            return store
        }
    }
}

/** Device/unit tests can bind the same store implementation to an isolated copied store. */
internal fun openDshHomeStoreForTest(
    dirs: SandboxDirs,
    runtime: GuestRuntime,
    script: ByteArray,
    registerScript: ByteArray,
    generation: String,
    currentGeneration: () -> String? = { generation },
): DshHomeStore = AppineDshHomeStore(dirs, runtime, script, registerScript, generation, currentGeneration)

private class AppineDshHomeStore(
    private val dirs: SandboxDirs,
    private val runtime: GuestRuntime,
    script: ByteArray,
    private val registerScriptBytes: ByteArray,
    private val boundGeneration: String,
    private val currentGeneration: () -> String?,
) : DshHomeStore {
    private val mutex = Mutex()
    private val fs = StoreFsClient(runtime, script)
    private val bundleName = DshInstall.BUNDLE_NAME

    private suspend fun <T> withStore(block: suspend (File) -> T): T = mutex.withLock {
        dirs.tree.shared {
            if (currentGeneration() != boundGeneration) {
                throw IOException("The DSH store changed while this operation was open")
            }
            block(dirs.rootfs)
        }
    }

    private fun profileName(profile: String): String {
        require(profile == "web" || profile == "sdk") { "Unsupported DSH profile" }
        return profile
    }

    private fun profileDir(profile: String) = "/opt/deck-dsh-home/profiles/${profileName(profile)}"
    private fun configPath(profile: String) = "${profileDir(profile)}/cordis.patch.yml"
    private fun previousPath(profile: String) = "${profileDir(profile)}/.deck-previous-cordis.patch.yml"

    private suspend fun readText(store: File, path: String, max: Int): ByteArray? {
        val stat = Json.parseToJsonElement(
            fs.run(store, "read-stat", path).output.decodeToString().trim(),
        ).jsonObject
        when (stat["type"]?.jsonPrimitive?.content) {
            "missing" -> return null
            "file" -> if ((stat["size"]?.jsonPrimitive?.longOrNull ?: -1L) !in 0L..max.toLong()) {
                throw IOException("Invalid file size: $path")
            }
            else -> throw IOException("Not a regular file: $path")
        }
        return fs.read(store, path)
    }

    private fun revision(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private suspend fun readConfigUnder(store: File, profile: String): DshConfigRead {
        val path = configPath(profile)
        return try {
            val bytes = readText(store, path, MAX_CONFIG_BYTES) ?: return DshConfigRead.Missing
            if (bytes.isEmpty()) return DshConfigRead.Empty(revision(bytes))
            DshConfigRead.Present(bytes.decodeToString(), revision(bytes))
        } catch (failure: IOException) {
            DshConfigRead.Failed(failure.message ?: "Cannot read the DSH profile configuration")
        }
    }

    private suspend fun writeAtomic(store: File, target: String, bytes: ByteArray, backup: String? = null) {
        val temp = target.substringBeforeLast('/') + "/.deck-store-${UUID.randomUUID()}.tmp"
        fs.write(store, temp, bytes, 420)
        fs.run(store, "write-atomic", target, temp, "420", backup ?: "-")
    }

    private suspend fun rescueDocument(store: File, file: RescueFile, backup: Boolean): RescueDocument {
        val path = if (backup) file.backup else file.path
        val bytes = readText(store, path, MAX_CONFIG_BYTES) ?: return RescueDocument("", "missing")
        return RescueDocument(bytes.decodeToString(throwOnInvalidSequence = true), revision(bytes))
    }

    override suspend fun readRescueFile(file: RescueFile, backup: Boolean) = withStore { store ->
        rescueDocument(store, file, backup)
    }

    override suspend fun saveRescueFile(file: RescueFile, revision: String, text: String) = withStore { store ->
        val bytes = text.encodeToByteArray()
        require(bytes.size <= MAX_CONFIG_BYTES)
        val current = rescueDocument(store, file, false)
        if (current.revision != revision) return@withStore false
        if (current.text != text) writeAtomic(store, file.path, bytes, file.backup)
        true
    }

    override suspend fun initializeProfile(profile: String) = withStore { store ->
        // User patches are read and written only through the config operations.
        val state = fs.run(store, "prepare-profile", profileName(profile), timeoutMs = 60_000)
        if (profile == "web") {
            val info = Json.parseToJsonElement(state.output.decodeToString()).jsonObject
            val manifest = "${profileDir(profile)}/package.json"
            when (info["manifest"]?.jsonPrimitive?.content) {
                "missing" -> writeAtomic(store, manifest, DEFAULT_PROFILE_MANIFEST.toByteArray())
                "file" -> Unit
                else -> throw IOException("The DSH profile manifest is not a regular file")
            }
        }
    }

    override suspend fun ensureDefaultBundle(runtimeRoot: String) = withStore { store ->
        val markerPath = "/opt/deck-dsh-home/profiles/web/.deck-default-plugins/$bundleName"
        val marker = runCatching { fs.read(store, markerPath)?.decodeToString().orEmpty() }.getOrDefault("")
        val runtimeSeed = runCatching { fs.read(store, "$runtimeRoot/node_modules/$bundleName/package.json") }.getOrNull()
        if (marker.lineSequence().any { it == "registry" } && runtimeSeed == null) return@withStore
        val outcome = runtime.run(
            store,
            listOf("/usr/bin/node", "-e", registerScriptBytes.decodeToString()),
            runtimeRoot,
            GuestEnvironment.base(network = false, extra = mapOf("DSH_HOME" to "/opt/deck-dsh-home")),
            30_000,
        )
        if (outcome.timedOut || outcome.exitCode != 0) {
            throw IOException("Deck bundle registration failed (exit ${outcome.exitCode})")
        }
    }

    override suspend fun readConfig(profile: String): DshConfigRead = withStore { store ->
        readConfigUnder(store, profile)
    }

    override suspend fun saveConfig(profile: String, revision: String, text: String, keepPrevious: Boolean): DshConfigSave =
        withStore { store ->
            val current = readConfigUnder(store, profile)
            if (current is DshConfigRead.Failed) return@withStore DshConfigSave(false, "read_failed")
            val currentRevision = when (current) {
                DshConfigRead.Missing -> "missing"
                is DshConfigRead.Empty -> current.revision
                is DshConfigRead.Present -> current.revision
                is DshConfigRead.Failed -> "failed"
            }
            if (currentRevision != revision) return@withStore DshConfigSave(false, "changed")
            val bytes = text.toByteArray()
            if (bytes.size > MAX_CONFIG_BYTES) return@withStore DshConfigSave(false, "配置超过 1 MiB")
            val currentText = when (current) {
                DshConfigRead.Missing, is DshConfigRead.Empty -> ""
                is DshConfigRead.Present -> current.text
                is DshConfigRead.Failed -> ""
            }
            if (text == currentText && current !is DshConfigRead.Missing) return@withStore DshConfigSave(true)
            try {
                writeAtomic(store, configPath(profile), bytes, if (keepPrevious) previousPath(profile) else null)
                DshConfigSave(true)
            } catch (failure: IOException) {
                DshConfigSave(false, failure.message ?: "保存失败")
            }
        }

    override suspend fun readPreviousConfig(profile: String): String? = withStore { store ->
        val bytes = readText(store, previousPath(profile), MAX_CONFIG_BYTES) ?: return@withStore null
        bytes.decodeToString()
    }

    override suspend fun readAlarm(): Long? = withStore { store ->
        val bytes = fs.read(store, "/opt/deck-dsh-home/deck-next-alarm.json") ?: return@withStore null
        // A transient read/parse failure must not cancel a previously armed task.
        require(bytes.size in 1..512)
        val next = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("nextAt")
        if (next is kotlinx.serialization.json.JsonNull) null else next.jsonPrimitive.long
    }

    private companion object {
        const val MAX_CONFIG_BYTES = 1024 * 1024
    }
}
