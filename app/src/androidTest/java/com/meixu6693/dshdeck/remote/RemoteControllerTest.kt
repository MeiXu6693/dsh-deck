package com.meixu6693.dshdeck.remote

import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import java.io.Closeable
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

    @Test fun browserLoginVerifiesOnlyTheMountWithoutAnAndroidXListener() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(RemoteBrowserSession.available(context))
        val mount = "https://test.invalid/dsh/"
        val address = OfficialAddress("web-00000000-0000-0000-0000-000000000001", mount)
        val loaded = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            val site = OfficialDsh(address, "", true, false, null, browserOnly = true)
            val view = WebView(context)
            try {
                view.settings.blockNetworkLoads = true
                view.settings.javaScriptEnabled = true
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { loaded.complete(Unit) }
                }
                val html = """<!doctype html><body><script>
                    window.fetch = async (url, init) => {
                      if (url !== location.href + 'api/remoteConnection/status' || init.method !== 'POST' ||
                          init.mode !== 'same-origin' || init.redirect !== 'manual' ||
                          window.DeckRemote || window.DeckSiteReply || window.DeckDeviceSettings) throw Error();
                      const request = JSON.parse(init.body);
                      const reply = {type:'server-response', rpcId:request.rpcId, result:{ok:true}};
                      return new Response(JSON.stringify(reply), {headers:{'content-type':'application/json'}});
                    }
                    </script></body>"""
                view.loadDataWithBaseURL(mount, html, "text/html", "UTF-8", null)
                withTimeout(15_000) { loaded.await() }
                assertNull(site.verify(view, false))
                site.verified(view)
                assertTrue(site.authenticated)
                site.navigating()
                assertTrue(!site.authenticated)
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
