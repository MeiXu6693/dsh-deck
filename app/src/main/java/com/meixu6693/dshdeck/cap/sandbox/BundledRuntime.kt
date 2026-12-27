package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One selected engine and a pinned image. The application downloads the environment on first use. */
object BundledRuntime {
    internal val backend = GuestBackend.selected
    internal val image = backend.image
    val STORE_NAME = backend.storeName
    const val ENGINE_SHA256 = BuildConfig.GUEST_SHA
    const val ENGINE_BYTES = BuildConfig.GUEST_BYTES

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
    val VERSION = image.version
    val SHA256 = image.sha256
    val BYTES = image.bytes
    const val NODE_VERSION = BuildConfig.NODE_MAJOR
    const val NODE_ABI = BuildConfig.NODE_ABI
    const val NODE_DIST_VERSION = BuildConfig.NODE_DIST_VERSION
    const val LIBC = "glibc"
    val DISTRO = image.distro
    const val LIBAPPINE_SHA256 = BuildConfig.APPINE_SHA
    const val LIBAPPINE_BYTES = BuildConfig.APPINE_BYTES

    private val installedHashes = when (image) {
        GuestImage.Debian -> setOf(SHA256, BuildConfig.ROOTFS_SWR_SHA)
        GuestImage.AlpineNix -> setOf(SHA256)
    }

    // Add a previous engine digest only after checking its stores with the new engine.
    private val compatibleStoreWriters = if (backend == GuestBackend.Janux) {
        setOf(ENGINE_SHA256, "bd2e95e439f7fcf5dd4af476ee9e9464aa9ecf363d228b0fbb58ddf9a53a5632")
    } else setOf(ENGINE_SHA256)

    internal fun compatibleReceipt(root: File) = runCatching {
        val marker = File(root, "runtime-installed.json")
        require(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.length() in 1L..4096L)
        val fields = Json.parseToJsonElement(marker.readText()).jsonObject
        // Receipts predating the backend field were written exclusively by Appine.
        val tag = fields["backend"]?.jsonPrimitive
        if (tag == null) require(backend == GuestBackend.Appine)
        else require(tag.isString && tag.content == backend.id)
        val writer = fields.getValue(backend.digestKey).jsonPrimitive
        require(writer.isString && writer.content in compatibleStoreWriters)
        fields
    }.getOrNull()

    /** Validate the host-owned installation receipt before selecting or reusing the store. */
    internal fun generation(
        root: File,
        version: String = VERSION,
        archives: Set<String> = installedHashes,
    ): String? = runCatching {
        if (!Files.isDirectory(File(root, STORE_NAME).toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        val fields = compatibleReceipt(root) ?: return null
        fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
        val hash = text("sha256")
        val time = fields.getValue("installedAt").jsonPrimitive
        require(!time.isString && (time.longOrNull ?: 0L) > 0)
        require(text("version") == version && hash in archives)
        "$hash-$time"
    }.getOrNull()

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null
}
