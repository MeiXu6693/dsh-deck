package com.meixu6693.dshdeck.webshell

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/** One picked file: display name plus a stream opener resolved by the caller. */
internal data class UploadEntry(val name: String, val open: () -> InputStream?)

/**
 * Copy picked files into the app's own cache/webupload tree before handing them
 * to the WebView. The page then receives a read-only WebFilesProvider URI that
 * the renderer can always read, instead of another app's content:// grant.
 */
internal class WebUploadStaging(
    private val root: File,
    private val maxFileBytes: Long = MAX_FILE_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
) {
    sealed interface Result {
        data class Ok(val files: List<File>) : Result
        data class Failed(val reason: String) : Result
    }

    fun stage(entries: List<UploadEntry>, now: Long = System.currentTimeMillis()): Result {
        cleanup(now)
        if (entries.isEmpty()) return Result.Failed("empty")
        val dir = File(root, UUID.randomUUID().toString())
        if (!dir.mkdirs()) return Result.Failed("no_storage")
        val files = mutableListOf<File>()
        var total = 0L
        for (entry in entries) {
            val file = uniqueFile(dir, safeName(entry.name))
            val input = try {
                entry.open()
            } catch (failure: Exception) {
                null
            }
            if (input == null) {
                dir.deleteRecursively()
                return Result.Failed("unreadable")
            }
            try {
                input.use { source ->
                    FileOutputStream(file).use { sink ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var size = 0L
                        while (true) {
                            val read = source.read(buffer)
                            if (read < 0) break
                            size += read
                            if (size > maxFileBytes) {
                                dir.deleteRecursively()
                                return Result.Failed("file_too_large")
                            }
                            total += read
                            if (total > maxTotalBytes) {
                                dir.deleteRecursively()
                                return Result.Failed("total_too_large")
                            }
                            sink.write(buffer, 0, read)
                        }
                    }
                }
            } catch (failure: Exception) {
                dir.deleteRecursively()
                return Result.Failed("copy_failed")
            }
            files += file
        }
        return Result.Ok(files)
    }

    /** Drop copies the page can no longer be reading. */
    fun cleanup(now: Long = System.currentTimeMillis(), maxAgeMs: Long = RETAIN_MS) {
        val children = root.listFiles() ?: return
        for (child in children) {
            if (now - child.lastModified() > maxAgeMs) child.deleteRecursively()
        }
    }

    fun safeName(raw: String): String {
        // 只把 / 当路径分隔符：反斜杠在显示名里是非法字符，替换成下划线而不是截断
        val base = raw.substringAfterLast('/').trim()
        val cleaned = buildString {
            for (ch in base) {
                append(if (ch.code < 0x20 || ch in ILLEGAL_NAME_CHARS) '_' else ch)
            }
        }.trim().trim('.').ifEmpty { DEFAULT_NAME }
        val limited = if (cleaned.length > MAX_NAME) cleaned.substring(0, MAX_NAME) else cleaned
        return limited.ifEmpty { DEFAULT_NAME }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 2
        while (true) {
            candidate = File(dir, stem + "-" + index + extension)
            if (!candidate.exists()) return candidate
            index += 1
        }
    }

    companion object {
        const val RETAIN_MS = 10 * 60 * 1000L
        const val MAX_FILE_BYTES = 100L shl 20
        const val MAX_TOTAL_BYTES = 200L shl 20
        private const val MAX_NAME = 120
        private const val DEFAULT_NAME = "upload.bin"
        private val ILLEGAL_NAME_CHARS = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
    }
}
