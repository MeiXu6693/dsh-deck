package com.meixu6693.dshdeck.remote

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 只加载测试包内的固定页面，检查远程会话退到后台时的视口和调度。 */
@RunWith(AndroidJUnit4::class)
class RemoteKeepAliveHostTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private lateinit var host: RemoteKeepAliveHost
    private lateinit var view: WebView

    @Before
    fun setUp() {
        instr.runOnMainSync {
            host = RemoteKeepAliveHost(ctx)
            view = WebView(ctx).apply {
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.javaScriptEnabled = true
            }
            assertTrue(host.attach(view))
        }
    }

    @After
    fun tearDown() {
        instr.runOnMainSync {
            host.close()
            view.destroy()
        }
    }

    private suspend fun load() {
        val html = instr.context.assets.open("web-fixtures/host.html").bufferedReader().use { it.readText() }
        val ready = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    ready.complete(Unit)
                }
            }
            view.loadDataWithBaseURL("https://example.invalid/", html, "text/html", "UTF-8", null)
        }
        withTimeout(20_000) { ready.await() }
    }

    private suspend fun js(script: String): String = withContext(Dispatchers.Main) {
        val result = CompletableDeferred<String>()
        view.evaluateJavascript(script) { result.complete(it) }
        withTimeout(5_000) { result.await() }
    }

    private suspend fun num(expr: String): Int {
        val raw = js(expr)
        return raw.toIntOrNull() ?: throw AssertionError("$expr is not a number: $raw")
    }

    private fun topResumed(): String? {
        val lines = DeviceSupport.sh("dumpsys activity activities").lines().map { it.trim() }
        return lines.firstOrNull { it.startsWith("topResumedActivity") || it.startsWith("mTopResumedActivity") }
            // 有的安卓 11、12 系统只在摘要里给出当前前台的 Activity
            ?: lines.firstOrNull { it.startsWith("ResumedActivity:") }
    }

    @Test
    fun rendersInBackgroundWithoutTouchingMainScreen() = runBlocking<Unit> {
        val before = topResumed()
        assertNotNull("topResumedActivity not found in dumpsys", before)
        load()
        assertEquals("\"host\"", js("document.title"))
        assertEquals(before, topResumed())
        withContext(Dispatchers.Main) { assertTrue(view.isAttachedToWindow) }
    }

    @Test
    fun pageThinksItIsVisible() = runBlocking<Unit> {
        load()
        assertEquals("\"visible\"", js("document.visibilityState"))
    }

    @Test
    fun timersAndAnimationFramesRun() = runBlocking<Unit> {
        load()
        val t0 = num("window.ticks")
        val f0 = num("window.frames")
        Thread.sleep(2_000)
        val ticks = num("window.ticks") - t0
        val frames = num("window.frames") - f0
        assertTrue("ticks=$ticks", ticks >= 10)
        assertTrue("frames=$frames", frames >= 10)
    }

    @Test
    fun detachingAPageLeavesTheControllerAttached() {
        instr.runOnMainSync {
            val page = WebView(ctx)
            try {
                page.layout(0, 0, 640, 900)
                assertTrue(host.attach(page, preserveViewport = true))
                assertEquals(640, page.layoutParams.width)
                assertEquals(900, page.layoutParams.height)
                host.detach(page)
                assertNull(page.parent)
                assertTrue(view.isAttachedToWindow)
                host.close()
                assertNull(view.parent)
                assertFalse(host.attach(page))
            } finally {
                host.detach(page)
                page.destroy()
            }
        }
    }
}
