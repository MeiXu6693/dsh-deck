package com.meixu6693.dshdeck.remote

import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.webshell.ShellPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteDisplayTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val origin = "https://display.invalid:10456"
    private val mount = "$origin/dsh/"
    private val marker = "<script>window.__DSH_BOOT__ = {}</script>"
    private val oldEngine = "delete Promise.withResolvers; delete AbortSignal.any;"
    private val boot = "<script>window.ready = !!Promise.withResolvers && !!AbortSignal.any</script>"

    @Test fun topDocumentHasMethodsBeforeBootButFramesDoNot() {
        val result = render(
            head = marker,
            body = """$boot<iframe src="/dsh/"></iframe><iframe src="/sign-in"></iframe>""",
            inspect = "[ready, frames[0].ready, frames[1].ready]",
        )
        assertEquals("[true,false,false]", result)
    }

    @Test fun sameMountLoginFormAndOtherPathsKeepTheirOwnEnvironment() {
        val inspect = "[ready, !!Promise.withResolvers, !!AbortSignal.any, !!document.documentElement.dataset.deckLayout]"
        val untouched = "[false,false,false,false]"
        assertEquals(untouched, render(head = "", body = "$boot<form></form>", inspect = inspect))
        assertEquals(untouched, render(url = mount + "login", head = marker, body = boot, inspect = inspect))
    }

    @Test fun opaqueResourceAddressesAreSplitBeforeTheFirstSubscriptionOnlyOnDsh() {
        // Simulate the old parser only inside the compatibility script and the test reader.
        val probe: (String) -> String = { script ->
            """
                ((URL) => {
                  window.readResource = () => {
                    const item = new URL('dsh-resource://device-hub/devices?retry=1');
                    return [item.hostname, item.pathname, item.searchParams.get('retry')];
                  };
                  $script
                })(class extends window.URL {
                  get hostname() { return ''; }
                  get pathname() { return this.href.slice(this.protocol.length).split('?')[0]; }
                });
            """.trimIndent()
        }
        val body = "<script>window.firstRead = readResource()</script>"
        assertEquals(
            """["device-hub","/devices","1"]""",
            render(probe = probe, head = marker, body = body, inspect = "firstRead"),
        )
        assertEquals(
            """["","//device-hub/devices","1"]""",
            render(probe = probe, head = "", body = body, inspect = "firstRead"),
        )
    }

    @Test fun onlyTheMenuWithoutNativePositioningMovesAndCleanupReleasesIt() {
        // Scope the simulated CSS probe to this invocation. The actual renderer,
        // the site's CSS object and the layout measurements stay native.
        val area = compose.activity.assets.open("webshell/safe-area.js").bufferedReader().use { it.readText() }
        val result = render(
            probe = { script ->
                "((CSS) => { $script })({ supports: key => key !== 'position-area' });"
            },
            head = marker + """
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <style>
                  body { margin: 0; }
                  #root { height: 100vh; }
                  button { position: fixed; top: 160px; left: 100px; width: 60px; height: 32px; }
                  [data-menu-material] { position: fixed; top: 0; left: 0; width: 80px; height: 40px; }
                </style>""",
            body = """
                <div id="root">
                  <button aria-haspopup="menu" aria-expanded="true" aria-controls="picker"></button>
                  <button aria-haspopup="menu" aria-expanded="true" aria-controls="account"></button>
                </div>
                <div id="picker" data-menu-material data-model-menu></div>
                <div id="account" data-menu-material data-anchor-side="top"></div>
                <div id="unrelated" data-menu-material data-model-menu></div>""",
            inspect = """
                (() => {
                  const applied = $area(0,0,0,0);
                  const gap = () => document.querySelector('button').getBoundingClientRect().top -
                    document.getElementById('picker').getBoundingClientRect().bottom;
                  const first = gap();
                  document.querySelector('button').style.top = '180px';
                  window.dispatchEvent(new Event('scroll'));
                  const second = gap();
                  const moved = Array.from(document.querySelectorAll('[data-deck-menu]'), el => el.id);
                  document.querySelector('style[data-deck-insets]').disconnectPanels();
                  window.dispatchEvent(new Event('scroll'));
                  return [applied, first, second, moved, !!document.querySelector('[data-deck-menu]')];
                })()
            """,
        )
        assertEquals("""[true,8,8,["picker"],false]""", result)
    }

    private fun render(
        url: String = mount,
        probe: ((String) -> String)? = null,
        head: String,
        body: String,
        inspect: String,
    ): String = runBlocking {
        assumeTrue(RemoteWebSupport.has(WebViewFeature.DOCUMENT_START_SCRIPT))
        val finished = CompletableDeferred<String>()
        val view = compose.runOnUiThread { WebView(compose.activity) }
        try {
            compose.runOnUiThread {
                compose.activity.setContentView(view)
                ShellPage.configure(view, allowContent = false)
                if (probe == null) {
                    checkNotNull(ShellPage.atDocumentStart(view, origin, oldEngine))
                    ShellPage.Compatibility(view, origin, mount)
                } else {
                    val script = probe(ShellPage.compatibility(view.context, mount))
                    checkNotNull(ShellPage.atDocumentStart(view, origin, script))
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val content = if (request.isForMainFrame) body else boot
                        val html = "<!doctype html><head>$head</head><body>$content</body>"
                        return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        view.evaluateJavascript(inspect) { finished.complete(it) }
                    }
                }
                view.loadUrl(url)
            }
            withTimeout(10_000) { finished.await() }
        } finally {
            compose.runOnUiThread {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
        }
    }
}
