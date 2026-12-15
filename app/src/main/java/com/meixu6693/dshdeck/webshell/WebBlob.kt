package com.meixu6693.dshdeck.webshell

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.cap.sandbox.FileTooLarge
import com.meixu6693.dshdeck.cap.sandbox.ShareExporter
import com.meixu6693.dshdeck.cap.web.WebDownloads as DownloadNames
import com.meixu6693.dshdeck.chat.SharedFile
import com.meixu6693.dshdeck.core.cap.sandbox.ShareRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.resume

/** Pull fixed-size chunks from the initiating document. The page has no native file handle. */
internal class WebBlob(private val view: WebView, origins: Set<String>) {
    private val script = view.context.assets.open("web/download.js").bufferedReader().use { it.readText() }

    init {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, script, origins)
        }
    }

    private suspend fun evaluate(expression: String): String = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { result ->
            view.evaluateJavascript(expression) { result.resume(it ?: "false") }
        }
    }

    private suspend fun poll(method: String): String {
        while (true) {
            val result = evaluate("window.__deckBlobReader ? window.__deckBlobReader.$method : false")
            check(result != "false") { "The document no longer has this download" }
            if (result != "null") return result
            delay(10)
        }
    }

    suspend fun save(url: String, disposition: String?, mime: String?): SharedFile {
        require(url.startsWith("blob:") && url.length <= 4096)
        val id = JSONObject.quote(UUID.randomUUID().toString())
        try {
            return withTimeout(110_000) {
                // Older WebViews may not support document-start injection.
                check(evaluate("$script\n;window.__deckBlobReader?.start($id,${JSONObject.quote(url)})") == "true")
                val info = JSONObject(poll("meta($id)"))
                val size = info.getLong("size")
                if (size !in 0..ShareRules.MAX_BYTES) throw FileTooLarge(size)
                val suggested = info.optString("name").take(512)
                val type = info.optString("mime").ifBlank { mime.orEmpty() }
                val name = ShareRules.fitName(DownloadNames.fileName(disposition, "", type, suggested))
                var offset = 0L
                ShareExporter(view.context.applicationContext).download(name) { buffer ->
                    if (offset == size) return@download -1
                    val count = minOf(buffer.size.toLong(), size - offset).toInt()
                    val part = poll("take($id,$offset,$count)")
                    // A page can replace the JS helper. Verify both lengths before writing.
                    check(part.length == 2 + (count + 2) / 3 * 4 && part.first() == '"' && part.last() == '"')
                    val bytes = Base64.getDecoder().decode(part.substring(1, part.length - 1))
                    check(bytes.size == count)
                    bytes.copyInto(buffer)
                    offset += count
                    count
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { view.evaluateJavascript("window.__deckBlobReader?.close($id)", null) }
            }
        }
    }
}
