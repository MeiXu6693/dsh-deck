package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView

/** The DSH renderer contract shared by local and upstream-hosted pages. */
internal object ShellPage {
    @SuppressLint("SetJavaScriptEnabled")
    fun configure(view: WebView, allowContent: Boolean) {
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

    fun filePicker(params: WebChromeClient.FileChooserParams): Intent {
        val intent = runCatching { params.createIntent() }.getOrNull()
            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        return intent
    }

    fun installer(context: Context): String =
        context.assets.open("webshell/deck-shell.js").bufferedReader().use { it.readText() }

    private val navSwipeJs = """
        (function () {
          try {
            if (!window.DeckShellNav || typeof window.DeckShellNav.swipe !== "function") return "missing";
            return window.DeckShellNav.swipe("%s");
          } catch (error) {
            return "error";
          }
        })()
    """.trimIndent()

    private val navBackJs = """
        (function () {
          try {
            if (!window.DeckShellNav || typeof window.DeckShellNav.back !== "function") return "missing";
            return window.DeckShellNav.back();
          } catch (error) {
            return "error";
          }
        })()
    """.trimIndent()

    fun back(view: WebView, fallback: () -> Unit) {
        view.evaluateJavascript(navBackJs) { result ->
            if (result != "\"handled\"") fallback()
        }
    }

    fun swipe(view: WebView, direction: String, completed: ((Boolean) -> Unit)? = null) {
        require(direction == "left" || direction == "right")
        view.evaluateJavascript(navSwipeJs.format(direction)) { result ->
            completed?.invoke(result == "\"handled\"")
            if (result == "\"error\"") Log.w("DeckShell", "DeckShellNav.swipe failed")
        }
    }
}
