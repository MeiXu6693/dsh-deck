package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** APK contains the Debian 13 recipe and Appine. Rootfs and Node bytes are verified before use. */
object BundledRuntime {
    const val STORE_NAME = "appine-debian13-rootfs"

    class Variant(
        val abi: String,
        val asset: String,
        val version: String,
        val sha256: String,
        val bytes: Long,
    )

    const val ABI = "arm64-v8a"
    const val ASSET = "appine/MANIFEST.json"
    const val SCRIPT = "appine/init.sh"
    const val VERSION = BuildConfig.RUNTIME_VERSION
    const val SHA256 = BuildConfig.ROOTFS_SHA
    const val BYTES = BuildConfig.ROOTFS_BYTES
    const val NODE_VERSION = BuildConfig.NODE_MAJOR
    const val NODE_ABI = BuildConfig.NODE_ABI
    const val NODE_DIST_VERSION = BuildConfig.NODE_DIST_VERSION
    const val LIBC = "glibc"
    const val DISTRO = "debian-13-trixie"
    const val LIBAPPINE_SHA256 = BuildConfig.APPINE_SHA
    const val LIBAPPINE_BYTES = BuildConfig.APPINE_BYTES

    private val installedHashes = setOf(SHA256, BuildConfig.ROOTFS_SWR_SHA)

    /** Validate the host-owned installation receipt before selecting or reusing the store. */
    internal fun generation(
        root: File,
        version: String = VERSION,
        archives: Set<String> = installedHashes,
    ): String? = runCatching {
        val marker = File(root, "runtime-installed.json")
        if (!Files.isDirectory(File(root, STORE_NAME).toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) || marker.length() !in 1L..4096L
        ) return null
        val fields = Json.parseToJsonElement(marker.readText()).jsonObject
        fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
        val hash = text("sha256")
        val time = fields.getValue("installedAt").jsonPrimitive
        require(!time.isString && (time.longOrNull ?: 0L) > 0)
        require(text("version") == version && text("libappineSha256") == LIBAPPINE_SHA256 && hash in archives)
        "$hash-$time"
    }.getOrNull()

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null
}
