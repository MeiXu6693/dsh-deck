package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import java.io.File

/** Image selection belongs to the backend. Existing Debian stores keep their exact names. */
internal enum class GuestImage(
    val nameOnDisk: String, val distro: String, val version: String, val sha256: String, val bytes: Long,
    val releaseFile: String, val releasePattern: Regex, val verifyRelease: String,
) {
    Debian(
        "appine-debian13-rootfs", "debian-13-trixie", BuildConfig.RUNTIME_VERSION, BuildConfig.ROOTFS_SHA, BuildConfig.ROOTFS_BYTES,
        "/etc/debian_version", Regex("13[.][0-9]+"),
        "grep -q 'Debian GNU/Linux 13' /etc/os-release && grep -q 'VERSION_CODENAME=trixie' /etc/os-release",
    ),
    AlpineNix(
        "r", "alpine-3.21-nix", "alpine321-nix-node26-r3",
        "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea", 3850365L,
        "/etc/alpine-release", Regex("3[.]21[.][0-9]+"),
        "grep -q '^ID=alpine$' /etc/os-release && test -x /usr/bin/nix && test -x /usr/bin/bwrap",
    ),
}

/** A backend owns its store format and receipt keys. Selection is fixed for the process lifetime. */
internal enum class GuestBackend(val id: String, val image: GuestImage) {
    Appine("appine", GuestImage.Debian) {
        override fun create() = AppineRuntime()
    },
    Janux("janux", GuestImage.AlpineNix) {
        override fun create() = JanuxRuntime(
            File(nativeDir, library), File(sandbox, storeName), AndroidFdSys.gate,
        )
    };

    // Keep the historical Appine paths. Lab installs must not share receipts, work or DSH selection.
    // Keep Janux's private prefix short. Its /proc/self/fd translation can truncate
    // Bubblewrap's mount path when the absolute staging path is too long.
    fun root(context: Context) = if (this == Appine) File(context.filesDir, "sandbox")
        else File(context.noBackupFilesDir, "j")

    val storeName get() = image.nameOnDisk
    val library get() = "lib$id.so"
    val digestKey get() = "lib${id}Sha256"
    val bytesKey get() = "lib${id}Bytes"
    abstract fun create(): GuestRuntime

    companion object {
        private val default = entries.single { it.id == BuildConfig.GUEST_BACKEND }
        var selected = default
            private set

        private fun preferences(context: Context) =
            context.getSharedPreferences("deck-entry", Context.MODE_PRIVATE)

        // A stale preference, incomplete download or empty sandbox cannot opt a fresh install into Appine.
        fun switchTarget(context: Context): GuestBackend? = when {
            default != Janux -> null
            selected == Appine -> Janux
            RuntimeReceipt(Appine).generation(Appine.root(context)) != null -> Appine
            else -> null
        }

        @Synchronized fun selectForRestart(context: Context, target: GuestBackend): Boolean {
            if (target != switchTarget(context)) return false
            return preferences(context).edit().putString("local-runtime", target.id).commit()
        }

        fun undoSelection(context: Context) {
            preferences(context).edit().putString("local-runtime", selected.id).commit()
        }

        /** Only an explicitly confirmed, inactive store can be detached. Serialize with runtime switching. */
        @Synchronized fun detachAppine(context: Context, retired: File) {
            check(selected == Janux && switchTarget(context) == Appine)
            check(preferences(context).getString("local-runtime", null) != Appine.id)
            check(RuntimeReceipt(Janux).generation(Janux.root(context)) != null)
            check(!java.nio.file.Files.exists(retired.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            java.nio.file.Files.move(Appine.root(context).toPath(), retired.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }

        fun libraryDirectory(context: Context): File =
            if (selected == Appine && default == Janux) LegacyAppine.directory(context)
            else File(context.applicationInfo.nativeLibraryDir)

        private lateinit var nativeDir: File
        private lateinit var sandbox: File

        fun initialize(context: Context) {
            if (default == Appine) io.github.mthli.appine.Native.load(null)
            if (default == Janux && preferences(context).getString("local-runtime", null) == Appine.id) {
                if (switchTarget(context) == Appine && LegacyAppine.load(context)) {
                    selected = Appine
                } else {
                    preferences(context).edit().remove("local-runtime").apply()
                    android.widget.Toast.makeText(context, com.meixu6693.dshdeck.R.string.runtime_fallback,
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
            com.meixu6693.dshdeck.core.prompt.GuestPrompts.initialize(selected.id)
            nativeDir = libraryDirectory(context)
            sandbox = selected.root(context)
        }
    }
}

internal val SharedGuestRuntime: GuestRuntime by lazy { GuestBackend.selected.create() }

// Appine keeps the original host paths. Session indexes stay outside the guest's writable tree.
internal val Context.sessionFiles: File
    get() = if (GuestBackend.selected == GuestBackend.Appine) filesDir
        else File(noBackupFilesDir, "janux-sessions").apply { mkdirs() }

internal fun Context.sessionPreferences(name: String) =
    getSharedPreferences(if (GuestBackend.selected == GuestBackend.Appine) name else "janux-$name", Context.MODE_PRIVATE)
