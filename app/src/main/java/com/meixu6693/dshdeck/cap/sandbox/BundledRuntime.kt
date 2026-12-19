package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig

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
    const val KOFFI_VERSION = com.meixu6693.dshdeck.harness.DshInstall.KOFFI_VERSION
    const val LIBAPPINE_SHA256 = BuildConfig.APPINE_SHA
    const val LIBAPPINE_BYTES = BuildConfig.APPINE_BYTES

    // The previous digest is valid only for an already installed r1 store.
    private val installedHashes = setOf(SHA256, BuildConfig.ROOTFS_SWR_SHA, BuildConfig.ROOTFS_PREVIOUS_SHA)

    fun compatible(version: String, sha: String, lib: String): Boolean =
        lib == LIBAPPINE_SHA256 && version == VERSION && sha in installedHashes

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null
}
