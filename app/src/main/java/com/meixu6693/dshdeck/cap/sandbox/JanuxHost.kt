package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import java.io.File

/** The executable is supplied by the APK. Workspaces and session state stay outside the guest root. */
internal object JanuxHost {
    private lateinit var nativeDir: File
    private lateinit var root: File

    fun initialize(context: Context) {
        nativeDir = File(context.applicationInfo.nativeLibraryDir)
        root = BundledRuntime.root(context)
    }

    val runtime: GuestRuntime by lazy {
        JanuxRuntime(File(nativeDir, BundledRuntime.LIBRARY), File(root, BundledRuntime.STORE_NAME), AndroidFdSys.gate)
    }
}

internal val SharedGuestRuntime get() = JanuxHost.runtime

internal val Context.sessionFiles: File
    get() = File(noBackupFilesDir, "janux-sessions").apply { mkdirs() }

internal fun Context.sessionPreferences(name: String) =
    getSharedPreferences("janux-$name", Context.MODE_PRIVATE)
