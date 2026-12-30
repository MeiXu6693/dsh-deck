package com.meixu6693.dshdeck.webshell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.capsule.runOverlayOpen
import com.meixu6693.dshdeck.ui.theme.DeckRadius
import com.meixu6693.dshdeck.ui.theme.DeckTheme

/** One fixed window covers both ends. Only the drawing changes between them. */
internal class PreviewEdgeMotion(
    val preview: IntRect,
    val tab: IntRect,
    val closing: Boolean,
    val pull: Float,
    private val speed: Float,
) {
    val bounds = IntRect(minOf(preview.left, tab.left), minOf(preview.top, tab.top),
        maxOf(preview.right, tab.right), maxOf(preview.bottom, tab.bottom))
    val progress = Animatable(if (closing) 0f else 1f)

    suspend fun play() {
        // Carry an outward swipe into the curve, then stop at the strip without bouncing.
        val ms = if (closing) 250 else 280
        val slope = (speed * ms / 1000f / preview.width).coerceIn(0.35f, 2.6f)
        val curve = if (closing) CubicBezierEasing(0.24f, 0.24f * slope, 0.22f, 1f)
            else CubicBezierEasing(0.18f, 0.72f, 0.22f, 1f)
        progress.animateTo(if (closing) 1f else 0f, tween(ms, easing = curve))
    }
}

/** Keep the live AndroidView at its native aspect ratio and crop it as the rim closes. */
@Composable
internal fun PreviewEdgeSurface(
    size: PopupSize,
    motion: PreviewEdgeMotion?,
    pull: () -> Float,
    rim: Color,
    handle: Color,
    done: Boolean,
    onSettled: (PreviewEdgeMotion) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val still = DeckTheme.reduceMotion
    val colors = DeckTheme.colors
    LaunchedEffect(motion, still) {
        if (motion == null) return@LaunchedEffect
        runOverlayOpen(still) { motion.play() }
        onSettled(motion)
    }
    val w = motion?.bounds?.width ?: size.width
    val h = motion?.bounds?.height ?: size.height
    Box(
        Modifier.size(with(density) { w.toDp() }, with(density) { h.toDp() })
            .clipToBounds()
            .drawWithCache {
                val path = Path()
                val tabW = TabLineWidth.roundToPx().toFloat()
                val tabH = TabLineHeight.roundToPx().toFloat()
                val radius = DeckRadius.Card.toPx()
                val edge = colors.surface.copy(alpha = 0.8f)
                val stroke = if (done) 0.5.dp.toPx() else 2.dp.toPx()
                val lastStroke = 1.dp.toPx()
                onDrawWithContent {
                    if (motion == null) {
                        val offset = pull()
                        if (offset == 0f) drawContent()
                        else translate(left = offset) { this@onDrawWithContent.drawContent() }
                        return@onDrawWithContent
                    }
                    val t = motion.progress.value
                    val box = motion.bounds
                    val start = motion.preview
                    val end = motion.tab
                    // The leading edge moves first. Height follows slightly later.
                    val vertical = t * (0.55f + 0.45f * t)
                    val width = start.width + (tabW - start.width) * t
                    val height = start.height + (tabH - start.height) * vertical
                    val x = (start.left - box.left + motion.pull) * (1f - t) +
                        (end.left - box.left + (end.width - tabW) / 2f) * t
                    val y = (start.top - box.top) * (1f - vertical) +
                        (end.top - box.top + (end.height - tabH) / 2f) * vertical
                    val r = minOf(radius, width / 2f, height / 2f)
                    val region = Rect(x, y, x + width, y + height)
                    val fade = ((t - 0.48f) / 0.44f).coerceIn(0f, 1f)
                    val tint = fade * fade * (3f - 2f * fade)
                    if (tint < 1f) {
                        path.reset()
                        path.addRoundRect(RoundRect(region, CornerRadius(r)))
                        val zoom = minOf(1f, height / start.height)
                        clipPath(path) {
                            translate(region.center.x - start.width * zoom / 2f,
                                region.center.y - start.height * zoom / 2f) {
                                scale(zoom, zoom, Offset.Zero) { this@onDrawWithContent.drawContent() }
                            }
                        }
                    }
                    if (tint > 0f) drawRoundRect(handle, region.topLeft, region.size, CornerRadius(r), alpha = tint)
                    val line = stroke + (lastStroke - stroke) * tint
                    drawRoundRect(lerp(rim, edge, tint), Offset(x + line / 2, y + line / 2),
                        Size(width - line, height - line), CornerRadius((r - line / 2).coerceAtLeast(0f)),
                        style = Stroke(line))
                }
            },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        Box(Modifier.size(with(density) { size.width.toDp() }, with(density) { size.height.toDp() })
            .graphicsLayer(), content = content)
    }
}
