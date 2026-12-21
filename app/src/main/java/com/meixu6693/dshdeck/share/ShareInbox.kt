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
        private val entries = mutableListOf<JsonObject>()
        private val failures = mutableListOf<JsonObject>()

        @Volatile
        var manifest: String? = null
            private set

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
            entries += buildJsonObject {
                put("name", name)
                put("mime", mime.orEmpty())
                put("bytes", length)
            }
        }

        fun complete(text: String) {
            manifest = buildJsonObject {
                put("token", token)
                put("text", text)
                putJsonArray("files") { entries.forEach { add(it) } }
                putJsonArray("failures") { failures.forEach { add(it) } }
            }.toString()
        }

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
