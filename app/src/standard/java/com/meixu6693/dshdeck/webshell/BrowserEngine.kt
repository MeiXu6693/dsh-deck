package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred

// The standard variant is the framework view itself. It needs no wrapper or dispatch at runtime.
internal typealias DshPage = WebView
internal typealias PageClient = android.webkit.WebViewClient
internal typealias PageChrome = android.webkit.WebChromeClient
internal typealias PageError = android.webkit.WebResourceError
internal typealias PageReply = androidx.webkit.JavaScriptReplyProxy
internal typealias PageApi = WebViewCompat

@SuppressLint("SetJavaScriptEnabled")
internal object BrowserEngine {
    const val interceptsRequests = true
    fun initialize(app: android.app.Application) = directory("janux")
    fun controllerAction(view: DshPage, data: org.json.JSONObject) =
        view.evaluateJavascript("window.dispatchEvent(new CustomEvent('deck-action',{detail:$data}))", null)
    fun supports(feature: String) = WebViewFeature.isFeatureSupported(feature)
    fun directory(suffix: String) = WebView.setDataDirectorySuffix(suffix)
    fun framework(view: DshPage): WebView? = view
    fun openRemote(view: DshPage, root: String, target: String, grant: (() -> String?)?) = view.loadUrl(target)
    fun signedIn(view: DshPage) = Unit
    fun bridge(view: DshPage, origin: String, bridge: DeckShellBridge, name: String) =
        view.addJavascriptInterface(bridge, name)

    fun configure(view: DshPage, allowContent: Boolean) {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = allowContent
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }
    }

    fun restrictRemote(view: DshPage) {
        view.settings.apply {
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
    }

    fun login(view: DshPage) {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
    }

    fun controller(view: DshPage) {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false
        }
    }

    fun imageUrl(view: DshPage) = view.hitTestResult.let {
        if (it.type == WebView.HitTestResult.IMAGE_TYPE || it.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)
            it.extra else null
    }

    fun cookie(url: String): String? = CookieManager.getInstance().getCookie(url)
    fun cookieFlush(view: DshPage, browserOnly: Boolean): () -> Unit =
        (if (browserOnly) CookieManager.getInstance() else WebViewCompat.getProfile(view).cookieManager)::flush

    // Some WebView versions keep a Profile loaded for the lifetime
    // of the app. Clear its Web data explicitly if deletion is refused.
    fun clearProfile(name: String): CompletableDeferred<Unit> {
        val profiles = ProfileStore.getInstance()
        val done = CompletableDeferred<Unit>()
        try {
            profiles.deleteProfile(name)
            done.complete(Unit)
        } catch (_: IllegalStateException) {
            val profile = profiles.getProfile(name) ?: return done.apply { complete(Unit) }
            profile.webStorage.deleteAllData()
            profile.cookieManager.removeAllCookies { done.complete(Unit) }
        }
        return done
    }
}
