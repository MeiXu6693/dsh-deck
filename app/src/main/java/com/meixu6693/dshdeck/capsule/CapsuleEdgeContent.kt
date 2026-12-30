package com.meixu6693.dshdeck.capsule

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlin.math.roundToInt

/** Crop the original whale at its centre. The window shrinks with the visible pixels. */
@Composable
fun CapsuleEdgeContent(
    side: DockSide,
    alpha: Float,
    view: CapsuleView.Shown = CapsuleView.Shown(CapsuleKind.Idle, CapsuleCopy.IDLE),
    onReveal: () -> Unit,
) {
    val colors = DeckTheme.colors
    val still = DeckTheme.reduceMotion
    val progress = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(still) {
        if (still) progress.snapTo(1f)
        else progress.animateTo(1f, tween(CapsuleController.SNAP_MS.toInt()))
    }
    val label = stringResource(R.string.capsule_edge_reveal)
    Box(
        Modifier.padding(vertical = CapsuleShadowRoom)
            .testTag("capsule-edge")
            .clipToBounds()
            .clickable(role = Role.Button, onClickLabel = label, onClick = onReveal)
            .semantics { contentDescription = CapsuleCopy.describe(view) }
            .layout { measurable, constraints ->
                val ball = measurable.measure(constraints.copy(minWidth = 0))
                val start = ball.width + CapsuleController.EDGE_MARGIN_DP.dp.roundToPx()
                val target = ball.width / 2f
                val width = (start + (target - start) * progress.value).roundToInt()
                    .coerceIn(constraints.minWidth, constraints.maxWidth)
                // DockSide is physical, even when the app language is RTL.
                layout(width, ball.height) {
                    ball.place(if (side == DockSide.Left) width - ball.width else 0, 0)
                }
            }.size(CapsuleHeight),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .graphicsLayer { this.alpha = 1f - (1f - alpha) * progress.value }
                .background(colors.surface.copy(alpha = 0.95f), CircleShape)
                .border(0.5.dp, colors.glassEdge, CircleShape),
            contentAlignment = Alignment.Center,
        ) { CapsuleLogo(view) }
        Ring(view.kind, need = false, modifier = Modifier.matchParentSize())
    }
}
