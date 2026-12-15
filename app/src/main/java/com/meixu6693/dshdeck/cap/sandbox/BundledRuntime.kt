package com.meixu6693.dshdeck.cap.sandbox

/**
 * Fixed Appine upstream assets and versions shipped in the single APK.
 * The same values live in tools/appine/manifest.json and assets/appine/MANIFEST.json;
 * unit tests compare all three with the actual files.
 */
object BundledRuntime {
    // Never reuse or rotate the legacy runtime tree when upgrading from 0.1.93.
    const val STORE_NAME = "appine-rootfs"

    class Variant(
        val abi: String,
        val asset: String,
        val version: String,
        val sha256: String,
        val bytes: Long,
        val fileBytes: Long,
        val entries: Int,
    )

    const val ABI = "arm64-v8a"
    const val ASSET = "appine/rootfs.tgz"
    const val VERSION = "node26.15.0-abi147-dsh0.2.2-rc.5-koffi3.1.3-5a5e5a04d12e"
    const val SHA256 = "5a5e5a04d12ea48b57e7c9638a3aa494e279e303de7537a5d11179e6b0113be7"
    const val BYTES = 342825968L
    const val FILE_BYTES = 1289396560L
    const val ENTRIES = 105564

    const val NODE_VERSION = "26.15.0"
    const val NODE_ABI = 147
    const val DSH_VERSION = "0.2.2-rc.5"
    const val KOFFI_VERSION = "3.1.3"

    const val PNPM_ASSET = "harness/pnpm.zip"
    const val PNPM_SHA256 = "f8c8310c5cf7d8fcc814443f60078e8059750485ec010d4e735713aee4eff7e5"
    const val PNPM_BYTES = 6019201L
    const val LIBAPPINE_SHA256 = "8824a458a20ad4dece527c62293e859639c7e3e5204dfba3eaa2a0d6fd29b319"
    const val LIBAPPINE_BYTES = 11106912L

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES, FILE_BYTES, ENTRIES)

    /** Only the arm64-v8a Appine runtime is shipped; unsupported ABIs fail explicitly. */
    fun forAbis(abis: List<String>): Variant? =
        if (ABI in abis) arm64 else null
}
