package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.content.res.AssetManager
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import java.io.File
import java.io.IOException

/** The executable is supplied by the APK. Workspaces and session state stay outside the guest root. */
internal object JanuxHost {
    private lateinit var nativeDir: File
    private lateinit var root: File
    private lateinit var assets: AssetManager

    fun initialize(context: Context) {
        nativeDir = File(context.applicationInfo.nativeLibraryDir)
        root = BundledRuntime.root(context)
        assets = context.assets
    }

    fun bubblewrap(): ByteArray {
        val bytes = assets.open("janux/bwrap").use { it.readBytes() }
        if (bytes.size.toLong() != BuildConfig.JANUX_BWRAP_BYTES ||
            WorkspacePaths.sha256(bytes) != BuildConfig.JANUX_BWRAP_SHA
        ) {
            throw IOException("Janux Bubblewrap integrity check failed")
        }
        return bytes
    }

    val runtime: GuestRuntime by lazy {
        JanuxRuntime(File(nativeDir, BundledRuntime.LIBRARY), File(root, BundledRuntime.STORE_NAME), AndroidFdSys.gate) {
            if (BundledRuntime.generation(root) != null) bubblewrap() else null
        }
    }
}

internal val SharedGuestRuntime get() = JanuxHost.runtime

internal val Context.sessionFiles: File
    get() = File(noBackupFilesDir, "janux-sessions").apply { mkdirs() }

internal fun Context.sessionPreferences(name: String) =
    getSharedPreferences("janux-$name", Context.MODE_PRIVATE)
