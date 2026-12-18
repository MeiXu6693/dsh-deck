package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SharedAppineRuntime
import com.meixu6693.dshdeck.cap.sandbox.StoreFsClient
import com.meixu6693.dshdeck.core.harness.HarnessSkillFiles
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.webshell.WebSettingsDocument
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal sealed interface DshConfigRead {
    data class Present(val text: String, val revision: String) : DshConfigRead
    data class Empty(val revision: String) : DshConfigRead
    data object Missing : DshConfigRead
    data class Failed(val message: String) : DshConfigRead
}

internal data class DshConfigSave(val ok: Boolean, val error: String? = null)

internal data class DshSkillContent(
    val files: Map<String, ByteArray>,
    val modes: Map<String, Int>,
    val directories: Map<String, Int>,
)

/**
 * Narrow Android-layer interface to the DSH user directory in the active Appine
 * store. Callers use profile/skill domain names; no caller supplies a store path.
 */
internal interface DshHomeStore {
    suspend fun initializeProfile(profile: String)
    suspend fun seedCuaPreferences(profile: String, configPath: String)
    suspend fun ensureDefaultBundle(runtimeRoot: String)
    suspend fun readConfig(profile: String): DshConfigRead
    suspend fun saveConfig(profile: String, revision: String, text: String, keepPrevious: Boolean): DshConfigSave
    suspend fun readPreviousConfig(profile: String): String?
    suspend fun readAlarm(): Long?
    suspend fun listSkills(): List<String>
    suspend fun readSkill(name: String): DshSkillContent?
    suspend fun publishSkill(name: String, files: Map<String, ByteArray>, modes: Map<String, Int>, directories: Map<String, Int>)
    suspend fun recoverSkills()
}

internal object DshHomeStores {
    private var cached: Pair<String, DshHomeStore>? = null

