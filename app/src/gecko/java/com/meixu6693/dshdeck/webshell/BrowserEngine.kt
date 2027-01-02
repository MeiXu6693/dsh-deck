package com.meixu6693.dshdeck.webshell

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.settings.WebProxy
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

/** Only the gecko source set owns Mozilla types. The app and content processes share no host. */
internal object BrowserEngine {
    const val interceptsRequests = false
    private lateinit var application: Application
    fun initialize(app: Application) { application = app }

    // Gecko permits one runtime per app process. Settings and services don't need to start it.
    val runtime: GeckoRuntime by lazy {
        GeckoRuntime.create(application, GeckoRuntimeSettings.Builder()
            .remoteDebuggingEnabled(false).aboutConfigEnabled(false).consoleOutput(false)
            .loginAutofillEnabled(false).extensionsWebAPIEnabled(false).build())
    }
    private val proxy = object : WebExtension.MessageDelegate {
        override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
            if (sender.session != null || sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION ||
                !sender.webExtension.isBuiltIn || sender.webExtension.id != "deck@dshdeck.local") return null
            val host = (message as? JSONObject)?.optString("host")?.takeIf { it.length in 1..255 } ?: return null
            val address = NetProxy.shared.proxyFor(host)
            // Match WebProxy. Credentials never enter a browser script.
            val config = JSONObject()
            if (address != null && WebProxy.mode(address, true) == WebProxy.Mode.Applied) {
                config.put("type", if (address.socks) "socks" else "http")
                    .put("host", address.host).put("port", address.port)
            }
            return GeckoResult.fromValue(config)
        }
    }

    val extension by lazy {
        runtime.webExtensionController.ensureBuiltIn("resource://android/assets/", "deck@dshdeck.local")
            .apply { accept({ it?.setMessageDelegate(proxy, "deckProxy") }, {}) }
    }

    fun supports(feature: String) = feature == WebViewFeature.MULTI_PROFILE ||
        feature == WebViewFeature.DOCUMENT_START_SCRIPT || feature == WebViewFeature.WEB_MESSAGE_LISTENER

    // The old-provider private process and its WebMessagePort fallback are unreachable here.
    fun directory(suffix: String): Unit = error("Gecko uses session contexts")
    fun framework(view: DshPage): android.webkit.WebView? = null
    fun cookie(url: String): String? = null
    fun cookieFlush(view: DshPage, browserOnly: Boolean): (() -> Unit)? = null
    fun clearProfile(name: String) = CompletableDeferred(Unit).also {
        runtime.storageController.clearDataForSessionContext(name)
    }

    fun bridge(view: DshPage, origin: String, bridge: DeckShellBridge, name: String) {
        view.messages.bridge = GeckoBridge(origin, name, bridge)
    }
    fun configure(view: DshPage, allowContent: Boolean) { view.local = allowContent }
    fun restrictRemote(view: DshPage) { view.local = false }
    fun openRemote(view: DshPage, root: String, target: String, grant: (() -> String?)?) {
        view.route = GeckoNavigation(root, target, grant)
        view.loadUrl(target)
    }
    fun signedIn(view: DshPage) = view.messages.signedIn()
    fun login(view: DshPage) { view.login = true }
    fun imageUrl(view: DshPage) = view.image
    fun controller(view: DshPage) { view.controller = true }
    fun controllerAction(view: DshPage, data: JSONObject) = view.messages.action(data)
}

internal class PageError(val errorCode: Int, val description: String? = null)

internal open class PageClient {
    open fun shouldOverrideUrlLoading(view: DshPage, request: WebResourceRequest) = false
    open fun shouldInterceptRequest(view: DshPage, request: WebResourceRequest): WebResourceResponse? = null
    open fun onPageStarted(view: DshPage, url: String, favicon: Bitmap?) {}
    open fun onPageCommitVisible(view: DshPage, url: String) {}
    open fun onPageFinished(view: DshPage, url: String) {}
    open fun onLoadResource(view: DshPage, url: String) {}
    open fun onReceivedError(view: DshPage, request: WebResourceRequest, error: PageError) {}
    open fun onReceivedHttpError(view: DshPage, request: WebResourceRequest, response: WebResourceResponse) {}
    open fun onReceivedSslError(view: DshPage, handler: SslErrorHandler, error: SslError) = handler.cancel()
    open fun onRenderProcessGone(view: DshPage, detail: RenderProcessGoneDetail) = false
}

internal open class PageChrome : WebChromeClient() {
    open fun onShowFileChooser(
        webView: DshPage, callback: ValueCallback<Array<Uri>>, params: FileChooserParams,
    ) = false
    open fun onProgressChanged(view: DshPage, newProgress: Int) {}
}
