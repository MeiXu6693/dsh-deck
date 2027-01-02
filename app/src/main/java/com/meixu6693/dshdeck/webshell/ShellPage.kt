package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import android.webkit.WebChromeClient
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** The DSH renderer contract shared by local and upstream-hosted pages. */
internal object ShellPage {
    @SuppressLint("SetJavaScriptEnabled")
    fun configure(view: DshPage, allowContent: Boolean) {
        BrowserEngine.configure(view, allowContent)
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

    /** Only the clean mount is part of the script, never a login URL or bridge credential. */
    fun compatibility(context: Context, mount: String): String {
        val source = context.assets.open("webshell/dsh-compat.js").bufferedReader().use { it.readText() }
        return "$source(${JSONObject.quote(mount)});\n"
    }

    /** Document-start support is independent of named profiles and message listeners. */
    fun atDocumentStart(view: DshPage, origin: String, script: String): ScriptHandler? = runCatching {
        if (BrowserEngine.supports(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            PageApi.addDocumentStartJavaScript(view, script, setOf(origin))
        } else null
    }.getOrNull()

    /** Keep the web API fallback separate from any native bridge scripts. */
    class Compatibility(view: DshPage, origin: String, private val mount: String) {
        private val script = compatibility(view.context, mount)
        private val start = atDocumentStart(view, origin, script)
        private var waitingForBundle = false

        fun remove() = start?.remove()

        fun started(view: DshPage, url: String) {
            waitingForBundle = start == null
            applyFallback(view, url)
        }

        // A redirect may skip onPageStarted for the clean URL. The first DSH
        // bundle request gives older providers another chance before boot.
        fun loading(view: DshPage, resource: String) {
            if (!waitingForBundle || !resource.startsWith("${mount}plugins/??")) return
            waitingForBundle = false
            applyFallback(view, view.url)
        }

        fun applyFallback(view: DshPage, url: String?) {
            if (start == null && url?.substringBefore('#') == mount) view.evaluateJavascript(script, null)
        }
    }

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

    fun back(view: DshPage, fallback: () -> Unit) {
        view.evaluateJavascript(navBackJs) { result ->
            if (result != "\"handled\"") fallback()
        }
    }

    fun swipe(view: DshPage, direction: String, completed: ((Boolean) -> Unit)? = null) {
        require(direction == "left" || direction == "right")
        view.evaluateJavascript(navSwipeJs.format(direction)) { result ->
            completed?.invoke(result == "\"handled\"")
            if (result == "\"error\"") Log.w("DeckShell", "DeckShellNav.swipe failed")
        }
    }
}
