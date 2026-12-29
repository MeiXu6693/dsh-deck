package com.meixu6693.dshdeck.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The DSH mark on a tile, sized for the surface that displays it. */
@Composable
fun DeckLogo(size: Dp, modifier: Modifier = Modifier, corner: Dp = size * 0.28f) {
    val dark = DeckTheme.colors.isDark
    Image(
        painterResource(R.drawable.dsh_brand_mark), contentDescription = null,
        modifier.size(size).clip(RoundedCornerShape(corner))
            .background(if (dark) Color.Black else Color.White).padding(size * 0.10f),
        contentScale = ContentScale.Fit,
        colorFilter = ColorFilter.tint(if (dark) Color.White else Color.Black),
    )
}

internal val TakeoverYellow = Color(0xFFFFCC33)

@Composable
internal fun DeckFloatingMark(
    size: Dp, modifier: Modifier = Modifier, running: Boolean = false, waiting: Boolean = false,
) {
    val dark = DeckTheme.colors.isDark
    val tint = ColorFilter.tint(if (dark) Color.White else Color.Black)
    Box(
        modifier.size(size).background(if (dark) Color.Black else Color.White, CircleShape)
            .then(if (waiting) Modifier.border(2.dp, TakeoverYellow, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (!running && !waiting) {
            Image(
                painterResource(R.drawable.dsh_brand_mark), contentDescription = null,
                modifier = Modifier.size(size * 0.88f), contentScale = ContentScale.Fit, colorFilter = tint,
            )
            return@Box
        }
        // The 60 original DSH frames are tiled in 10 columns, at 50 ms per frame.
        val image = ImageBitmap.imageResource(R.drawable.dsh_running_whale)
        val frame = remember { mutableIntStateOf(0) }
        val view = LocalView.current
        if (!DeckTheme.reduceMotion) LaunchedEffect(view) {
            while (true) {
                if (view.isShown) frame.intValue = withFrameMillis { ((it / 50) % 60).toInt() }
                delay(if (view.isShown) 45L else 500L)
            }
        }
        Canvas(Modifier.size(size * 0.84f)) {
            val n = frame.intValue
            val side = image.width / 10
            val pixels = this.size.width.roundToInt()
            drawImage(
                image, srcOffset = IntOffset(n % 10 * side, n / 10 * side), srcSize = IntSize(side, side),
                dstSize = IntSize(pixels, pixels), colorFilter = tint,
            )
        }
    }
}
