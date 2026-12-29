package com.meixu6693.dshdeck.webshell

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhonePreviewDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun controlsResizeTheExpandedPreviewAndResetIt() {
        var scale by mutableFloatStateOf(1f)
        compose.setContent {
            DeckTheme(reduceMotion = true) { PreviewZoomControls(scale, { scale = PopupSizing.scale(it) }) }
        }
        fun width() = compose.runOnIdle { PopupSizing.expanded(640, 360, 1080, 1920, 2f, zoom = scale).width }
        val initial = width()
        compose.onNodeWithTag("preview-smaller").performClick()
        assertTrue(width() < initial)
        compose.onNodeWithTag("preview-larger").performClick()
        compose.onNodeWithTag("preview-larger").performClick()
        assertTrue(width() > initial)
        compose.onNodeWithTag("preview-reset").performClick()
        assertEquals(initial, width())
    }

    @Test fun livePreviewKeepsAllEdgesWhenRotatingAndReplacingFrames() {
        compose.runOnIdle {
            val view = PhonePreviewFrame(ApplicationProvider.getApplicationContext())
            fun show(width: Int, height: Int, color: Int) {
                val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                frame.eraseColor(color)
                val canvas = Canvas(frame)
                val paint = android.graphics.Paint()
                paint.color = Color.RED
                canvas.drawRect(0f, 0f, 12f, 12f, paint)
                paint.color = Color.BLUE
                canvas.drawRect(width - 12f, height - 12f, width.toFloat(), height.toFloat(), paint)
                view.bitmap = frame
                for (edge in listOf(120, 240)) {
                    view.layout(0, 0, edge, edge)
                    val target = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(target))
                    val left = if (width < height) edge / 4 else 0
                    val top = if (width > height) edge / 4 else 0
                    assertEquals(Color.TRANSPARENT, target.getPixel(0, 0))
                    assertEquals(Color.RED, target.getPixel(left + 3, top + 3))
                    assertEquals(color, target.getPixel(edge / 2, edge / 2))
                    assertEquals(Color.BLUE, target.getPixel(edge - left - 4, edge - top - 4))
                }
            }
            show(160, 80, Color.WHITE)
            show(80, 160, Color.GREEN)
            show(80, 160, Color.YELLOW)
            show(160, 80, Color.CYAN)
        }
    }
}
