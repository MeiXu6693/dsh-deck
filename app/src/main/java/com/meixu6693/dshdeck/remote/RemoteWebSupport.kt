package com.meixu6693.dshdeck.remote

import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import androidx.webkit.WebViewFeature
import java.io.Closeable
import com.meixu6693.dshdeck.webshell.BrowserEngine
import com.meixu6693.dshdeck.webshell.DshPage

/** Provider extensions are independent of the Android version and can be unavailable on a current build. */
internal object RemoteWebSupport {
    fun has(feature: String) = runCatching { BrowserEngine.supports(feature) }.getOrDefault(false)

    fun integrated(supports: (String) -> Boolean = ::has) =
        supports(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            supports(WebViewFeature.MULTI_PROFILE) &&
            supports(WebViewFeature.DOCUMENT_START_SCRIPT)
}

/** A framework port belongs to one main document. Never deliver to a wildcard origin.
 * The caller closes it on navigation, renderer loss and teardown. */
internal class RemotePort(
    private val view: DshPage,
    private val page: String,
    private val limit: Int,
    private val receive: (String) -> Unit,
) : Closeable {
    private var local: WebMessagePort? = null

    fun connect(origin: String, name: String) {
        check(local == null && view.url?.substringBefore('#') == page)
        val target = Uri.parse(origin)
        require(target.scheme == "https" && target.host != null && page.startsWith("$origin/"))
        val framework = requireNotNull(BrowserEngine.framework(view))
        val ports = framework.createWebMessageChannel()
        val endpoint = ports[0]
        local = endpoint
        try {
            endpoint.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                override fun onMessage(port: WebMessagePort, message: WebMessage) {
                    if (local !== endpoint || view.url?.substringBefore('#') != page) return
                    val data = runCatching { message.data }.getOrNull() ?: return
                    if (data.length <= limit) receive(data)
                }
            })
            framework.postWebMessage(WebMessage(name, arrayOf(ports[1])), target)
        } catch (e: Exception) {
            close()
            runCatching { ports[1].close() }
            throw e
        }
    }

    fun send(value: String) {
        val port = local ?: return
        if (view.url?.substringBefore('#') == page) port.postMessage(WebMessage(value))
    }

    override fun close() {
        val old = local
        local = null
        runCatching { old?.close() }
    }
}
