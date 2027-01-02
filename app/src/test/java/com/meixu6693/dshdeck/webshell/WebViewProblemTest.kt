package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewProblemTest {
    private val root = "https://display.invalid/mount/"

    @Test fun onlyKnownChromiumProvidersAreOfferedAnEarlySwitch() {
        fun google(version: String) = WebViewInfo("com.google.android.webview", version)
        assertTrue(google("83.0.4103.106").legacy)
        assertTrue(WebViewInfo("com.android.webview", "93.0.4577.82").legacy)
        for (version in listOf("94.0.4606.5", "162.0.0.1", "0.0.0.0", "4.2", "93-vendor", "unknown"))
            assertFalse(google(version).legacy)
        val custom = WebViewInfo("com.vendor.webview", "83.0.4103.106")
        assertFalse(custom.legacy)
        assertFalse(custom.offerCompatibility(WebViewProblem.Stage.EmptyRoot, null))
        val parse = WebScriptError.classify("SyntaxError: Unexpected token '='", root, 1, root, false)
        assertTrue(custom.offerCompatibility(WebViewProblem.Stage.EmptyRoot, parse))
        assertFalse(google("83.0.4103.106").offerCompatibility(WebViewProblem.Stage.Navigation, null))
        assertFalse(custom.offerCompatibility(WebViewProblem.Stage.Renderer, parse))
    }

    @Test fun identityKeepsFullProviderVersionWithoutGuessing() {
        val provider = WebViewInfo("com.vendor.webview", "93.0.4576.0-oem_2")
        assertEquals("WebView=93.0.4576.0-oem_2 provider=com.vendor.webview", provider.summary)
        assertEquals("WebView=unknown provider=unknown", WebViewInfo(null, null).summary)
        assertEquals("WebView=unknown provider=unknown",
            WebViewInfo("com.vendor\nextra", "99.0\nother").summary)
        assertEquals("unknown", WebViewInfo("com." + "a".repeat(200), "1").provider)
    }

    @Test fun legacyTokensAndPositionAreTheOnlyExcerpts() {
        for (token in listOf("=", "{", "?")) {
            val error = checkNotNull(WebScriptError.classify("Uncaught SyntaxError: Unexpected token '$token'",
                root + "assets/index.js?private=omit", 12, root, false))
            assertTrue(error.parseHint)
            assertEquals("SyntaxError unexpected $token asset:12", error.summary)
            assertEquals(error.summary, WebScriptError.classify("Uncaught SyntaxError: Unexpected token $token",
                root + "assets/index.js", 12, root, false)?.summary)
        }
        assertEquals("SyntaxError unexpected = document:48",
            WebScriptError.classify("SyntaxError: Unexpected token '='", root + "#ignored", 48, root, false)?.summary)
    }

    @Test fun arbitraryTextAndJsonAreNeverParserHints() {
        for (text in listOf("Unexpected token '='", "Unexpected token '<', not JSON", "Unexpected token 'private'",
            "Unexpected token '{' in JSON at position 34", "bad\nvalue", "x".repeat(10_000))) {
            val error = checkNotNull(WebScriptError.classify("Uncaught (in promise) SyntaxError: $text",
                root + "plugins/??private", Int.MAX_VALUE, root, false))
            assertFalse(error.parseHint)
            assertEquals("SyntaxError bundle:0", error.summary)
        }
        assertEquals("TypeError document:1",
            WebScriptError.classify("Uncaught TypeError: private", root, 1, root, false)?.summary)
        assertNull(WebScriptError.classify("private: SyntaxError", root, 0, root, false))
    }

    @Test fun loginOtherSitesAndControllerScriptsAreSeparate() {
        val error = "Uncaught SyntaxError: Unexpected token '{'"
        for (source in listOf("", root + "?query", root + "login", root + "app.js",
            "https://other.invalid/mount/assets/index.js", "https://display.invalid/assets/index.js")) {
            assertNull(WebScriptError.classify(error, source, 3, root, false))
        }
        assertNull(WebScriptError.classify(error, root + "assets/index.js", 3, root, true))
        assertEquals("SyntaxError unexpected { client:3",
            WebScriptError.classify(error, root + "app.js", 3, root, true)?.summary)
    }
}
