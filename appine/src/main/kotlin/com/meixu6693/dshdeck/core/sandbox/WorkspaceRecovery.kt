package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.SandboxError
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption

/**
 * A session can outlive the Android process. Record its starting fingerprints before launching
 * the first guest, independently of the shorter-lived host rollback journal.
 */
internal class WorkspaceRecovery(journal: File, private val domain: String) {
    private val active = File(journal.path + ".active")
    private val last = File(journal.path + ".last")
    private var completed: Pair<String, Map<String, WorkspaceSnapshotFile>>? = null

    data class Baseline(val files: Map<String, WorkspaceSnapshotFile>, val unfinished: Boolean)

    fun save(generation: String, entries: Map<String, WorkspaceSnapshotFile>) {
        val previous = completed
        completed = null
        // A subsequent unchanged session only needs two renames, even for large workspaces.
        if (previous != null && generation == previous.first && entries == previous.second &&
            Files.notExists(active.toPath(), NOFOLLOW_LINKS) && Files.isRegularFile(last.toPath(), NOFOLLOW_LINKS)
        ) {
            Files.move(last.toPath(), active.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return
        }
        writeWorkspaceRecord(active) { out ->
            out.writeInt(MAGIC)
            out.writeUTF(domain)
            out.writeUTF(generation)
            out.writeInt(entries.size)
            for ((path, entry) in entries) {
                out.writeUTF(path)
                out.writeLong(entry.size)
                out.writeUTF(entry.sha256)
                out.writeByte(entry.executeBits)
            }
        }
    }

    fun load(generation: String, maxFiles: Int, maxBytes: Long): Baseline? {
        val unfinished = !Files.notExists(active.toPath(), NOFOLLOW_LINKS)
        val path = if (unfinished) active.toPath() else last.toPath()
        if (Files.notExists(path, NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Invalid workspace baseline")
        return DataInputStream(Files.newInputStream(path, NOFOLLOW_LINKS).buffered()).use { input ->
            if (input.readInt() != MAGIC || input.readUTF() != domain || input.readUTF() != generation) {
                if (!unfinished) return null
                throw SandboxError("workspace_conflict", "A different environment has unfinished changes.", true)
            }
            val count = input.readInt()
            if (count !in 0..maxFiles) throw IOException("Invalid workspace file count")
            var remaining = maxBytes
            val result = HashMap<String, WorkspaceSnapshotFile>()
            repeat(count) {
                val rel = WorkspacePaths.normalize(input.readUTF())
                val length = input.readLong()
                val hash = input.readUTF()
                val mode = input.readUnsignedByte()
                if (rel in result || length !in 0L..remaining || !hash.matches(HASH) || mode and EXECUTE_BITS != mode) {
                    throw IOException("Invalid workspace baseline entry")
                }
                remaining -= length
                result[rel] = WorkspaceSnapshotFile(length, hash, mode)
            }
            if (input.read() != -1) throw IOException("Invalid workspace baseline length")
            Baseline(result, unfinished)
        }
    }

    fun complete(generation: String, entries: Map<String, WorkspaceSnapshotFile>) {
        Files.move(active.toPath(), last.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        completed = generation to entries
    }

    private companion object {
        const val MAGIC = 0x44575331 // DWS1
        val HASH = Regex("[0-9a-f]{64}")
    }
}
