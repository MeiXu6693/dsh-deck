package com.meixu6693.dshdeck.webshell

import android.webkit.WebResourceRequest
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.remote.CONTROLLER_PAGE
import com.meixu6693.dshdeck.remote.configureController
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GeckoPageTest {
    private fun <T> CompletableDeferred<T>.get() = runBlocking { withTimeout(180_000) { await() } }

    private fun withPage(test: (ActivityScenario<ComponentActivity>, DshPage) -> Unit) {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var page: DshPage
            scenario.onActivity { activity ->
                page = DshPage(activity)
                activity.setContentView(page)
            }
            try { test(scenario, page) } finally { scenario.onActivity { page.destroy() } }
        }
    }

    private fun ActivityScenario<ComponentActivity>.eval(view: DshPage, code: String): String {
        val result = CompletableDeferred<String>()
        onActivity { view.evaluateJavascript(code) { result.complete(it) } }
        return result.get()
    }

    @Test fun localBridgeOnlyBelongsToRegisteredTopDocument() = withPage { scenario, page ->
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val html = if (request.path == "/") """
                        <script>window.__DSH_BOOT__ = {}; class Example { static { this.a ??= 42 } }</script>
                        <div id=root>rendered</div><iframe src="/frame"></iframe>
                    """ else "<div id=root>frame</div>"
                    return MockResponse().setHeader("Content-Type", "text/html").setBody("<!doctype html>$html")
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "http://127.0.0.1:${server.port}"
            val loaded = CompletableDeferred<Unit>()
            val second = CompletableDeferred<Unit>()
            val captured = AtomicBoolean()
            val old = CompletableDeferred<PageReply>()
            val pong = CompletableDeferred<String>()
            scenario.onActivity {
                ShellPage.configure(page, allowContent = true)
                page.webViewClient = object : PageClient() {
                    override fun onPageFinished(view: DshPage, url: String) {
                        if (url == "$origin/") loaded.complete(Unit) else second.complete(Unit)
                    }
                    override fun onReceivedError(view: DshPage, request: WebResourceRequest, error: PageError) {
                        loaded.completeExceptionally(IllegalStateException("Load ${error.errorCode}"))
                    }
                }
                val bridge = DeckShellBridge(WebShellActivity(), { key -> key == "test-proof" },
                    { error("unexpected permission") }, { task -> task() }, captured::set, {}, page::evaluateJavascript)
                BrowserEngine.bridge(page, origin, bridge, "DeckNative")
                PageApi.addWebMessageListener(page, "DeckProbe", setOf(origin)) { source, message, from, main, reply ->
                    check(main && source === page && from.toString() == origin)
                    if (message.data == "ping") {
                        old.complete(reply)
                        reply.postMessage("pong")
                    } else pong.complete(message.data.orEmpty())
                }
                ShellPage.atDocumentStart(page, origin, ShellPage.installer(it) + "('$origin','test-proof');")
                page.loadUrl("$origin/")
            }
            loaded.get()
            assertEquals("42", scenario.eval(page, "Example.a"))
            assertEquals("\"undefined\"", scenario.eval(page, "typeof frames[0].DeckNative"))
            assertEquals("\"undefined\"", scenario.eval(page, "typeof frames[0].DeckProbe"))
            assertEquals("\"function\"", scenario.eval(page, "typeof DeckShellBridge.captureHorizontal"))
            assertEquals("\"\"", scenario.eval(page, "DeckShellBridge.takeResumeSession()"))
            assertEquals("false", scenario.eval(page, "DeckNative.requestVoiceSetting('invalid', 'lockedWake', true)"))
            assertEquals("true", scenario.eval(page, "DeckShellBridge.captureHorizontal(true); true"))
            assertTrue(captured.get())
            scenario.eval(page, "DeckNative.captureHorizontal('denied', false)")
            scenario.eval(page, "DeckShellBridge.captureHorizontal('false')")
            scenario.eval(page, """prompt('test-proof', '["captureHorizontal","test-proof",false]')""")
            assertTrue(captured.get())
            scenario.eval(page, "DeckProbe.onmessage = e => DeckProbe.postMessage(e.data); DeckProbe.postMessage('ping')")
            assertEquals("pong", pong.get())
            scenario.onActivity { page.loadUrl("$origin/next") }
            second.get()
            scenario.eval(page, "DeckProbe.onmessage = () => { window.stale = true }")
            scenario.onActivity { old.get().postMessage("late") }
            assertEquals("false", scenario.eval(page, "!!window.stale"))
        }
    }

    @Test fun packagedControllerStartsWithoutAnExternalSite() = withPage { scenario, page ->
        val setup = CompletableDeferred<JSONObject>()
        val operations = mutableListOf<String>()
        scenario.onActivity {
            configureController(page, { setup.completeExceptionally(IllegalStateException("Controller stopped")) }) { data, reply ->
                val request = JSONObject(data)
                operations += request.getString("op")
                if (operations.size == 1 && operations.first() == "load") {
                    reply(JSONObject().put("id", request.getLong("id")).put("value", JSONObject()).toString())
                } else setup.complete(request)
            }
            page.loadUrl(CONTROLLER_PAGE)
        }
        assertEquals("login", setup.get().getString("kind"))
        assertEquals(listOf("load", "setup"), operations)
    }
}