    fun get(context: Context): DshHomeStore {
        val app = context.applicationContext
        val generation = HarnessRuntime(app).generation()
            ?: throw IOException("The DSH runtime store is not ready")
        synchronized(this) {
            cached?.let { (key, store) -> if (key == generation) return store }
            val script = app.assets.open("harness/deck-store-fs.cjs").use { it.readBytes() }
            val register = app.assets.open("harness/deck-register-bundle.cjs").use { it.readBytes() }
            val store = AppineDshHomeStore(
                dirs = SandboxDirs(app),
                runtime = SharedAppineRuntime,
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
    runtime: AppineRuntime,
    script: ByteArray,
    registerScript: ByteArray,
    generation: String,
    currentGeneration: () -> String? = { generation },
): DshHomeStore = AppineDshHomeStore(dirs, runtime, script, registerScript, generation, currentGeneration)

private class AppineDshHomeStore(
    private val dirs: SandboxDirs,
    private val runtime: AppineRuntime,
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
        val stat = runCatching {
            fs.run(store, "read-stat", path).output.decodeToString().replace("\r", "").trim()
        }.getOrNull()
        val type = stat?.let { runCatching { Json.parseToJsonElement(it).jsonObject["type"]?.jsonPrimitive?.content }.getOrNull() }
        if (type == "missing") return null
        if (type != null && type != "file") throw IOException("Not a regular file: $path")
        if (stat != null) {
            val size = runCatching { Json.parseToJsonElement(stat).jsonObject["size"]?.jsonPrimitive?.long }.getOrNull()
            if (size != null && size > max) throw IOException("File is too large: $path")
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

    override suspend fun initializeProfile(profile: String) = withStore { store ->
        val dir = profileDir(profile)
        fs.run(store, "mkdir", dir)
        if (profile == "web") {
            val manifest = "$dir/package.json"
            val state = fs.run(store, "read-stat", manifest).output.decodeToString().replace("\r", "").trim()
            val type = runCatching { Json.parseToJsonElement(state).jsonObject["type"]?.jsonPrimitive?.content }.getOrNull()
            when (type) {
                "missing" -> writeAtomic(store, manifest, DEFAULT_PROFILE_MANIFEST.toByteArray())
                "file" -> Unit
                else -> throw IOException("The DSH profile manifest is not a regular file")
            }
        }
    }

    override suspend fun seedCuaPreferences(profile: String, configPath: String) = withStore { store ->
        val path = configPath(profile)
        val current = when (val state = readConfigUnder(store, profile)) {
            is DshConfigRead.Failed -> return@withStore
            DshConfigRead.Missing, is DshConfigRead.Empty -> ""
            is DshConfigRead.Present -> state.text
        }
        if (WebSettingsDocument.problem(current) != null) return@withStore
        if (Regex("(?m)^\\s*-\\s*id:\\s*deck-cua-preferences\\s*$").containsMatchIn(current)) return@withStore
        val base = current.lines().filterNot { it.trim() == "[]" }.joinToString("\n").trimEnd()
        val builder = StringBuilder(base)
        if (builder.isNotEmpty()) builder.append('\n')
        builder.append("- insert:\n")
            .append("    - id: deck-cua-preferences\n")
            .append("      name: file://").append(configPath).append("/deck-cua-preferences.mjs\n")
            .append("      disabled: false\n")
        writeAtomic(store, path, builder.toString().toByteArray())
    }

    override suspend fun ensureDefaultBundle(runtimeRoot: String) = withStore { store ->
        val markerPath = "/opt/deck-dsh-home/profiles/web/.deck-default-plugins/$bundleName"
        val marker = runCatching { fs.read(store, markerPath)?.decodeToString().orEmpty() }.getOrDefault("")
        val runtimeSeed = runCatching { fs.read(store, "$runtimeRoot/node_modules/$bundleName/package.json") }.getOrNull()
        if (marker.lineSequence().any { it == "registry" } && runtimeSeed == null) return@withStore
        val scriptPath = "/tmp/.deck-register-bundle.cjs"
        val script = registerScript()
        fs.write(store, scriptPath, script, 420)
        var output: String
        try {
            val outcome = runtime.run(
                store,
                listOf("/usr/bin/node", scriptPath),
                runtimeRoot,
                AppineEnvironment.base(network = false, extra = mapOf("DSH_HOME" to "/opt/deck-dsh-home")),
                30_000,
            )
            if (outcome.timedOut || outcome.exitCode != 0) {
                throw IOException("Deck bundle registration failed (exit ${outcome.exitCode})")
            }
            output = outcome.output.decodeToString()
        } finally {
            runCatching {
                runtime.run(store, listOf("/bin/rm", "-f", scriptPath), "/", AppineEnvironment.base(network = false), 10_000)
            }
        }
        if (output.contains("DECK_BUNDLE_REGISTERED") || output.contains("DECK_BUNDLE_MIGRATED")) {
            verifyInstalledBundle(store)
        }
    }

    private fun registerScript(): ByteArray = registerScriptBytes

    private suspend fun verifyInstalledBundle(store: File) {
        val profile = "/opt/deck-dsh-home/profiles/web"
        val manifestBytes = fs.read(store, "$profile/package.json")
            ?: throw IOException("The Web profile manifest is missing after plugin registration")
        val manifest = runCatching { Json.parseToJsonElement(manifestBytes.decodeToString()).jsonObject }.getOrNull()
            ?: throw IOException("The Web profile manifest is malformed")
        val dependencies = manifest["dependencies"] as? JsonObject
        val spec = (dependencies?.get(bundleName) as? JsonPrimitive)?.content
        if (spec == null || spec.startsWith("file:") || spec.startsWith("link:")) {
            throw IOException("The Web profile dependency must keep an updatable registry source")
        }
        val bundles = ((manifest["dsh"] as? JsonObject)
            ?.get("profile") as? JsonObject)?.get("bundles") as? JsonArray
            ?: throw IOException("The Web profile bundle list is missing")
        if (bundles.count { (it as? JsonPrimitive)?.content == bundleName } != 1) {
            throw IOException("The Deck bundle must appear exactly once in the Web profile")
        }
        val marker = fs.read(store, "$profile/.deck-default-plugins/$bundleName")?.decodeToString().orEmpty()
        if (!marker.lineSequence().any { it == "registry" }) throw IOException("The Deck bundle marker is incomplete")
        val target = "$profile/node_modules/$bundleName"
        val bundle = runCatching {
            Json.parseToJsonElement(fs.read(store, "$target/package.json")!!.decodeToString()).jsonObject
        }.getOrNull() ?: throw IOException("The registered Deck bundle is missing")
        if ((bundle["name"] as? JsonPrimitive)?.content != bundleName) throw IOException("Unexpected bundle name")
        if (fs.read(store, "$target/cordis.patch.yml") == null || fs.read(store, "$target/lib/index.js") == null) {
            throw IOException("The registered Deck bundle is incomplete")
        }
        for (child in listOf("dsh-cua-android", "dsh-deck-touch", "dsh-deck-phone")) {
            val childManifest = runCatching {
                Json.parseToJsonElement(fs.read(store, "$target/node_modules/$child/package.json")!!.decodeToString()).jsonObject
            }.getOrNull() ?: throw IOException("The Deck bundle is missing $child")
            if ((childManifest["name"] as? JsonPrimitive)?.content != child) throw IOException("Unexpected child package $child")
            if (fs.read(store, "$target/node_modules/$child/lib/index.js") == null) {
                throw IOException("The Deck bundle is missing $child entry")
            }
        }
        val patch = fs.read(store, "$target/cordis.patch.yml")?.decodeToString().orEmpty()
        for (name in listOf("dsh-cua-android", "dsh-deck-touch", "dsh-deck-phone")) {
            val count = Regex("(?m)^\\s*-?\\s*name:\\s*$name\\s*$").findAll(patch).count()
            if (count != 1) throw IOException("The Deck bundle must declare $name exactly once")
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
        val bytes = runCatching { fs.read(store, "/opt/deck-dsh-home/deck-next-alarm.json") }.getOrNull() ?: return@withStore null
        if (bytes.isEmpty() || bytes.size > 512) return@withStore null
        runCatching {
            val row = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            row["nextAt"]?.jsonPrimitive?.longOrNull
        }.getOrNull()
    }

    override suspend fun listSkills(): List<String> = withStore { store ->
        val output = fs.run(store, "list-skills").output.decodeToString().replace("\r", "").trim()
        val array = runCatching { Json.parseToJsonElement(output).jsonArray }.getOrNull() ?: emptyList()
        array.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }

    override suspend fun readSkill(name: String): DshSkillContent? = withStore { store ->
        require(HarnessSkillFiles.validName(name)) { "Invalid skill name" }
        val output = fs.run(store, "skill-snapshot", name, timeoutMs = 60_000, outputLimit = 16 shl 20)
            .output.decodeToString().replace("\r", "").trim()
        val root = runCatching { Json.parseToJsonElement(output).jsonObject }.getOrNull()
            ?: throw IOException("Malformed skill listing")
        if (root["exists"]?.jsonPrimitive?.content != "true") return@withStore null
        val files = LinkedHashMap<String, ByteArray>()
        val modes = LinkedHashMap<String, Int>()
        val directories = LinkedHashMap<String, Int>()
        for (raw in root["entries"]!!.jsonArray) {
            val entry = raw.jsonObject
            val rel = entry["path"]!!.jsonPrimitive.content
            if (!validSkillPath(rel)) throw IOException("Unsafe skill path")
            val mode = entry["mode"]!!.jsonPrimitive.int
            if (entry["directory"]?.jsonPrimitive?.content == "true") {
                directories[rel] = mode
            } else {
                val bytes = fs.read(store, "/opt/deck-dsh-home/skills/$name/$rel")
                    ?: throw IOException("Skill file is missing: $rel")
                val expectedSize = entry["size"]!!.jsonPrimitive.long
                val expectedHash = entry["sha256"]!!.jsonPrimitive.content
                if (bytes.size.toLong() != expectedSize || revision(bytes) != expectedHash) {
                    throw IOException("Skill changed while it was being read")
                }
                files[rel] = bytes
                modes[rel] = mode
            }
        }
        DshSkillContent(files, modes, directories)
    }

    override suspend fun publishSkill(
        name: String,
        files: Map<String, ByteArray>,
        modes: Map<String, Int>,
        directories: Map<String, Int>,
    ): Unit = withStore { store ->
        require(HarnessSkillFiles.validName(name)) { "Invalid skill name" }
        for (path in files.keys + directories.keys) {
            if (!validSkillPath(path)) {
                throw IOException("Unsafe skill path: $path")
            }
        }
        val manifest = buildJsonObject {
            put("files", buildJsonArray {
                for ((path, _) in files.toSortedMap()) {
                    add(buildJsonObject {
                        put("path", path)
                        put("mode", modes[path] ?: 420)
                    })
                }
            })
            put("directories", buildJsonArray {
                for ((path, mode) in directories.toSortedMap()) {
                    add(buildJsonObject {
                        put("path", path)
                        put("mode", mode)
                    })
                }
            })
        }
        fs.write(store, "/tmp/.deck-skill-manifest.json", manifest.toString().toByteArray(), 384)
        try {
            fs.run(store, "skill-stage-prepare", name, timeoutMs = 60_000)
            val stage = "/opt/deck-dsh-home/skills/.deck-skill-stage-$name"
            for ((path, bytes) in files.toSortedMap()) {
                fs.write(store, "$stage/$path", bytes, modes[path] ?: 420)
            }
            fs.run(store, "skill-publish", name, timeoutMs = 120_000)
            Unit
        } catch (failure: Throwable) {
            runCatching { fs.run(store, "skill-recover", timeoutMs = 30_000) }
            if (failure is IOException) throw failure
            throw IOException("Skill publication failed: ${failure.message}", failure)
        }
    }

    override suspend fun recoverSkills(): Unit = withStore { store ->
        fs.run(store, "skill-recover", timeoutMs = 60_000)
        Unit
    }

    private companion object {
        const val MAX_CONFIG_BYTES = 1024 * 1024
        fun validSkillPath(path: String): Boolean {
            if (path.isEmpty() || path.length > 4096 || path.startsWith('/') || path.contains('\u0000')) return false
            if (path.contains('\\') || path.contains(':')) return false
            if (path.any { it.isISOControl() }) return false
            val parts = path.split('/')
            return parts.size <= 32 && parts.all { it.isNotEmpty() && it.length <= 255 && it != "." && it != ".." }
        }
        const val DEFAULT_PROFILE_MANIFEST =
            "{\n  \"name\": \"dsh-profile-web\",\n  \"private\": true,\n  \"dependencies\": {},\n" +
                "  \"dsh\": {\n    \"profile\": {\n      \"bundles\": [\n        \"@deepseek-ai/dsh-base\",\n        \"@deepseek-ai/dsh-web-app\"\n      ]\n    }\n  }\n}\n"
    }
}
