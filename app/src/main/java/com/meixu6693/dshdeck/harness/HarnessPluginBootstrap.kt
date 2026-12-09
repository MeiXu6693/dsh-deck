package com.meixu6693.dshdeck.harness

import android.util.Log
import com.meixu6693.dshdeck.about.AppVersion
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/** Registers the npm-installed Deck plugins in the persistent Web profile. */
internal class HarnessPluginBootstrap(private val home: File) {
    /** Returns only old packages that still need direct entries in the command-line patch. */
    suspend fun installDefaults(runtime: File): Set<String> = withContext(Dispatchers.IO) {
        lock.withLock {
            val profile = File(home, "profiles/web")
            names.filterTo(mutableSetOf()) { name ->
                try {
                    install(profile, runtime, name)
                } catch (failure: Exception) {
                    Log.w(TAG, "Could not configure Web plugin $name", failure)
                    false
                }
            }
        }
    }

    private val webProfile get() = File(home, "profiles/web")

    /**
     * 旧 profile 是「bridge + touch 两个顶层包」，最终设计只有一个组合包。
     * 清掉顶层旧依赖与目录，返回是否真的发生过迁移（调用方据此重装组合包）。
     */
    suspend fun dropLegacyBundles(): Boolean = lock.withLock {
        val profile = webProfile
        val manifestFile = File(profile, "package.json")
        if (!manifestFile.isFile) return@withLock false
        val root = json.parseToJsonElement(manifestFile.readText()) as? JsonObject ?: return@withLock false
        val legacy = setOf("dsh-deck-touch", "dsh-deck-phone")
        var changed = false
        val deps: MutableMap<String, JsonElement> =
            (root["dependencies"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        for (name in legacy) if (deps.remove(name) != null) changed = true
        val dsh: MutableMap<String, JsonElement> = (root["dsh"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val prof: MutableMap<String, JsonElement> =
            (dsh["profile"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val bundles: MutableList<JsonElement> = (prof["bundles"] as? JsonArray)?.toMutableList() ?: mutableListOf()
        val before = bundles.size
        bundles.removeAll { element -> (element as? JsonPrimitive)?.contentOrNull in legacy }
        if (bundles.size != before) changed = true
        for (name in legacy) {
            val dir = File(profile, "node_modules/$name")
            if (dir.exists() && dir.deleteRecursively()) changed = true
        }
        if (!changed) return@withLock false
        val next = buildJsonObject {
            root.forEach { (key, value) -> if (key != "dependencies" && key != "dsh") put(key, value) }
            put("dependencies", JsonObject(deps))
            put("dsh", buildJsonObject {
                dsh.forEach { (key, value) -> if (key != "profile") put(key, value) }
                put("profile", buildJsonObject {
                    prof.forEach { (key, value) -> if (key != "bundles") put(key, value) }
                    put("bundles", buildJsonArray { bundles.forEach { add(it) } })
                })
            })
        }
        manifestFile.writeText(next.toString())
        true
    }
    fun profileVersion(name: String): String? {
        require(name in names)
        return versionOf(File(webProfile, "node_modules/$name"), name)
    }

    suspend fun applyUpdate(runtime: File, downloaded: File, name: String, version: String) {
        require(name in names && versionOf(downloaded, name) == version && hasBundle(downloaded))
        val manifest = json.parseToJsonElement(File(downloaded, "package.json").readText()) as JsonObject
        // 依赖由 npm 解析（组合包内部组件正常声明），这里不再限制。
        lock.withLock {
            val seed = moveRuntimeSeed(runtime, name)
            val stagedSeed = Files.createTempDirectory(seed.parentFile!!.toPath(), ".deck-update-").toFile()
            try {
                check(downloaded.copyRecursively(stagedSeed, overwrite = true))
                install(webProfile, runtime, name, explicitSource = downloaded)
                check(profileVersion(name) == version) { "插件版本未切换成功" }
                // Replace the runtime's seed only after the Web profile accepted the package.
                val previous = Files.createTempDirectory(seed.parentFile!!.toPath(), ".deck-old-").toFile()
                if (seed.exists()) move(seed, previous)
                try {
                    move(stagedSeed, seed)
                } catch (failure: IOException) {
                    if (File(previous, "package.json").isFile) move(previous, seed)
                    throw failure
                } finally {
                    previous.deleteRecursively()
                }
            } finally {
                stagedSeed.deleteRecursively()
            }
        }
    }

    private fun install(profile: File, runtime: File, name: String, explicitSource: File? = null): Boolean {
        val source = explicitSource ?: moveRuntimeSeed(runtime, name)
        val modules = File(profile, "node_modules")
        val target = File(modules, name)
        val backup = File(modules, ".deck-previous-$name")
        val recoveredPrevious = !target.exists() && backup.exists()
        if (recoveredPrevious) move(backup, target)
        val manifestFile = File(profile, "package.json")
        var manifest = if (manifestFile.isFile) {
            json.parseToJsonElement(manifestFile.readText()) as? JsonObject
                ?: throw IOException("The DSH profile manifest is not a JSON object")
        } else templateManifest()
        // 随包插件的依赖必须写成 file: 形式。写裸版本号时，本地版本一旦领先于已发布版本，
        // pnpm 解析整个 importer 就会失败，表现为「任何插件都装不上」（ERR_PNPM_NO_MATCHING_VERSION）。
        val spec = "file:node_modules/$name"
        val deps0 = manifest.objectValue("dependencies")
        val existing = (deps0[name] as? JsonPrimitive)?.content
        // 只迁移「裸版本号/区间」这类我们写出来的 spec；用户自己指定的 git:/file:/http: 原样保留。
        val ours = existing != null && BARE_VERSION.containsMatchIn(existing)
        if (ours && existing != spec) {
            manifest = JsonObject(manifest + ("dependencies" to JsonObject(deps0 + (name to JsonPrimitive(spec)))))
            writeAtomically(manifestFile, json.encodeToString(JsonObject.serializer(), manifest) + "\n")
        }
        val dependencies = manifest.objectValue("dependencies")
        val current = versionOf(target, name)
        val marker = File(profile, ".deck-default-plugins/$name")
        val previousMarker = marker.takeIf(File::isFile)?.readText()
        val managedVersion = previousMarker?.lineSequence()?.firstOrNull()
        val bundleWasRegistered = previousMarker?.lineSequence()?.drop(1)?.firstOrNull() == BUNDLE_MARKER

        // A plugin removed from the DSH profile should stay removed.
        if (explicitSource == null && bundleWasRegistered && manifestFile.isFile && name !in dependencies) return false
        // Preserve packages managed by the user, including their selection and dependency source.
        if (explicitSource == null && target.exists() && !backup.exists() && !recoveredPrevious &&
            (managedVersion == null || (current != null && current != managedVersion))
        ) return current != null && !hasBundle(target)

        // A runtime installed before bundles were published must not downgrade a migrated profile.
        val sourceVersion = versionOf(source, name)?.takeUnless {
            explicitSource == null && (
                (hasBundle(target) && !hasBundle(source)) ||
                    (current != null && AppVersion.isNewer(current, it))
                )
        }
        val version = sourceVersion ?: current ?: return false
        if (sourceVersion != null && (current != sourceVersion || (!hasBundle(target) && hasBundle(source)))) {
            val staging = File(modules, ".deck-staging-$name")
            staging.deleteRecursively()
            check(source.copyRecursively(staging) && versionOf(staging, name) == version) {
                "Could not copy $name from the installed runtime"
            }
            if (backup.exists()) check(backup.deleteRecursively()) { "Could not clear previous $name" }
            if (target.exists()) move(target, backup)
            marker.parentFile?.mkdirs()
            try {
                writeAtomically(marker, markerText(version, bundleWasRegistered))
                move(staging, target)
            } catch (failure: IOException) {
                if (backup.exists()) move(backup, target)
                if (previousMarker == null) marker.delete() else writeAtomically(marker, previousMarker)
                throw failure
            }
        }

        val bundle = hasBundle(target)
        val enableBundle = bundle && (!bundleWasRegistered || (explicitSource != null && name !in dependencies))
        val next = withDependency(manifest, name, enableBundle = enableBundle)
        if (next != manifest) writeAtomically(manifestFile, json.encodeToString(JsonObject.serializer(), next) + "\n")
        if (bundle && (!bundleWasRegistered || explicitSource != null)) {
            marker.parentFile?.mkdirs()
            writeAtomically(marker, markerText(version, true))
        }
        if (backup.exists()) backup.deleteRecursively()
        return !bundle
    }

    private val BARE_VERSION = Regex("""^[~^]?\d+\.\d+\.\d+""")

    private fun moveRuntimeSeed(runtime: File, name: String): File {
        val installed = moduleDir(runtime, name)
        val seed = seedDir(runtime, name)
        // DSH resolves bundles from the installation before checking the profile.
        // Keep the bootstrap copy under a different name so npm profile updates can load.
        // The same parent also preserves relative symlinks in an installed package.
        if (installed.exists()) move(installed, seed)
        return seed
    }

    private fun withDependency(manifest: JsonObject, name: String, enableBundle: Boolean): JsonObject {
        val dependencies = manifest.objectValue("dependencies")
        // 永远指向 profile 里那份包，避免写出 registry 上不存在的版本号。
        val spec = "file:node_modules/$name"
        val next = manifest + ("dependencies" to JsonObject(dependencies + (name to JsonPrimitive(spec))))
        if (!enableBundle) return JsonObject(next)

        val dsh = manifest.objectValue("dsh")
        val profile = dsh.objectValue("profile")
        val bundles = profile["bundles"] as? JsonArray ?: defaultBundles
        val entry = JsonPrimitive(name)
        if (entry in bundles) return JsonObject(next)
        val updatedProfile = JsonObject(profile + ("bundles" to JsonArray(bundles + entry)))
        return JsonObject(next + ("dsh" to JsonObject(dsh + ("profile" to updatedProfile))))
    }

    private fun hasBundle(directory: File): Boolean = runCatching {
        val manifest = json.parseToJsonElement(File(directory, "package.json").readText()) as JsonObject
        val bundle = manifest.objectValue("dsh").objectValue("bundle")
        val patch = (bundle["patch"] as? JsonPrimitive)?.content ?: return false
        File(directory, patch).isFile
    }.getOrDefault(false)

    private fun markerText(version: String, registered: Boolean): String =
        if (registered) "$version\n$BUNDLE_MARKER\n" else version

    private fun JsonObject.objectValue(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(text)
        move(tmp, file)
    }

    private fun move(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        private const val TAG = "HarnessPluginBootstrap"
        private const val BUNDLE_MARKER = "profile-bundle"
        private val defaultBundles = JsonArray(listOf(
            JsonPrimitive("@deepseek-ai/dsh-base"),
            JsonPrimitive("@deepseek-ai/dsh-web-app"),
        ))
        private val lock = Mutex()
        private val json = Json { prettyPrint = true }
        // 最终设计：Deck 组合包就是一个 npm 包（内含 phone/touch 组件），插件列表只出现一条。
        val names = listOf("dsh-deck-bridge")

        fun installedVersions(runtime: File?): Map<String, String> {
            if (runtime == null) return emptyMap()
            return names.mapNotNull { name ->
                (versionOf(moduleDir(runtime, name), name) ?: versionOf(seedDir(runtime, name), name))
                    ?.let { name to it }
            }.toMap()
        }


        fun hasInstalledPlugins(runtime: File?): Boolean = installedVersions(runtime).size == names.size

        private fun moduleDir(runtime: File, name: String): File = File(runtime, "node_modules/$name")

        private fun seedDir(runtime: File, name: String): File = File(runtime, "node_modules/.deck-profile-seed-$name")

        private fun versionOf(directory: File, name: String): String? = runCatching {
            if (!File(directory, "lib/index.js").isFile || !File(directory, "lib/client.js").isFile) return null
            val manifest = json.parseToJsonElement(File(directory, "package.json").readText()) as? JsonObject
                ?: return null
            if (manifest["name"] != JsonPrimitive(name)) return null
            (manifest["version"] as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
        }.getOrNull()

        /** The shipped Web template: bundle order is the runtime's own default. */
        private fun templateManifest(): JsonObject = JsonObject(
            mapOf(
                "name" to JsonPrimitive("dsh-profile-web"),
                "private" to JsonPrimitive(true),
                "dependencies" to JsonObject(emptyMap()),
                "dsh" to JsonObject(
                    mapOf(
                        "profile" to JsonObject(
                            mapOf(
                                "bundles" to defaultBundles,
                            ),
                        ),
                    ),
                ),
            ),
        )
    }
}
