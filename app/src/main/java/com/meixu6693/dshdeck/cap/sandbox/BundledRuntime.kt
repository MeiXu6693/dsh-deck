package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig

/** APK contains the installer recipe and Appine. Rootfs bytes come from Alpine. */
object BundledRuntime {
    // Never reuse or rotate the legacy runtime tree when upgrading from 0.1.93.
    const val STORE_NAME = "appine-rootfs"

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
    const val KOFFI_VERSION = com.meixu6693.dshdeck.harness.DshInstall.KOFFI_VERSION
    const val LIBAPPINE_SHA256 = BuildConfig.APPINE_SHA
    const val LIBAPPINE_BYTES = BuildConfig.APPINE_BYTES

    // Existing stores retain their generation and downloaded DSH selection.
    /** Stores initialized by the previous recipe stay runnable until an explicit candidate upgrade. */
    const val PREVIOUS_VERSION = "alpine325-node26-r1"
    const val LEGACY_VERSION = "node26.15.0-abi147-b2356a3c2cbb"
    const val LEGACY_SHA256 = "b2356a3c2cbb400165f7da1856babeba93acb52321b14342ae2d53e78d59915a"
    fun compatible(version: String, sha: String, lib: String): Boolean =
        lib == LIBAPPINE_SHA256 && ((version == VERSION && sha == SHA256) ||
            (version == PREVIOUS_VERSION && sha == SHA256) ||
            (version == LEGACY_VERSION && sha == LEGACY_SHA256))

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null
}
