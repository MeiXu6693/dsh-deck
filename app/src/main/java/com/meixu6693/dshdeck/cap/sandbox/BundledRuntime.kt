package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import java.io.File

/** One selected engine and a pinned image. The application downloads the environment on first use. */
object BundledRuntime {
    internal val backend = GuestBackend.selected
    internal val image = backend.image
    val STORE_NAME = backend.storeName
    private val receipt = RuntimeReceipt(backend)
    val ENGINE_SHA256 = receipt.engineSha
    val ENGINE_BYTES = receipt.engineBytes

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

    internal fun compatibleReceipt(root: File) = receipt.compatibleReceipt(root)
    internal fun acceptsWriter(sha256: String) = receipt.acceptsWriter(sha256)
    internal fun isCurrent(store: RuntimeReceipt.Installed) = store.matches(VERSION, receipt.installedHashes)

    internal fun generation(
        root: File,
        version: String = VERSION,
        archives: Set<String> = receipt.installedHashes,
    ) = receipt.generation(root, version, archives)

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null
}
