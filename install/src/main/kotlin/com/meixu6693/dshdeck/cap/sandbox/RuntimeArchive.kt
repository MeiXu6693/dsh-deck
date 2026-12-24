package com.meixu6693.dshdeck.cap.sandbox

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** A truncated response is resumable. Invalid complete files are never imported. */
class RuntimeArchive(private val part: File, private val size: Long, private val sha: String) {
    fun verified(): Boolean {
        if (part.length() < size) return false
        if (part.length() == size) {
            val digest = MessageDigest.getInstance("SHA-256")
            part.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } == sha) return true
        }
        part.delete()
        return false
    }

    fun receive(code: Int, range: String?, input: InputStream, onProgress: (Long) -> Unit = {}) {
        receiveBytes(part, size, code, range, input, onProgress)
        if (!verified()) throw IOException("Runtime download incomplete or SHA-256 mismatch")
    }
}

/** Only append when the server confirms the entire remaining range of the pinned file. */
inline fun receiveBytes(
    part: File, size: Long?, code: Int, range: String?, input: InputStream, onProgress: (Long) -> Unit,
) {
    val offset = if (code == 206) part.length() else 0L
    if (code != 200 && (code != 206 || size == null || range != "bytes $offset-${size - 1}/$size")) {
        throw IOException("Download failed (HTTP $code)")
    }
    java.io.FileOutputStream(part, offset > 0).use { output ->
        var count = offset
        val buf = ByteArray(65536)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            count += n
            if (size != null && count > size) {
                part.delete()
                throw IOException("Download exceeded size limit")
            }
            output.write(buf, 0, n)
            onProgress(count)
        }
    }
    if (size != null && part.length() != size) throw IOException("Incomplete download")
}
