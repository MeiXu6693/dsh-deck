package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException

/** Janux drops NIX_* at entry. Nix reads this file inside the Linux store instead. */
object JanuxNixConfig {
    private const val PATH = "/etc/nix/nix.conf"
    private const val MODE = 420 // 0644
    private const val BASE = "max-jobs = 0\nrequire-sigs = true\n"
    private val legacy = BASE.encodeToByteArray()
    private val installed = buildString {
        append(BASE)
        appendLine("experimental-features = nix-command flakes")
        appendLine("connect-timeout = 5")
        appendLine("stalled-download-timeout = 20")
        appendLine("download-attempts = 3")
        appendLine("narinfo-cache-negative-ttl = 60")
        appendLine("extra-substituters = ${DownloadMirror.nixExtraStores}")
        appendLine("!include /etc/nix/nix.local.conf")
    }.encodeToByteArray()

    /** The installer has a private candidate. Never use user settings or remote caches to realise it. */
    fun bootstrap(guest: GuestRuntime, store: File) {
        guest.writeFile(store, PATH, (BASE + "substituters = file:///tmp/deck-cache\n").encodeToByteArray(), MODE)
    }

    fun finishBootstrap(guest: GuestRuntime, store: File) {
        guest.writeFile(store, PATH, installed, MODE)
    }

    /** Only replace the old Deck default. Return false when a later launch should retry. */
    @Synchronized
    internal fun upgradeLegacy(store: File, files: WorkspaceFileGate): Boolean {
        val rel = PATH.drop(1)
        fun original() = files.openRead(store, rel, under = "etc/nix").use { file ->
            if (file.size == legacy.size.toLong() && (file.stat.mode and 0xfff) == MODE &&
                file.read(0, legacy.size + 1).contentEquals(legacy)
            ) file.stat else null
        }
        return try {
            val before = original() ?: return true
            files.replaceFrom(store, rel, MODE, preserveLinks = true) { out ->
                out.write(installed)
                // Recheck both the contents and file identity before the atomic rename.
                if (original() != before) throw IOException("Nix configuration changed during upgrade")
            }
            true
        } catch (_: SandboxError) {
            // Missing, linked or otherwise unsafe paths are never repaired through a guest link.
            true
        } catch (_: IOException) {
            // Keep the previous file usable and retry on a later launch, even after a full disk.
            false
        }
    }
}
