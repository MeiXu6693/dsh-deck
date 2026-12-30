package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.os.Build
import java.io.File
import java.io.InputStream

/** Source archive and initialization action for the temporary store. */
data class RuntimeBundle(
    val version: String,
    val sha256: String,
    val maxBytes: Long,
    val maxEntries: Int,
    val open: suspend () -> InputStream,
    val abi: String = "",
    val bytes: Long = BundledRuntime.BYTES,
    val initialize: suspend (File) -> Unit = {},
    val alternate: RuntimeRecipe.Archive? = null,
    /** Best-effort cache cleanup after publishing the store, host receipt and completion record. */
    val onInstalled: () -> Unit = {},
) {
    companion object {
        fun bundled(context: Context): RuntimeBundle? {
            val variant = BundledRuntime.forAbis(Build.SUPPORTED_ABIS.toList()) ?: return null
            if (!hasAsset(context, variant.asset)) return null
            when (BundledRuntime.image) {
                GuestImage.AlpineNix -> return JanuxBootstrap(context).bundle(variant)
                GuestImage.Debian -> if (!hasAsset(context, BundledRuntime.SCRIPT)) return null
            }
            val bootstrap = DebianBootstrap(context)
            return RuntimeBundle(
                variant.version, variant.sha256,
                1536L shl 20, 1600,
                bootstrap::open, variant.abi, variant.bytes, bootstrap::initialize, bootstrap.alternate,
            )
        }

        private fun hasAsset(context: Context, asset: String): Boolean =
            runCatching { context.assets.open(asset).close() }.isSuccess
    }
}
