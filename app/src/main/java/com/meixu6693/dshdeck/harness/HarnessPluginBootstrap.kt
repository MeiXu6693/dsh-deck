package com.meixu6693.dshdeck.harness

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Seeds the DSH SDK profile with the plugins Deck bundles inside the APK.
 *
 * The embedded runtime has neither pnpm nor network access, so `dsh plugin add`
 * cannot run on the device. This launcher materializes the same on-disk shape a
 * package-manager install would leave behind: the package tree under
 * `<profile>/node_modules/<name>` plus its `dependencies` entry in the profile
 * manifest. DSH's profile loader treats a manifest dependency as a resolvable
 * local package, and the `deck-sdk.yml` overlay inserts the plugin's loader row,
 * so the host mounts it without a package manager.
 *
 * The profile lives in `<app>/no_backup/dsh-host/profiles/sdk`, mounted into the
 * sandbox as `/opt/deck-dsh-home/profiles/sdk`.
 */
internal class HarnessPluginBootstrap(private val context: Context) {
    /**
     * Idempotent: a plugin whose marker already matches this APK's version code
     * and bundled version is left untouched. Any mismatch (new APK, interrupted
     * copy, deleted files) rewrites the package and re-merges the dependency.
     * Failures are logged, never thrown: an unseeded plugin leaves one unresolved
     * loader row, which DSH reports and skips while every other plugin mounts.
     */
    suspend fun installDefaults(profileId: String = PROFILE) = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val profile = profileDir(context, profileId)
                for (plugin in BUNDLED) install(profile, plugin, profileId)
            } catch (failure: Throwable) {
                Log.w(TAG, "Bundled DSH plugins were not seeded", failure)
            }
        }
    }

    private fun install(profile: File, plugin: BundledPlugin, profileId: String) {
        val modules = File(profile, "node_modules")
        val target = File(modules, plugin.name)
        val marker = File(profile, "$MARKER_DIR/${plugin.name}")
        val stamp = bundledStamp(plugin.version, BuildConfig.VERSION_CODE, assetDigest(plugin.asset))
        val installed = target.isDirectory && stampOf(marker) == stamp &&
            File(target, plugin.entry).isFile && versionOf(File(target, "package.json")) == plugin.version
        if (installed) return
        if (!modules.isDirectory && !modules.mkdirs()) throw IOException("Could not create $modules")
        // Scoped names nest one directory deep (@scope/name), so the target parent may not exist yet.
        target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Could not create $it") }
        marker.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Could not create $it") }
        val staging = File(modules, STAGING_PREFIX + plugin.name)
        staging.deleteRecursively()
        copyAssetTree(plugin.asset, staging)
        val copied = versionOf(File(staging, "package.json"))
        check(copied == plugin.version) { "Bundled ${plugin.name} is $copied, expected ${plugin.version}" }
        check(File(staging, plugin.entry).isFile) { "Bundled ${plugin.name} has no ${plugin.entry}" }
        if (target.exists() && !target.deleteRecursively()) throw IOException("Could not replace $target")
        if (!staging.renameTo(target)) throw IOException("Could not publish $target")
        ensureDependency(profile, plugin, profileId)
        writeAtomically(marker, stamp)
    }

    /**
     * Merge the plugin into the profile's `dependencies` while preserving every
     * other manifest field (bundle list, name, user edits). A manifest created
     * here matches what DSH's own `initProfile` would write for the sdk template.
     */
    private fun ensureDependency(profile: File, plugin: BundledPlugin, profileId: String) {
        val manifestFile = File(profile, "package.json")
        val manifest = if (manifestFile.isFile) {
            json.parseToJsonElement(manifestFile.readText()) as? JsonObject
                ?: throw IOException("The DSH profile manifest is not a JSON object")
        } else templateManifest(profileId)
        val dependencies = manifest["dependencies"] as? JsonObject ?: JsonObject(emptyMap())
        if (dependencies[plugin.name] == JsonPrimitive(plugin.version)) return
        val next = JsonObject(
            manifest + ("dependencies" to JsonObject(dependencies + (plugin.name to JsonPrimitive(plugin.version)))),
        )
        writeAtomically(manifestFile, json.encodeToString(JsonObject.serializer(), next) + "\n")
    }

    /** SHA-256 over the packaged asset tree, so a same-version rebuild still refreshes the profile. */
    private fun assetDigest(asset: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun visit(path: String) {
            val children = context.assets.list(path).orEmpty().sorted()
            if (children.isEmpty()) {
                digest.update(path.toByteArray())
                context.assets.open(path).use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                return
            }
            digest.update((path + "/").toByteArray())
            for (child in children) visit("$path/$child")
        }
        visit(asset)
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun copyAssetTree(asset: String, target: File) {
        val children = context.assets.list(asset).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Could not create $it") }
            context.assets.open(asset).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        if (!target.isDirectory && !target.mkdirs()) throw IOException("Could not create $target")
        for (child in children) copyAssetTree("$asset/$child", File(target, child))
    }

    private fun versionOf(manifest: File): String? = runCatching {
        (json.parseToJsonElement(manifest.readText()) as? JsonObject)
            ?.get("version")?.let { (it as? JsonPrimitive)?.content }
    }.getOrNull()

    private fun stampOf(marker: File): String? =
        if (marker.isFile) runCatching { marker.readText() }.getOrNull() else null

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(text)
        Files.move(
            tmp.toPath(), file.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private class BundledPlugin(val name: String, val version: String, val asset: String, val entry: String = MAIN_ENTRY)

    companion object {
        private const val TAG = "HarnessPluginBootstrap"
        private const val PROFILE = "sdk"
        private const val MARKER_DIR = ".deck-default-plugins"
        private const val STAGING_PREFIX = ".deck-staging-"
        private const val MAIN_ENTRY = "lib/index.js"
        private val lock = Mutex()
        private val json = Json { prettyPrint = true }
        private val BUNDLED = listOf(
            BundledPlugin(
                name = "dsh-client-auto-continue",
                version = "0.21.1",
                asset = "harness/plugins/dsh-client-auto-continue",
            ),
            BundledPlugin(
                name = "dsh-mnemon",
                version = "0.5.56",
                asset = "harness/plugins/dsh-mnemon",
            ),
            BundledPlugin(
                name = "dsh-auto-approve",
                version = "0.7.1",
                asset = "harness/plugins/dsh-auto-approve",
                entry = "index.js",
            ),
            BundledPlugin(
                name = "@deepseek-ai/dsh-timeline",
                version = "0.2.3-alpha.3",
                asset = "harness/plugins/@deepseek-ai/dsh-timeline",
                entry = "lib/index.js",
            ),
            BundledPlugin(
                name = "dsh-deck-bridge",
                version = "0.2.4",
                asset = "harness/plugins/dsh-deck-bridge",
                entry = "lib/index.js",
            ),
            BundledPlugin(
                name = "dsh-deck-touch",
                version = "0.1.0",
                asset = "harness/plugins/dsh-deck-touch",
                entry = "lib/index.js",
            ),
        )

        fun profileDir(context: Context, profileId: String = PROFILE): File =
            File(HarnessSkillLibrary.hostHome(context), "profiles/$profileId")

        /** The shipped sdk template: bundle order is the runtime's own default. */
        private fun templateManifest(profileId: String): JsonObject = JsonObject(
            mapOf(
                "name" to JsonPrimitive("dsh-profile-$profileId"),
                "private" to JsonPrimitive(true),
                "dependencies" to JsonObject(emptyMap()),
                "dsh" to JsonObject(
                    mapOf(
                        "profile" to JsonObject(
                            mapOf(
                                "bundles" to JsonArray(
                                    listOf(
                                        JsonPrimitive("@deepseek-ai/dsh-base"),
                                        JsonPrimitive(if (profileId == "web") "@deepseek-ai/dsh-web-app" else "@deepseek-ai/dsh-sdk-app"),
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
