package com.meixu6693.dshdeck.webshell

import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** One main document at a time. A committed WebView can still have an empty DSH root. */
internal class WebViewStartup(private val scope: CoroutineScope, private val entry: WebEntry) {
    private var mount: String? = null
    private var first: WebScriptError? = null
    private var check: Job? = null
    private val current = MutableStateFlow<WebViewProblem?>(null)
    val problem = current.asStateFlow()

    fun reset(cleanMount: String? = null) {
        check?.cancel()
        check = null
        mount = cleanMount
        first = null
        current.value = null
    }

    fun failed(stage: WebViewProblem.Stage): WebViewProblem {
        // Only attribute a script error to a known document. A late commit may still arrive.
        val error = first.takeIf { stage == WebViewProblem.Stage.Controller }
        if (stage != WebViewProblem.Stage.Navigation) reset()
        return WebViewProblem(entry, stage, error).also { current.value = it }
    }

    fun dismiss(issue: WebViewProblem) {
        if (current.value !== issue) return
        if (issue.stage == WebViewProblem.Stage.Navigation) current.value = null else reset()
    }

    fun console(message: ConsoleMessage): Boolean {
        val root = mount ?: return true
        if (first == null && check?.isCompleted != true && message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
            first = WebScriptError.classify(message.message().orEmpty(), message.sourceId().orEmpty(),
                message.lineNumber(), root, entry == WebEntry.Controller)
        }
        return true
    }

    fun chromeClient() = object : PageChrome() {
        override fun onConsoleMessage(consoleMessage: ConsoleMessage) = console(consoleMessage)

        // Keep the no-WebChromeClient dialog policy of the controller and private browser.
        override fun onJsAlert(view: android.webkit.WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm()
            return true
        }

        override fun onJsBeforeUnload(view: android.webkit.WebView, url: String, message: String, result: JsResult) =
            onJsAlert(view, url, message, result)

        override fun onJsConfirm(view: android.webkit.WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsPrompt(view: android.webkit.WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult) =
            onJsConfirm(view, url, message, result)
    }

    fun retryPage(view: DshPage, issue: WebViewProblem) {
        val root = mount ?: return
        if (current.value !== issue || issue.stage != WebViewProblem.Stage.EmptyRoot) return
        reset()
        // Never replay a POST, a login URL or a one-use handoff.
        if (view.url?.substringBefore('#') == root) view.loadUrl(root)
    }

    fun committed(view: DshPage) {
        if (current.value?.stage == WebViewProblem.Stage.Navigation) current.value = null
        val root = mount ?: return
        if (check != null || view.url?.substringBefore('#') != root) return
        check = scope.launch {
            delay(2_500)
            val script = "($EMPTY_ROOT)(${JSONObject.quote(root)})"
            val initial = empty(view, root, script)
            if (initial == false) return@launch
            // Allow slow documents to finish. Only a known parser failure gets an early prompt.
            if (initial != true || first?.parseHint != true) {
                delay(17_500)
                if (empty(view, root, script) != true) return@launch
            }
            current.value = WebViewProblem(entry, WebViewProblem.Stage.EmptyRoot, first)
            // A late successful render dismisses the prompt. Never retry navigation or a handoff.
            for (wait in listOf(2_000L, 5_000L, 10_000L)) {
                delay(wait)
                if (empty(view, root, script) == false) {
                    current.value = null
                    break
                }
            }
        }
    }

    private suspend fun empty(view: DshPage, root: String, script: String): Boolean? {
        if (view.url?.substringBefore('#') != root) return false
        val value = withTimeoutOrNull(2_000) {
            suspendCancellableCoroutine<String?> { result ->
                try {
                    view.evaluateJavascript(script) { result.resume(it) }
                } catch (_: RuntimeException) {
                    // A provider unable to run the probe supplies no evidence of a blank document.
                    result.resume(null)
                }
            }
        }
        if (view.url?.substringBefore('#') != root) return false
        return value?.toBooleanStrictOrNull()
    }

    companion object {
        // ES5 only. No page data crosses into Android, including for a same-URL login.
        // Keep error screens, visible siblings and populated roots entirely under the site's control.
        internal const val EMPTY_ROOT = """
            function (mount) {
                if (window !== window.top || location.href.split('#')[0] !== mount) return false;
                if (document.readyState === 'loading') return null;
                if (!Object.prototype.hasOwnProperty.call(window, '__DSH_BOOT__')) return false;
                var root = document.getElementById('root');
                if (!root || root.parentNode !== document.body || root.hasChildNodes()) return false;
                for (var node = document.body.firstChild; node; node = node.nextSibling) {
                    if (node === root || node.nodeType === 8 || /^(SCRIPT|STYLE|LINK|NOSCRIPT)$/.test(node.nodeName)) continue;
                    if (node.nodeType !== 3) return false;
                    var range = document.createRange();
                    range.selectNodeContents(node);
                    if (range.getBoundingClientRect().width > 0) return false;
                }
                return true;
            }
        """
    }
}
