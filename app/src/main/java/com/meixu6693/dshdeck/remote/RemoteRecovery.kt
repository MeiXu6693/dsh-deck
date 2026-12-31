package com.meixu6693.dshdeck.remote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

// A relay grant dies with its parent. Keep only the visible pixels in the
// foreground window, never a live renderer, a disk cache or a saved state.
internal fun recoveryFrame(window: Window, view: View): Bitmap? {
    if (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
        !view.isShown || view.windowToken != window.decorView.windowToken ||
        view.width <= 0 || view.height <= 0) return null
    val scale = minOf(1f, 1280f / maxOf(view.width, view.height))
    return try {
        val frame = Bitmap.createBitmap((view.width * scale).toInt(), (view.height * scale).toInt(),
            Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame).apply { scale(scale, scale) })
        frame
    } catch (_: RuntimeException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

@Composable
internal fun RemoteRecovery(frame: Bitmap, options: () -> Unit) {
    val colors = DeckTheme.colors
    BackHandler(onBack = options)
    Box(Modifier.fillMaxSize().background(colors.bg).clickable(onClick = options)) {
        Image(frame.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds, alpha = 0.62f)
        Text(tr(R.string.remote_lost), Modifier.align(Alignment.TopCenter).safeDrawingPadding()
            .padding(12.dp).background(colors.surface, DeckShapes.Pill)
            .padding(horizontal = 16.dp, vertical = 8.dp), style = DeckType.Label, color = colors.ink)
    }
}
