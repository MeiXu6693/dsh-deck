package com.meixu6693.dshdeck.harness

import android.content.Context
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

/** Exposes the Web plugins installed with the runtime to DSH's persistent Web profile. */
internal class HarnessPluginBootstrap(private val context: Context) {
    suspend fun installDefaults(runtime: File): Set<String> = withContext(Dispatchers.IO) {
        lock.withLock {
            val profile = File(HarnessSkillLibrary.hostHome(context), "profiles/web")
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
        val modules = File(profile, "node_modules")
        val target = File(modules, name)
        val backup = File(modules, ".deck-previous-$name")
        val recoveredPrevious = !target.exists() && backup.exists()
        if (recoveredPrevious) move(backup, target)
        val current = versionOf(target, name)
        val marker = File(profile, ".deck-default-plugins/$name")
        val managedVersion = marker.takeIf(File::isFile)?.bufferedReader()?.use { it.readLine() }
        val source = moduleDir(runtime, name)
        val version = versionOf(source, name) ?: return current != null
        // Preserve a manually installed package, including one missing its entry point.
        if (target.exists() && managedVersion == null && !backup.exists()) return current != null
        if (current != null && current != managedVersion && !backup.exists() && !recoveredPrevious) return true
        if (current != version) {
            val staging = File(modules, ".deck-staging-$name")
            staging.deleteRecursively()
            check(source.copyRecursively(staging) && versionOf(staging, name) == version) {
                "Could not copy $name from the installed runtime"
            }
            if (backup.exists()) check(backup.deleteRecursively()) { "Could not clear previous $name" }
            if (target.exists()) move(target, backup)
            marker.parentFile?.mkdirs()
            writeAtomically(marker, version)
            try {
                move(staging, target)
            } catch (failure: IOException) {
                if (backup.exists()) {
                    move(backup, target)
                    current?.let { writeAtomically(marker, it) }
                }
                throw failure
            }
        }
        ensureDependency(profile, name, version)
        if (backup.exists()) backup.deleteRecursively()
        return true
    }

    private fun ensureDependency(profile: File, name: String, version: String) {
        val manifestFile = File(profile, "package.json")
        val manifest = if (manifestFile.isFile) {
            json.parseToJsonElement(manifestFile.readText()) as? JsonObject
                ?: throw IOException("The DSH profile manifest is not a JSON object")
        } else templateManifest()
        val dependencies = manifest["dependencies"] as? JsonObject ?: JsonObject(emptyMap())
        if (dependencies[name] == JsonPrimitive(version)) return
        val next = JsonObject(
            manifest + ("dependencies" to JsonObject(dependencies + (name to JsonPrimitive(version)))),
        )
        writeAtomically(manifestFile, json.encodeToString(JsonObject.serializer(), next) + "\n")
    }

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
        private val lock = Mutex()
        private val json = Json { prettyPrint = true }
        val names = listOf("dsh-deck-bridge", "dsh-deck-touch")

        fun installedVersions(runtime: File?): Map<String, String> {
            if (runtime == null) return emptyMap()
            return names.mapNotNull { name ->
                versionOf(moduleDir(runtime, name), name)?.let { name to it }
            }.toMap()
        }

        fun hasInstalledPlugins(runtime: File?): Boolean = installedVersions(runtime).size == names.size

        private fun moduleDir(runtime: File, name: String): File = File(runtime, "node_modules/$name")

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
                                "bundles" to JsonArray(
                                    listOf(
                                        JsonPrimitive("@deepseek-ai/dsh-base"),
                                        JsonPrimitive("@deepseek-ai/dsh-web-app"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
    }
}
