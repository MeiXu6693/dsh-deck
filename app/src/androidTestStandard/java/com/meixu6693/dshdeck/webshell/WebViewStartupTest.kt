package com.meixu6693.dshdeck.webshell

import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Entirely intercepted, top-level fixture. Does not need an account, a network, or an old provider. */
@RunWith(AndroidJUnit4::class)
class WebViewStartupTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val mount = "https://startup.invalid/web/"
    private val marker = "<script>window.__DSH_BOOT__ = {}</script>"
    private val empty = "<div id=root></div>"
    private val broken = "<script>var invalid = = 2;</script><script>throw new TypeError('private detail')</script>"

    @Test fun syntaxFailureShowsNativeDetailsOnlyOnceAndLateContentWins() {
        render(marker + broken + empty) { view, startup, loads ->
            compose.waitUntil(8_000) { startup.problem.value != null }
            val issue = checkNotNull(startup.problem.value)
            assertTrue(issue.error?.parseHint == true)
            assertTrue(issue.diagnostics.contains("first=SyntaxError unexpected = document:"))
            assertTrue(issue.diagnostics.contains(WebViewInfo.current().provider))
            assertTrue(issue.diagnostics.contains(WebViewInfo.current().version))
            assertFalse(issue.diagnostics.contains("private"))
            assertFalse(issue.diagnostics.contains("startup.invalid"))
            compose.onNodeWithText(compose.activity.getString(R.string.diagnostics_copy)).assertIsDisplayed()
            val report = DeckLog.feedback(compose.activity)
            assertTrue(report.contains(WebViewInfo.current().summary))
            assertTrue(report.contains("entry=Local stage=EmptyRoot first=SyntaxError"))
            assertFalse(report.contains("private detail"))
            compose.runOnUiThread { view.evaluateJavascript("document.getElementById('root').appendChild(document.createElement('main'))", null) }
            compose.waitUntil(9_000) { startup.problem.value == null }
            assertEquals(1, loads.get())
        }
    }

    @Test fun silentEmptyPageGetsNeutralPromptAndOnlyExplicitRetryNavigates() {
        render(marker + empty) { view, startup, loads ->
            compose.waitUntil(28_000) { startup.problem.value != null }
            val issue = checkNotNull(startup.problem.value)
            assertNull(issue.error)
            assertEquals(1, loads.get())
            compose.runOnUiThread {
                startup.retryPage(view, issue)
                startup.retryPage(view, issue)
            }
            compose.waitUntil(5_000) { loads.get() == 2 }
            assertNull(startup.problem.value)
        }
    }

    @Test fun newNavigationDiscardsEarlierExceptionAndLoginIsUntouched() {
        render(marker + broken + empty) { view, startup, loads ->
            compose.runOnUiThread { view.loadUrl(mount + "login") }
            compose.waitUntil(5_000) { loads.get() == 2 }
            Thread.sleep(3_000)
            assertNull(startup.problem.value)
        }
    }

    @Test fun embeddedErrorsAndLoginOrRenderedContentAreNotBlank() {
        val html = marker + empty
        render(html) { view, _, _ ->
            fun matches(setup: String, address: String = mount): Boolean = runBlocking {
                val result = CompletableDeferred<String>()
                compose.runOnUiThread {
                    view.evaluateJavascript("$setup; (${WebViewStartup.EMPTY_ROOT})('$address')") { result.complete(it) }
                }
                withTimeout(5_000) { result.await() } == "true"
            }
            assertTrue(matches(""))
            assertFalse(matches("", mount + "other/"))
            assertFalse(matches("document.body.appendChild(document.createTextNode('error'))"))
            assertFalse(matches("document.body.innerHTML = '$empty<p>error</p>'"))
            assertFalse(matches("document.body.innerHTML = '<div id=root><main></main></div>'"))
            assertFalse(matches("document.body.innerHTML = '$empty'; delete window.__DSH_BOOT__"))
        }
    }

    @Test fun listeningForErrorsDoesNotEnableWebDialogs() {
        render("<script>alert('a'); window.ok = !confirm('b') && prompt('c') === null;</script>") { view, _, _ ->
            val answer = CompletableDeferred<String>()
            compose.runOnUiThread { view.evaluateJavascript("window.ok") { answer.complete(it) } }
            assertEquals("true", runBlocking { withTimeout(5_000) { answer.await() } })
        }
    }

    private fun render(html: String, verify: (WebView, WebViewStartup, AtomicInteger) -> Unit) {
        val loaded = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val startup = WebViewStartup(compose.activity.lifecycleScope, WebEntry.Local)
        val page = compose.runOnUiThread {
            WebView(compose.activity).apply {
                ShellPage.configure(this, allowContent = false)
                webChromeClient = startup.chromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val body = if (request.url.toString() == mount) html else "<form></form>"
                        return WebResourceResponse("text/html", "UTF-8", "<!doctype html><body>$body</body>".byteInputStream())
                    }
                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        loads.incrementAndGet()
                        startup.reset(mount)
                    }
                    override fun onPageCommitVisible(view: WebView, url: String) = startup.committed(view)
                    override fun onPageFinished(view: WebView, url: String) {
                        startup.committed(view)
                        loaded.complete(Unit)
                    }
                }
            }
        }
        try {
            compose.setContent {
                AndroidView(factory = { page })
                startup.problem.collectAsState().value?.let {
                    DeckTheme { WebViewProblemDialog(it, dismiss = { startup.dismiss(it) }, retry = { startup.retryPage(page, it) }) }
                }
            }
            compose.runOnUiThread { page.loadUrl(mount) }
            runBlocking { withTimeout(10_000) { loaded.await() } }
            verify(page, startup, loads)
        } finally {
            compose.runOnUiThread {
                startup.reset()
                (page.parent as? ViewGroup)?.removeView(page)
                page.destroy()
            }
        }
    }
}
