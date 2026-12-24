package com.meixu6693.dshdeck.share

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Base64
import com.meixu6693.dshdeck.cap.sandbox.Attachments
import com.meixu6693.dshdeck.chat.ui.ParsedShare
import com.meixu6693.dshdeck.chat.ui.readShare
import com.meixu6693.dshdeck.chat.ui.shareCanRead
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Copy incoming grants before the launching Activity finishes. Only DSH edits the draft. */
internal object ShareIntake {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "deck-share-intake") }
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val inbox = ShareInbox()
    private var pruned = false

    fun addListener(listener: () -> Unit) {
        listeners += listener
        if (hasPending()) listener()
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun ready() = inbox.pending()?.takeIf { it.confirmed }

    fun hasPending(): Boolean = ready() != null

    fun review(token: String) = inbox.review(token)

    fun discard(batch: ShareInbox.Batch) {
        inbox.discard(batch)
        if (hasPending()) notifyPage()
    }

    fun confirm(batch: ShareInbox.Batch, target: String) {
        check(review(batch.token) === batch)
        batch.confirm(target)
        notifyPage()
    }

    fun pendingJson(): String? = ready()?.manifest

    fun consume(activity: Activity, intent: Intent?, onReady: (ShareInbox.Batch) -> Unit): Boolean {
        if (intent == null) return false
        val content = runCatching { readShare(intent) }.getOrNull() ?: return false
        val text = when (content) {
            is ParsedShare.Text -> content.text
            is ParsedShare.Files -> content.text
            ParsedShare.Rejected -> return false
        }
        val source = content as? ParsedShare.Files<Uri>
        val allowed = source?.let { files ->
            files.uris.filter { activity.shareCanRead(intent, it, files.clipUris) }
        }.orEmpty()
        val context = activity.applicationContext
        return enqueue(context, text, onReady) { batch ->
            if (source != null) {
                for ((index, uri) in source.uris.withIndex()) {
                    val fallback = "file-" + (index + 1)
                    if (uri !in allowed) {
                        batch.reject(fallback, "no_permission")
                        continue
                    }
                    val resolver = context.contentResolver
                    val name = Attachments.safeName(displayName(context, uri) ?: fallback)
                    val mime = runCatching { resolver.getType(uri) }.getOrNull()
                        ?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: source.type
                    batch.copy(name, mime) { resolver.openInputStream(uri) }
                }
                if (source.overLimit > 0) batch.reject("+" + source.overLimit, "over_limit")
            }
        }
    }

    fun screenshot(context: Context, jpeg: ByteArray, onReady: (ShareInbox.Batch) -> Unit): Boolean =
        enqueue(context, "", onReady) { batch ->
            batch.copy("screenshot.jpg", "image/jpeg") { jpeg.inputStream() }
        }

    private fun enqueue(
        context: Context, text: String, onReady: (ShareInbox.Batch) -> Unit, fill: (ShareInbox.Batch) -> Unit,
    ): Boolean {
        val root = File(context.noBackupFilesDir, "share-inbox")
        val batch = inbox.reserve(root) ?: return false
        io.execute {
            try {
                // Before the first write, only a previous process can own files in this directory.
                if (!pruned) {
                    pruned = true
                    root.listFiles()?.forEach { it.deleteRecursively() }
                }
                fill(batch)
            } catch (_: Exception) {
                batch.reject("file", "unreadable")
            } finally {
                batch.complete(text)
                main.post { onReady(batch) }
            }
        }
        return true
    }

    fun readChunk(token: String, index: Int, offset: Long, length: Int): String? {
        val batch = ready() ?: return null
        val bytes = batch.read(token, index, offset, length) ?: return null
        return if (inbox.pending() === batch) Base64.encodeToString(bytes, Base64.NO_WRAP) else null
    }

    fun finish(token: String, done: Boolean) {
        if (done && ready()?.token == token && inbox.finish(token) && hasPending()) main.post { notifyPage() }
    }

    private fun notifyPage() {
        listeners.forEach { runCatching { it() } }
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
