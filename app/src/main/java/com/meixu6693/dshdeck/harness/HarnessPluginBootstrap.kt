package com.meixu6693.dshdeck.harness

import android.util.Log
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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

    private fun install(profile: File, runtime: File, name: String): Boolean {
        val source = moveRuntimeSeed(runtime, name)
        val modules = File(profile, "node_modules")
        val target = File(modules, name)
        val backup = File(modules, ".deck-previous-$name")
        val recoveredPrevious = !target.exists() && backup.exists()
        if (recoveredPrevious) move(backup, target)
        val manifestFile = File(profile, "package.json")
        val manifest = if (manifestFile.isFile) {
            json.parseToJsonElement(manifestFile.readText()) as? JsonObject
                ?: throw IOException("The DSH profile manifest is not a JSON object")
        } else templateManifest()
        val dependencies = manifest.objectValue("dependencies")
        val current = versionOf(target, name)
        val marker = File(profile, ".deck-default-plugins/$name")
        val previousMarker = marker.takeIf(File::isFile)?.readText()
        val managedVersion = previousMarker?.lineSequence()?.firstOrNull()
        val bundleWasRegistered = previousMarker?.lineSequence()?.drop(1)?.firstOrNull() == BUNDLE_MARKER

        // A plugin removed from the DSH profile should stay removed.
        if (bundleWasRegistered && manifestFile.isFile && name !in dependencies) return false
        // Preserve packages managed by the user, including their selection and dependency source.
        if (target.exists() && !backup.exists() && !recoveredPrevious &&
            (managedVersion == null || (current != null && current != managedVersion))
        ) return current != null && !hasBundle(target)

        // A runtime installed before bundles were published must not downgrade a migrated profile.
        val sourceVersion = versionOf(source, name)?.takeUnless { hasBundle(target) && !hasBundle(source) }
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
        val next = withDependency(manifest, name, version, enableBundle = bundle && !bundleWasRegistered)
        if (next != manifest) writeAtomically(manifestFile, json.encodeToString(JsonObject.serializer(), next) + "\n")
        if (bundle && !bundleWasRegistered) {
            marker.parentFile?.mkdirs()
            writeAtomically(marker, markerText(version, true))
        }
        if (backup.exists()) backup.deleteRecursively()
        return !bundle
    }

    private fun moveRuntimeSeed(runtime: File, name: String): File {
        val installed = moduleDir(runtime, name)
        val seed = seedDir(runtime, name)
        // DSH resolves bundles from the installation before checking the profile.
        // Keep the bootstrap copy under a different name so npm profile updates can load.
        // The same parent also preserves relative symlinks in an installed package.
        if (installed.exists()) move(installed, seed)
        return seed
    }

    private fun withDependency(manifest: JsonObject, name: String, version: String, enableBundle: Boolean): JsonObject {
        val dependencies = manifest.objectValue("dependencies")
        val next = manifest + ("dependencies" to JsonObject(dependencies + (name to JsonPrimitive(version))))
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
        val names = listOf("dsh-deck-bridge", "dsh-deck-touch")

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
