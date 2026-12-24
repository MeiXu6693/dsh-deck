package com.meixu6693.dshdeck.share

import com.meixu6693.dshdeck.cap.sandbox.Attachments
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Only the first ready batch is visible. Reserve before dispatching I/O to preserve arrival order. */
internal class ShareInbox {
    private val batches = ArrayDeque<Batch>()

    @Synchronized
    fun reserve(root: File): Batch? {
        // Bound both staged data and queued work while the page is unavailable.
        if (batches.size >= 4) return null
        return Batch(root).also(batches::addLast)
    }

    @Synchronized
    fun pending(): Batch? = batches.firstOrNull()?.takeIf { it.manifest != null }

    @Synchronized
    fun review(token: String): Batch? =
        batches.firstOrNull { it.token == token && it.manifest != null && !it.confirmed }

    @Synchronized
    fun discard(batch: Batch) {
        if (!batch.confirmed && batches.remove(batch)) batch.directory.deleteRecursively()
    }

    @Synchronized
    fun finish(token: String): Boolean {
        val batch = pending() ?: return false
        if (batch.token != token) return false
        batches.removeFirst()
        batch.directory.deleteRecursively()
        return true
    }

    class Batch(root: File, private var remaining: Long = Attachments.MAX_BYTES) {
        val token = UUID.randomUUID().toString()
        val directory = File(root, token)
        private val files = mutableListOf<File>()
        data class Attachment(val name: String, val mime: String, val bytes: Long)
        private val entries = mutableListOf<Attachment>()
        val attachments: List<Attachment> get() = entries
        val omitted get() = failures.size
        private val failures = mutableListOf<JsonObject>()

        @Volatile
        var manifest: String? = null
            private set

        @Volatile
        var confirmed = false
            private set

        fun confirm(target: String) {
            check(!confirmed && manifest != null && target.isNotBlank())
            manifest = description(target)
            confirmed = true
        }

        var text = ""
            private set

        fun file(index: Int) = files[index]

        fun reject(name: String, reason: String) {
            failures += buildJsonObject {
                put("name", name)
                put("reason", reason)
            }
        }

        /** One byte budget for the whole WebView transfer. Never use an external name as a path. */
        fun copy(name: String, mime: String?, open: () -> InputStream?) {
            val target = File(directory, files.size.toString())
            var reason = "unreadable"
            try {
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
                (open() ?: throw IOException()).use { source ->
                    target.outputStream().buffered().use { sink ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var size = 0L
                        while (true) {
                            val read = source.read(buffer)
                            if (read < 0) break
                            if (read == 0) throw IOException()
                            size += read
                            if (size > remaining) {
                                reason = "too_large"
                                throw IOException()
                            }
                            sink.write(buffer, 0, read)
                        }
                        if (size == 0L) throw IOException()
                    }
                }
            } catch (_: Exception) {
                target.delete()
                reject(name, reason)
                return
            }
            val length = target.length()
            remaining -= length
            files += target
            entries += Attachment(name, mime.orEmpty(), length)
        }

        fun complete(text: String) {
            this.text = text
            manifest = description(null)
        }

        private fun description(target: String?) = buildJsonObject {
            if (target != null) put("target", target)
            put("token", token)
            put("text", text)
            putJsonArray("files") {
                entries.forEach { file ->
                    add(buildJsonObject {
                        put("name", file.name)
                        put("mime", file.mime)
                        put("bytes", file.bytes)
                    })
                }
            }
            putJsonArray("failures") { failures.forEach { add(it) } }
        }.toString()

        fun read(token: String, index: Int, offset: Long, length: Int): ByteArray? {
            if (token != this.token || offset < 0 || length !in 1..(256 * 1024)) return null
            val file = files.getOrNull(index) ?: return null
            return try {
                RandomAccessFile(file, "r").use { input ->
                    val available = input.length() - offset
                    if (available <= 0) return null
                    input.seek(offset)
                    ByteArray(minOf(length.toLong(), available).toInt()).also(input::readFully)
                }
            } catch (_: IOException) {
                null
            }
        }
    }
}
