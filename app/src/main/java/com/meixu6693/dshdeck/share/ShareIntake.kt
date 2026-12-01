package com.meixu6693.dshdeck.share

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import com.meixu6693.dshdeck.cap.sandbox.Attachments
import com.meixu6693.dshdeck.chat.ui.ShareContent
import com.meixu6693.dshdeck.chat.ui.isShareIntent
import com.meixu6693.dshdeck.chat.ui.readShare
import com.meixu6693.dshdeck.chat.ui.shareCanRead
import com.meixu6693.dshdeck.settings.FeatureFlags
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Stages content shared into Deck so the DSH page can import it after the
 * source app's read grant ends.
 *
 * Nothing is rendered natively: the page asks the bridge for the batch, uploads
 * the bytes through DSH's file-upload service and reports back when it is done.
 */
internal object ShareIntake {
    private const val TAG = "ShareIntake"
    private const val ROOT = "share-inbox"
    private const val MAX_CHUNK = 256 * 1024
    private const val EXPIRE_MS = 60L * 60L * 1000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var pending: Batch? = null

    private class StagedFile(val name: String, val mime: String?, val bytes: Long, val file: File)

    private class Batch(
        val token: String,
        val text: String,
        val files: List<StagedFile>,
        val failures: List<Pair<String, String>>,
        val manifest: String,
    )

    fun addListener(listener: () -> Unit) {
        listeners += listener
        if (pending != null) listener()
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun hasPending(): Boolean = pending != null

    fun pendingJson(): String? = pending?.manifest

    /**
     * True when [intent] carries shared content. Files are copied on a worker
     * thread; [onReady] runs on the main thread once the batch is available.
     */
    fun consume(activity: Activity, intent: Intent?, onReady: () -> Unit): Boolean {
        if (intent == null || !isShareIntent(intent)) return false
        val content = runCatching { readShare(intent) }.getOrNull() ?: return false
        return when (content) {
            ShareContent.Rejected -> {
                Log.w(TAG, "share rejected")
                false
            }
            is ShareContent.Text -> {
                if (content.text.isBlank()) {
                    false
                } else {
                    publish(batch(UUID.randomUUID().toString(), content.text, emptyList(), emptyList()))
                    onReady()
                    true
                }
            }
            is ShareContent.Files -> {
                val view = intent.action == Intent.ACTION_VIEW
                val readable = if (view) {
                    content.uris
                } else {
                    content.uris.filter { activity.shareCanRead(intent, it, content.clipUris) }
                }
                val blocked = content.uris.filterNot { it in readable }
                    .map { label(it) to "no_permission" }
                Thread {
                    val staged = stage(activity.applicationContext, content.text, readable, content.type, blocked)
                    if (staged != null) publish(staged)
                    main.post(onReady)
                }.apply {
                    name = "deck-share-intake"
                    start()
                }
                true
            }
        }
    }

    /** Reads one base64 chunk of a staged file; the page uploads it as-is. */
    fun readChunk(token: String, index: Int, offset: Long, length: Int): String? {
        val batch = pending ?: return null
        if (batch.token != token) return null
        if (index < 0 || index >= batch.files.size) return null
        if (offset < 0L || length <= 0 || length > MAX_CHUNK) return null
        val staged = batch.files[index]
        if (offset >= staged.bytes) return null
        return runCatching {
            RandomAccessFile(staged.file, "r").use { file ->
                file.seek(offset)
                val want = minOf(length.toLong(), staged.bytes - offset).toInt()
                val buffer = ByteArray(want)
                var read = 0
                while (read < want) {
                    val count = file.read(buffer, read, want - read)
                    if (count <= 0) break
                    read += count
                }
                if (read == 0) null else Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
            }
        }.getOrNull()
    }

    /** The page finished (or discarded) the batch; [done] deletes the staged copies. */
    fun finish(token: String, done: Boolean) {
        val batch = pending ?: return
        if (batch.token != token) return
        pending = null
        if (!done) return
        batch.files.mapNotNull { it.file.parentFile }.distinct().forEach { it.deleteRecursively() }
    }

    private fun publish(batch: Batch) {
        pending = batch
        main.post {
            for (listener in listeners) {
                runCatching { listener() }
            }
        }
    }

    private fun stage(
        context: Context,
        text: String,
        uris: List<Uri>,
        declaredType: String?,
        blocked: List<Pair<String, String>>,
    ): Batch? {
        val root = File(context.filesDir, ROOT)
        prune(root)
        val token = UUID.randomUUID().toString()
        val dir = File(root, token)
        if (!dir.mkdirs()) return null
        val maxBytes = FeatureFlags.get(context).attachmentMaxBytes()
        val files = mutableListOf<StagedFile>()
        val failures = blocked.toMutableList()
        uris.forEachIndexed { index, uri ->
            val name = Attachments.safeName(displayName(context, uri) ?: "file-" + (index + 1))
            try {
                val target = File(dir, (index + 1).toString() + "-" + name)
                val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    ?.substringBefore(";")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: declaredType
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("unreadable")
                input.use { source ->
                    target.outputStream().use { sink ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val read = source.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > maxBytes) throw IOException("too_large")
                            sink.write(buffer, 0, read)
                        }
                    }
                }
                if (target.length() <= 0L) throw IOException("empty")
                files += StagedFile(name, mime, target.length(), target)
            } catch (failure: Throwable) {
                Log.w(TAG, "share file " + name + " failed", failure)
                failures += name to (if (failure.message == "too_large") "too_large" else "unreadable")
            }
        }
        if (files.isEmpty()) {
            dir.deleteRecursively()
            return null
        }
        return batch(token, text, files, failures)
    }

    private fun batch(
        token: String,
        text: String,
        files: List<StagedFile>,
        failures: List<Pair<String, String>>,
    ): Batch {
        val manifest = buildJsonObject {
            put("token", token)
            put("text", text)
            put("files", JsonArray(files.map { staged ->
                buildJsonObject {
                    put("name", staged.name)
                    put("mime", staged.mime ?: "")
                    put("bytes", staged.bytes)
                }
            }))
            put("failures", JsonArray(failures.map { failure ->
                buildJsonObject {
                    put("name", failure.first)
                    put("reason", failure.second)
                }
            }))
        }.toString()
        return Batch(token, text, files, failures, manifest)
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast("/")

    private fun label(uri: Uri): String = uri.lastPathSegment?.substringAfterLast("/") ?: "file"

    private fun prune(root: File) {
        val cutoff = System.currentTimeMillis() - EXPIRE_MS
        root.listFiles()?.forEach { if (it.lastModified() < cutoff) it.deleteRecursively() }
    }
}
