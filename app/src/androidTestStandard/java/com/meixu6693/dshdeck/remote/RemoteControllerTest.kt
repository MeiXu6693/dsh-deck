package com.meixu6693.dshdeck.remote

import android.content.ContextWrapper
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No network, saved accounts or remote hosts. Exercise the APK's actual entry page and bundled client. */
@RunWith(AndroidJUnit4::class)
class RemoteControllerTest {
    @Test fun bundledLoginWithoutProviderListener() = checkLogin(false)

    @Test fun bundledLoginWithProviderDefaults() =
        checkLogin(RemoteWebSupport.has(WebViewFeature.WEB_MESSAGE_LISTENER))

    @Test fun temporaryBrowserHasItsOwnProcessAndStopsBeforeAnotherVisit() = runBlocking<Unit> {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            repeat(2) {
                val hello = CompletableDeferred<Messenger>()
                val stopped = CompletableDeferred<Unit>()
                val broker = Messenger(Handler(Looper.getMainLooper()) { message ->
                    if (message.sendingUid == Process.myUid() && message.what == RemoteBrowserSession.HELLO) {
                        hello.complete(message.replyTo)
                    }
                    true
                })
                scenario.onActivity { activity ->
                    activity.startActivity(Intent(activity, RemoteBrowserActivity::class.java)
                        .putExtra(RemoteBrowserSession.BROKER, broker))
                }
                val child = withTimeout(15_000) { hello.await() }
                assertFalse("The browser must never run in the main process", child.binder is Binder)
                child.binder.linkToDeath({ stopped.complete(Unit) }, 0)
                // No URL, credentials, or site content sent to this process.
                child.send(Message.obtain(null, RemoteBrowserSession.STOP))
                withTimeout(15_000) { stopped.await() }
            }
        }
    }

    @Test fun onlyVerifiedSitesReuseTheirOwnBrowserDirectoryUntilForgotten() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "browser").toFile()
        val context = object : ContextWrapper(app) {
            override fun getDataDir() = root
            override fun getCacheDir() = File(root, "cache")
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences(root.name, mode)
        }
        val profiles = RemoteBrowserProfiles(context)
        val first = OfficialAddress("web-" + UUID.randomUUID(), "https://test.invalid/")
        val second = OfficialAddress("web-" + UUID.randomUUID(), "https://test.invalid/team/")
        val a = profiles.directory(first)
        val b = profiles.directory(second)
        val temporary = profiles.directory(null)
        assertFalse(a == b || a == profiles.directory(first))
        assertFalse(temporary == profiles.directory(null))
        fun marker(suffix: String) = File(context.dataDir, "app_webview_" + suffix + "/probe")
        try {
            profiles.verified(first, a)
            profiles.verified(second, b)
            for (suffix in listOf(a, b, temporary)) {
                val file = marker(suffix)
                assertTrue(file.parentFile!!.mkdir())
                assertTrue(file.createNewFile())
            }
            val cache = File(context.cacheDir, "WebView_$a")
            assertTrue(cache.mkdirs())
            val unrelated = marker("janux")
            assertTrue(unrelated.parentFile!!.mkdir())
            assertTrue(unrelated.createNewFile())
            Files.createSymbolicLink(File(cache, "link").toPath(), unrelated.parentFile!!.toPath())
            val next = RemoteBrowserProfiles(context)
            next.prune()
            assertEquals(a, next.directory(first))
            assertEquals(b, next.directory(second))
            assertTrue(marker(a).exists() && marker(b).exists())
            assertTrue(cache.exists())
            assertFalse(marker(temporary).exists())
            next.forget(first.id)
            assertFalse(marker(a).exists() || cache.exists())
            assertTrue(unrelated.exists())
            assertFalse(profiles.directory(first) == a)
            assertEquals(b, profiles.directory(second))
            assertTrue(marker(b).exists())
        } finally {
            app.deleteSharedPreferences(root.name)
            root.deleteRecursively()
        }
    }

    @Test fun browserLoginVerifiesOnlyTheMountWithoutAnAndroidXListener() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(RemoteBrowserSession.available(context))
        val mount = "https://test.invalid/dsh/"
        val address = OfficialAddress("web-00000000-0000-0000-0000-000000000001", mount)
        withContext(Dispatchers.Main) {
            val site = OfficialDsh(address, "", true, false, null, browserOnly = true)
            val view = WebView(context)
            try {
                view.settings.javaScriptEnabled = true
                val html = """<!doctype html><body><script>
                    window.calls = 0;
                    window.fetch = async (url, init) => {
                      window.calls++;
                      if (url !== location.href + 'api/remoteConnection/status' || init.method !== 'POST' ||
                          init.mode !== 'same-origin' || init.redirect !== 'manual' ||
                          window.DeckRemote || window.DeckSiteReply || window.DeckDeviceSettings) throw Error();
                      const request = JSON.parse(init.body);
                      const reply = {type:'server-response', rpcId:request.rpcId, result:{ok:true}};
                      return new Response(JSON.stringify(reply), {headers:{'content-type':'application/json'}});
                    }
                    </script></body>"""

                // Use a real document URL like RemoteNavigation does. Loading data with a null
                // history URL can leave WebView.getUrl() pointing at about:blank.
                suspend fun load(page: String) {
                    val loaded = CompletableDeferred<Unit>()
                    view.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                            if (request.isForMainFrame && request.url.toString() == page)
                                return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
                            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                                emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        }
                        override fun onPageFinished(view: WebView, url: String) {
                            if (url == page) loaded.complete(Unit)
                        }
                    }
                    view.loadUrl(page)
                    withTimeout(15_000) { loaded.await() }
                    assertEquals(page, view.url)
                }
                suspend fun calls(): String {
                    val count = CompletableDeferred<String>()
                    view.evaluateJavascript("window.calls") { count.complete(it) }
                    return withTimeout(5_000) { count.await() }
                }
                load(mount + "sign-in/")
                assertEquals("network", site.verify(view, false))
                assertEquals("0", calls())
                assertFalse(site.authenticated)
                site.navigating()
                load(mount)
                assertNull(site.verify(view, false))
                assertEquals("1", calls())
                site.verified(view)
                assertTrue(site.authenticated)
                site.navigating()
                assertFalse(site.authenticated)
            } finally {
                site.destroy()
                view.destroy()
            }
        }
    }

    private fun checkLogin(listener: Boolean) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val view = withContext(Dispatchers.Main) { WebView(context) }
        val result = CompletableDeferred<JSONObject>()
        val operations = mutableListOf<String>()
        var controller: Closeable? = null
        try {
            withContext(Dispatchers.Main) {
                controller = configureController(view, { result.completeExceptionally(IllegalStateException()) },
                    listener) { raw, reply ->
                    val request = JSONObject(raw)
                    operations += request.getString("op")
                    if (operations.size == 1 && operations.first() == "load") {
                        reply(JSONObject().put("id", request.getLong("id")).put("value", JSONObject()).toString())
                    } else result.complete(request)
                }
                view.loadUrl(CONTROLLER_PAGE)
            }
            val screen = withTimeout(20_000) { result.await() }
            assertEquals(listOf("load", "setup"), operations)
            assertEquals("login", screen.getString("kind"))
            assertTrue(screen.getBoolean("compact"))
        } finally {
            withContext(Dispatchers.Main) {
                controller?.close()
                view.destroy()
            }
        }
    }
}
