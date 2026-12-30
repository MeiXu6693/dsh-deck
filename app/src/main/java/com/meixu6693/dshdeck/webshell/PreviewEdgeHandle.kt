package com.meixu6693.dshdeck.webshell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlin.math.roundToInt

private val TabWidth = 18.dp
private val TabHeight = 64.dp
internal val TabLineWidth = 6.dp
internal val TabLineHeight = 48.dp

internal fun previewTabSize(density: Float) = PopupSize(
    (TabWidth.value * density).roundToInt(),
    (TabHeight.value * density).roundToInt(),
)

/** Only this small window receives touches. Restoring never enters manual control. */
@Composable
internal fun PreviewEdgeHandle(color: Color, onRestore: () -> Unit) {
    val label = stringResource(R.string.preview_restore_window)
    Box(
        Modifier.size(TabWidth, TabHeight)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onRestore),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(TabLineWidth, TabLineHeight)
            .background(color, CircleShape)
            .border(1.dp, DeckTheme.colors.surface.copy(alpha = 0.8f), CircleShape))
    }
}
