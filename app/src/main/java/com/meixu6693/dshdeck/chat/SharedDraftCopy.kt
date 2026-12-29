package com.meixu6693.dshdeck.chat

import com.meixu6693.dshdeck.cap.sandbox.AttachmentFailureReason
import com.meixu6693.dshdeck.cap.sandbox.Attachments
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream

internal class SharedDraftCopyException(val reason: AttachmentFailureReason, message: String) : IllegalStateException(message)

/** 有界复制:每个块都检查取消和空间;失败或取消时不留下半份临时文件。 */
internal object SharedDraftCopy {
    suspend fun copy(
        input: InputStream,
        tmp: File,
        final: File,
        maxBytes: Long = Attachments.MAX_BYTES,
        minFree: Long = Attachments.MIN_FREE,
        freeBytes: () -> Long,
    ): Long {
        try {
            tmp.parentFile?.mkdirs()
            var size = 0L
            tmp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (freeBytes() < minFree) throw SharedDraftCopyException(AttachmentFailureReason.LOW_DEVICE_SPACE, "storage low")
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > maxBytes) throw SharedDraftCopyException(AttachmentFailureReason.TOO_LARGE, "too large")
                    output.write(buffer, 0, n)
                }
            }
            if (!tmp.renameTo(final)) throw SharedDraftCopyException(AttachmentFailureReason.IO_ERROR, "cannot finish")
            return size
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }
}
