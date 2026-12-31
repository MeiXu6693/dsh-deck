package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException

// Only the executable installed by Deck's 0.12.0 bootstrap is eligible for replacement.
private const val OLD_BWRAP_SHA = "639137e532d4ac4cc94cf2f6b790e361092cdac238586ebea1cd57124dd92bb2"

internal fun upgradeLegacyBwrap(store: File, files: WorkspaceFileGate, bundled: () -> ByteArray?): Boolean =
    upgradeJanuxDefault(store, files, "/usr/bin/bwrap", 493, 83_800) { bytes ->
        if (WorkspacePaths.sha256(bytes) == OLD_BWRAP_SHA) bundled() else null
    }

/** Replace a known Deck default only. False means the next command should retry. */
@Synchronized
internal fun upgradeJanuxDefault(
    store: File, files: WorkspaceFileGate, path: String, mode: Int, oldSize: Int,
    replacement: (ByteArray) -> ByteArray?,
): Boolean {
    val rel = path.removePrefix("/")
    fun current() = files.openRead(store, rel, under = rel.substringBeforeLast('/')).use { file ->
        if (file.size != oldSize.toLong() || (file.stat.mode and 0xfff) != mode) return@use null
        val bytes = file.read(0, oldSize + 1)
        if (bytes.size == oldSize) file.stat to bytes else null
    }
    return try {
        val (identity, original) = current() ?: return true
        val updated = replacement(original) ?: return true
        files.replaceFrom(store, rel, mode, preserveLinks = true) { out ->
            out.write(updated)
            // Check the original again after the temporary file is complete.
            val now = current()
            if (now == null || now.first != identity || !now.second.contentEquals(original)) {
                throw IOException("Janux default changed during upgrade")
            }
        }
        true
    } catch (_: SandboxError) {
        // Missing, linked or otherwise unsafe paths are never repaired through a guest link.
        true
    } catch (_: IOException) {
        // Leave the original usable if the asset or temporary file could not be verified.
        false
    }
}
