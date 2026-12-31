package com.meixu6693.dshdeck.remote

import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteRecoveryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun visiblePageCanBeDestroyedBeforeTheRetryMenuIsShown() {
        val ready = CompletableDeferred<Unit>()
        val activity = compose.activity
        val window = activity.window
        lateinit var view: WebView
        var preview by mutableStateOf<Bitmap?>(null)
        var options = 0
        compose.setContent {
            DeckTheme {
                val frame = preview
                if (frame != null) RemoteRecovery(frame) { options++ }
                else AndroidView(factory = { context ->
                    WebView(context).apply {
                        view = this
                        settings.blockNetworkLoads = true
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                view.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                                    override fun onComplete(requestId: Long) { ready.complete(Unit) }
                                })
                            }
                        }
                        loadDataWithBaseURL("https://test.invalid/", "<body style='background:#006633'>",
                            "text/html", "UTF-8", null)
                    }
                }, modifier = Modifier.fillMaxSize())
            }
        }
        runBlocking { withTimeout(15_000L) { ready.await() } }
        compose.runOnIdle {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            assertNull(recoveryFrame(window, view))
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            preview = requireNotNull(recoveryFrame(window, view))
        }
        compose.runOnIdle {
            assertNull(view.parent)
            view.destroy()
            val frame = requireNotNull(preview)
            assertTrue(maxOf(frame.width, frame.height) <= 1280)
            assertEquals(Color.rgb(0, 102, 51), frame.getPixel(frame.width / 2, frame.height / 2))
        }
        compose.onNodeWithText(tr(R.string.remote_lost)).performClick()
        compose.runOnIdle {
            assertEquals(1, options)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(2, options)
        }
    }
}
