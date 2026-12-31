package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File

/** The launcher excludes host NIX_* settings. Nix reads this file inside the Linux store. */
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

    internal fun upgradeLegacy(store: File, files: WorkspaceFileGate): Boolean =
        upgradeJanuxDefault(store, files, PATH, MODE, legacy.size) { bytes ->
            if (bytes.contentEquals(legacy)) installed else null
        }
}
