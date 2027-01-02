package com.meixu6693.dshdeck.webshell

import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Exercise the WebView's real download callback, including revocation after the click. */
class WebBlobDeviceTest {
    @Test fun downloadsRevokedBlobInChunks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".dev"))
        val name = "deck-${UUID.randomUUID()}.bin"
        val origin = "https://deck.invalid"
        val request = CompletableDeferred<String>()
        val view = withContext(Dispatchers.Main) { WebView(context) }
        try {
            val size = 2 * 192 * 1024 + 37
            val reader = withContext(Dispatchers.Main) {
                val reader = WebBlob(view, setOf(origin))
                view.settings.javaScriptEnabled = true
                view.setDownloadListener { url, _, _, _, _ -> request.complete(url) }
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (!url.startsWith(origin)) return
                        view.evaluateJavascript("""
                            (() => {
                              const data = Uint8Array.from({length: $size}, (_, i) => i % 251)
                              const a = document.createElement('a')
                              a.href = URL.createObjectURL(new Blob([data]))
                              a.download = '$name'
                              document.body.append(a)
                              a.click()
                              a.remove()
                              URL.revokeObjectURL(a.href)
                            })()
                        """.trimIndent(), null)
                    }
                }
                view.loadDataWithBaseURL("$origin/", "<html><body></body></html>", "text/html", "UTF-8", null)
                reader
            }
            val url = withTimeout(10_000) { request.await() }
            val saved = withContext(Dispatchers.Main) { reader.save(url, null, null) }
            val uri = Uri.parse(saved.uri)
            try {
                assertEquals(name, saved.name)
                assertEquals(size.toLong(), saved.size)
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                assertArrayEquals(ByteArray(size) { (it % 251).toByte() }, bytes)
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
            Unit
        } finally {
            withContext(Dispatchers.Main) { view.destroy() }
        }
    }
}
