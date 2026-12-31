package com.meixu6693.dshdeck.webshell

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.core.graphics.Insets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Same two scrolling boxes as DSH. The fixed-height navigation is 427.5 physical pixels at 450 dpi. */
@RunWith(AndroidJUnit4::class)
class SidebarScrollTest {
    @Test fun touchReachesLastRowAndReturnsToNavigation() = runBlocking<Unit> {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var host: EdgeGestureHost
            lateinit var page: WebView
            val loaded = CompletableDeferred<Unit>()
            scenario.onActivity { window ->
                page = WebView(window)
                ShellPage.configure(page, allowContent = false)
                page.settings.blockNetworkLoads = true
                host = EdgeGestureHost(window)
                host.addView(page)
                window.setContentView(host)
                host.shellInsets.update(Insets.NONE, 0, 0)
                page.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        host.shellInsets.committed(view)
                        loaded.complete(Unit)
                    }
                }
                page.loadDataWithBaseURL("https://example.invalid/", HTML, "text/html", "UTF-8", null)
            }
            suspend fun check(script: String) = withContext(Dispatchers.Main) {
                val result = CompletableDeferred<String>()
                page.evaluateJavascript(script) { result.complete(it) }
                withTimeout(5000) { result.await() } == "true"
            }
            suspend fun swipe(up: Boolean) {
                withContext(Dispatchers.Main) {
                    val down = SystemClock.uptimeMillis()
                    for (i in 0..20) {
                        val action = when (i) {
                            0 -> MotionEvent.ACTION_DOWN
                            20 -> MotionEvent.ACTION_UP
                            else -> MotionEvent.ACTION_MOVE
                        }
                        val y = if (up) .78f - .024f * i else .30f + .024f * i
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                            host.width * .42f, host.height * y, 0)
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        try { host.dispatchTouchEvent(event) } finally { event.recycle() }
                        delay(30)
                    }
                }
                delay(550)
            }
            try {
                withTimeout(15_000) { loaded.await() }
                assumeTrue("WebView has no scroll-state queries", check("CSS.supports('container-type: scroll-state')"))
                withTimeout(5000) {
                    while (!check("!!document.querySelector('style[data-deck-insets]')")) delay(50)
                }
                assertTrue(check("getComputedStyle(rows).overflowY === 'hidden'"))
                swipe(true)
                assertTrue("Outer scroll must release the list", check("getComputedStyle(rows).overflowY === 'auto'"))
                swipe(true)
                assertTrue("Second swipe must scroll the list", check("rows.scrollTop > 0"))
                val last = "rows.scrollHeight - rows.clientHeight - rows.scrollTop <= 1"
                for (i in 1..5) if (!check(last)) swipe(true) else break
                assertTrue("Last row visible", check(last))
                val top = "rows.scrollTop <= 1 && nav.scrollTop <= 1"
                for (i in 1..7) if (!check(top)) swipe(false) else break
                assertTrue("Navigation visible again", check(top))
            } finally {
                scenario.onActivity {
                    host.shellInsets.reset()
                    host.removeView(page)
                    page.destroy()
                }
            }
        }
    }

    private companion object {
        const val HTML = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            html,body,#root,#nav,#rows {margin:0;height:100%}
            #nav {overflow-y:auto;container-type:scroll-state}
            #rows {overflow-y:auto}
            @container scroll-state(scrollable: bottom) { #rows {overflow-y:hidden} }
            </style><body><div id="root"><div id="nav" data-sidebar-scrollport>
            <div style="height:152px">Navigation</div>
            <div data-sidebar-list-area id="rows"><div style="height:225%">Sessions</div></div>
            </div></div></body>"""
    }
}
