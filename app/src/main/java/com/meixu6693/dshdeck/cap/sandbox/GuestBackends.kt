package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import java.io.File

/** A backend owns its store format and receipt keys. Selection is fixed for the APK's lifetime. */
internal enum class GuestBackend(val id: String) {
    Appine("appine") {
        override fun create() = AppineRuntime()
    },
    Janux("janux") {
        override fun create() = JanuxRuntime(
            File(nativeDir, library), File(sandbox, storeName), AndroidFdSys.gate,
        )
    };

    // Keep the historical Appine paths. Lab installs must not share receipts, work or DSH selection.
    fun root(context: Context) = if (this == Appine) File(context.filesDir, "sandbox")
        else File(context.noBackupFilesDir, "sandbox-$id")

    val storeName get() = "$id-debian13-rootfs"
    val library get() = "lib$id.so"
    val digestKey get() = "lib${id}Sha256"
    val bytesKey get() = "lib${id}Bytes"
    abstract fun create(): GuestRuntime

    companion object {
        val selected = entries.single { it.id == BuildConfig.GUEST_BACKEND }
        private lateinit var nativeDir: File
        private lateinit var sandbox: File

        fun initialize(context: Context) {
            nativeDir = File(context.applicationInfo.nativeLibraryDir)
            sandbox = selected.root(context)
        }
    }
}

internal val SharedGuestRuntime: GuestRuntime by lazy { GuestBackend.selected.create() }
