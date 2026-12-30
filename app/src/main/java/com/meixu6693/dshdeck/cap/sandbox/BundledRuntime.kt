package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Janux uses the APK executable and a private, verified Alpine/Nix store. */
object BundledRuntime {
    const val ABI = "arm64-v8a"
    const val ASSET = "janux/closure.json"
    const val LIBRARY = "libjanux.so"
    const val STORE_NAME = "r"
    const val VERSION = "alpine321-nix-node26-r3"
    const val SHA256 = "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea"
    const val BYTES = 3850365L
    const val DISTRO = "alpine-3.21-nix"
    const val LIBC = "glibc"
    const val NODE_VERSION = BuildConfig.NODE_MAJOR
    const val NODE_ABI = BuildConfig.NODE_ABI
    const val NODE_DIST_VERSION = BuildConfig.NODE_DIST_VERSION
    const val ENGINE_SHA256 = BuildConfig.GUEST_SHA
    const val ENGINE_BYTES = BuildConfig.GUEST_BYTES
    internal const val RELEASE_FILE = "/etc/alpine-release"
    internal val releasePattern = Regex("3[.]21[.][0-9]+")
    internal const val VERIFY_RELEASE =
        "grep -q '^ID=alpine$' /etc/os-release && test -x /usr/bin/nix && test -x /usr/bin/bwrap"

    internal fun root(context: Context) = File(context.noBackupFilesDir, "j")

    class Variant(
        val abi: String,
        val asset: String,
        val version: String,
        val sha256: String,
        val bytes: Long,
    )

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null

    // Historical SHA-256 values identify existing stores only. The APK always uses ENGINE_SHA256.
    private val compatibleStoreWriters = BuildConfig.JANUX_STORE_WRITERS.split(',').toSet()
    private val digest = Regex("[0-9a-f]{64}")

    internal data class Installed(val version: String, val sha256: String, val writer: String, val installedAt: Long) {
        fun matches(version: String, archive: String) = this.version == version && sha256 == archive
    }

    internal fun acceptsWriter(sha256: String) = sha256 in compatibleStoreWriters
    internal fun isCurrent(store: Installed) = store.matches(VERSION, SHA256)

    /** A receipt for a previous image may allow migration. An incomplete record never does. */
    internal fun compatibleReceipt(root: File): Installed? = runCatching {
        require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        require(Files.isDirectory(File(root, STORE_NAME).toPath(), LinkOption.NOFOLLOW_LINKS))
        val marker = File(root, "runtime-installed.json")
        require(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.length() in 1L..4096L)
        val fields = Json.parseToJsonElement(marker.readText()).jsonObject
        fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
        require(text("backend") == "janux")
        val writer = text("libjanuxSha256")
        require(acceptsWriter(writer))
        val version = text("version")
        val hash = text("sha256")
        require(version.isNotBlank() && hash.matches(digest))
        val time = fields.getValue("installedAt").jsonPrimitive
        val installedAt = requireNotNull(time.longOrNull)
        require(!time.isString && installedAt > 0)
        Installed(version, hash, writer, installedAt)
    }.getOrNull()

    internal fun generation(
        root: File,
        version: String = VERSION,
        archive: String = SHA256,
    ): String? = compatibleReceipt(root)?.takeIf { it.matches(version, archive) }?.let {
        "${it.sha256}-${it.installedAt}"
    }
}
