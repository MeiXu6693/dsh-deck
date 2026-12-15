package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.os.Build
import java.io.InputStream

/** One bundled Appine runtime asset; digests come from tools/appine/manifest.json. */
class RuntimeBundle(
    val version: String,
    val sha256: String,
    val maxBytes: Long,
    val maxEntries: Int,
    val open: () -> InputStream,
    val abi: String = "",
    val bytes: Long = BundledRuntime.BYTES,
) {
    companion object {
        fun bundled(context: Context): RuntimeBundle? {
            val variant = BundledRuntime.forAbis(Build.SUPPORTED_ABIS.toList()) ?: return null
            if (!hasAsset(context, variant.asset)) return null
            return RuntimeBundle(
                variant.version, variant.sha256,
                variant.fileBytes + variant.fileBytes / 4 + (64L shl 20), variant.entries + 1000,
                { context.assets.open(variant.asset) }, variant.abi, variant.bytes,
            )
        }

        private fun hasAsset(context: Context, asset: String): Boolean =
            runCatching { context.assets.open(asset).close() }.isSuccess
    }
}
