package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.SandboxError
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The journal and session baseline live outside the guest and host work trees. */
internal fun writeWorkspaceRecord(file: File, write: (DataOutputStream) -> Unit) {
    val parent = file.absoluteFile.parentFile!!
    parent.mkdirs()
    // A killed process can leave an entire before-image here. Reclaim only this record's own
    // staging path. No host mutation is permitted until the rename below succeeds.
    val tmp = parent.toPath().resolve(file.name + ".writing")
    Files.deleteIfExists(tmp)
    try {
        FileChannel.open(tmp, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
            val out = DataOutputStream(Channels.newOutputStream(channel).buffered())
            write(out)
            out.flush()
            channel.force(true)
        }
        Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(tmp)
    }
}

/**
 * Store before-images in a single atomic file. Keep only offsets and fingerprints in RAM.
 * Recovery validates the entire record before applying any undo operation.
 */
internal class WorkspaceJournal(private val file: File?, private val domain: String, private val generation: String) {
    class Undo(
        val before: WorkspaceSnapshotFile?,
        val afterHash: String?,
        val afterBits: Int?,
        val offset: Long = -1,
        val memory: WorkspaceData? = null,
    )

    fun prepare(
        changes: Map<String, WorkspaceSnapshotFile?>,
        baseline: Map<String, WorkspaceSnapshotFile>,
        readHost: (String) -> WorkspaceData?,
    ): Map<String, Undo> {
        fun checked(rel: String): WorkspaceData? {
            val current = readHost(rel)
            if (current?.snapshot() != baseline[rel]) {
                throw SandboxError("workspace_conflict", "A host file changed before writeback.", true)
            }
            return current
        }
        val records = linkedMapOf<String, Undo>()
        if (file == null) {
            for ((rel, after) in changes) {
                records[rel] = Undo(baseline[rel], after?.sha256, after?.executeBits, memory = checked(rel))
            }
            return records
        }
        if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Workspace recovery pending")
        writeWorkspaceRecord(file) { out ->
            out.writeInt(MAGIC)
            out.writeUTF(domain)
            out.writeUTF(generation)
            out.writeInt(changes.size)
            for ((rel, after) in changes) {
                val old = checked(rel)
                val before = baseline[rel]
                out.writeUTF(rel)
                out.writeUTF(after?.sha256.orEmpty())
                out.writeByte(after?.executeBits ?: 0)
                out.writeInt(old?.bytes?.size ?: -1)
                if (before != null) {
                    out.writeUTF(before.sha256)
                    out.writeByte(before.executeBits)
                }
                records[rel] = Undo(before, after?.sha256, after?.executeBits, out.size().toLong())
                if (old != null) out.write(old.bytes)
            }
        }
        return records
    }

    fun original(undo: Undo): WorkspaceData? {
        val expected = undo.before ?: return null
        undo.memory?.let { return it }
        val bytes = ByteArray(expected.size.toInt())
        RandomAccessFile(requireNotNull(file), "r").use {
            it.seek(undo.offset)
            it.readFully(bytes)
        }
        if (WorkspacePaths.sha256(bytes) != expected.sha256) throw IOException("Workspace recovery data changed")
        return WorkspaceData(bytes, expected.executeBits)
    }

    fun clear() {
        file?.let { Files.delete(it.toPath()) }
    }

    fun recover(backend: WorkspaceBackend, restore: (String, Undo) -> Unit) {
        if (file == null || Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) || !backend.writable) {
            throw IOException("Cannot recover workspace journal")
        }
        val changes = RandomAccessFile(file, "r").use { input ->
            val prefix = input.readInt()
            when {
                prefix == MAGIC -> readIndex(input)
                prefix ushr 24 == '{'.code -> readLegacy(file)
                else -> throw IOException("Unknown workspace journal format")
            }
        }
        for ((rel, undo) in changes.entries.reversed()) restore(rel, undo)
        clear()
    }

    private fun readIndex(input: RandomAccessFile): Map<String, Undo> {
        if (input.readUTF() != domain || input.readUTF() != generation) throw IOException("Foreign workspace journal")
        val count = input.readInt()
        if (count <= 0) throw IOException("Invalid workspace journal")
        val changes = linkedMapOf<String, Undo>()
        repeat(count) {
            val rel = WorkspacePaths.normalize(input.readUTF())
            if (rel in changes) throw IOException("Duplicate recovery path")
            val after = input.readUTF().ifEmpty { null }
            if (after != null && !after.matches(HASH)) throw IOException("Invalid writeback state")
            val bits = input.readUnsignedByte()
            val length = input.readInt()
            if (bits and EXECUTE_BITS != bits || length.toLong() !in -1L..LocalWorkspaceBackend.MAX_FILE_BYTES) {
                throw IOException("Invalid workspace journal entry")
            }
            val before = if (length < 0) null else {
                val hash = input.readUTF()
                val mode = input.readUnsignedByte()
                if (!hash.matches(HASH) || mode and EXECUTE_BITS != mode) throw IOException("Invalid recovery data")
                WorkspaceSnapshotFile(length.toLong(), hash, mode)
            }
            val undo = Undo(before, after, bits, input.filePointer)
            if (before != null) {
                if (length > input.length() - input.filePointer) throw IOException("Incomplete recovery data")
                original(undo)
                input.seek(undo.offset + length)
            }
            changes[rel] = undo
        }
        if (input.filePointer != input.length()) throw IOException("Unexpected recovery data")
        return changes
    }

    // An interrupted writeback from an older APK can still own the original JSON file.
    private fun readLegacy(file: File): Map<String, Undo> {
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        if (root["domain"]?.jsonPrimitive?.content != domain) throw IOException("Foreign workspace journal")
        val changes = linkedMapOf<String, Undo>()
        for (element in root.getValue("entries").jsonArray) {
            val row = element.jsonObject
            val rel = WorkspacePaths.normalize(row.getValue("path").jsonPrimitive.content)
            if (rel in changes) throw IOException("Duplicate recovery path")
            val existed = row.getValue("existed").jsonPrimitive.booleanOrNull
                ?: throw IOException("Invalid recovery operation")
            val before = if (existed) WorkspaceData(Base64.getDecoder().decode(
                row.getValue("base64").jsonPrimitive.content,
            )) else null
            val after = row.getValue("after").jsonPrimitive.content
            if (after != "deleted" && !after.matches(HASH)) throw IOException("Invalid writeback state")
            changes[rel] = Undo(before?.snapshot(), after.takeUnless { it == "deleted" }, null, memory = before)
        }
        return changes
    }

    private companion object {
        const val MAGIC = 0x44574A32 // DWJ2
        val HASH = Regex("[0-9a-f]{64}")
    }
}
