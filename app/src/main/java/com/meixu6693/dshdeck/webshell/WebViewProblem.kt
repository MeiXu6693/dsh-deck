package com.meixu6693.dshdeck.webshell

import android.os.Build
import android.webkit.WebView
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.about.ApkVariant
import com.meixu6693.dshdeck.harness.DeckLog

/** Package chosen by Android in this process. Never infer it from a browser or user agent. */
internal class WebViewInfo(packageName: String?, versionName: String?) {
    val provider = packageName?.takeIf { it.length <= 160 && PACKAGE.matches(it) } ?: "unknown"
    val version = versionName?.takeIf { VERSION.matches(it) } ?: "unknown"
    val summary get() = "WebView=$version provider=$provider"
    val diagnostics get() = "engine=${BuildConfig.BROWSER_ENGINE} $summary"
    val legacy: Boolean get() = provider in chromiumProviders && CHROMIUM.matches(version) &&
        version.substringBefore('.').toInt() in 1..93

    fun offerCompatibility(stage: WebViewProblem.Stage, error: WebScriptError?) =
        stage == WebViewProblem.Stage.Initialization ||
            stage == WebViewProblem.Stage.EmptyRoot && (legacy || error?.parseHint == true) ||
            stage == WebViewProblem.Stage.Controller && legacy

    companion object {
        private val PACKAGE = Regex("""[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+""")
        private val VERSION = Regex("""[0-9][a-zA-Z0-9._+-]{0,79}""")
        private val CHROMIUM = Regex("""[1-9][0-9]{0,2}(\.[0-9]+){3}""")
        private val chromiumProviders = setOf("com.android.webview", "com.google.android.webview",
            "com.google.android.webview.beta", "com.google.android.webview.dev", "com.google.android.webview.canary",
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev")

        fun current(): WebViewInfo {
            val info = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull()
            return WebViewInfo(info?.packageName, info?.versionName)
        }
    }
}

internal enum class WebEntry { Local, Direct, Remote, DirectWindow, RemoteWindow, Controller }

/** No free-form message, script name, URL or stack is retained, even temporarily in the event queue. */
internal class WebScriptError private constructor(val summary: String, val parseHint: Boolean) {
    companion object {
        private val uncaught = Regex(
            """^(?:Uncaught (?:\(in promise\) )?)?(SyntaxError|TypeError|ReferenceError|RangeError|URIError|EvalError|Error)(?::|$)"""
        )

        fun classify(message: String, source: String, line: Int, mount: String, controller: Boolean): WebScriptError? {
            val file = when {
                controller -> when (source) {
                    mount + "app.js" -> "client"
                    mount + "controller.js" -> "controller"
                    else -> return null
                }
                source == mount || source.startsWith("$mount#") -> "document"
                source.startsWith(mount + "assets/") -> "asset"
                source.startsWith(mount + "plugins/") -> "bundle"
                else -> return null
            }
            val sample = message.take(160)
            val match = uncaught.find(sample) ?: return null
            val kind = match.groupValues[1]
            // Only known punctuation is safe. SyntaxError can also be thrown by JSON.parse.
            val token = if (kind == "SyntaxError" && !sample.startsWith("Uncaught (in promise)")) when (sample.substring(match.value.length).trim()) {
                "Unexpected token '='", "Unexpected token =" -> " unexpected ="
                "Unexpected token '{'", "Unexpected token {" -> " unexpected {"
                "Unexpected token '?'", "Unexpected token ?" -> " unexpected ?"
                else -> ""
            } else ""
            val position = line.takeIf { it in 1..9_999_999 } ?: 0
            return WebScriptError("$kind$token $file:$position", token.isNotEmpty())
        }
    }
}

internal class WebViewProblem(
    val entry: WebEntry,
    val stage: Stage,
    val error: WebScriptError? = null,
) {
    enum class Stage { Initialization, Controller, Navigation, EmptyRoot, Renderer }

    private val location = "entry=$entry stage=$stage"
    private val first = "first=${error?.summary ?: "unavailable"}"
    private val webView = WebViewInfo.current()
    val offerCompatibility = ApkVariant.installed == ApkVariant.Standard && webView.offerCompatibility(stage, error)
    val diagnostics = "Deck ${BuildConfig.VERSION_NAME} · Android API ${Build.VERSION.SDK_INT}\n" +
        "engine=${BuildConfig.BROWSER_ENGINE}\n" +
        "WebView=${webView.version}\nprovider=${webView.provider}\n" +
        "$location\n$first"

    init {
        DeckLog.event("web $location $first")
    }
}
