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
    /** Best-effort cache cleanup after publishing the store, host receipt and completion record. */
    val onInstalled: () -> Unit = {},
) {
    companion object {
        fun bundled(context: Context): RuntimeBundle? {
            val variant = BundledRuntime.forAbis(Build.SUPPORTED_ABIS.toList()) ?: return null
            if (!hasAsset(context, variant.asset)) return null
            return JanuxBootstrap(context).bundle(variant)
        }

        private fun hasAsset(context: Context, asset: String): Boolean =
            runCatching { context.assets.open(asset).close() }.isSuccess
    }
}
