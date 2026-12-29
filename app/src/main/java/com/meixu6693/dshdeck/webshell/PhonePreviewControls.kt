package com.meixu6693.dshdeck.webshell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.components.floatShadow
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

@Composable
private fun PreviewControl(label: String, tag: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(26.dp)
            .floatShadow(DeckTheme.colors, CircleShape)
            .background(DeckTheme.colors.glass, CircleShape)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
internal fun PreviewButton(icon: ImageVector, label: String, onClick: () -> Unit, tag: String) {
    PreviewControl(label, tag, onClick) {
        Icon(icon, label, Modifier.size(13.dp), tint = DeckTheme.colors.ink)
    }
}

@Composable
private fun ZoomButton(mark: String, label: String, tag: String, onClick: () -> Unit) {
    PreviewControl(label, tag, onClick) {
        Text(mark, style = DeckType.Hint, color = DeckTheme.colors.ink)
    }
}

@Composable
internal fun PreviewZoomControls(scale: Float, onScale: (Float) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        ZoomButton("+", stringResource(R.string.pip_size_larger), "preview-larger") { onScale(scale * 1.2f) }
        ZoomButton("−", stringResource(R.string.pip_size_smaller), "preview-smaller") { onScale(scale / 1.2f) }
        ZoomButton("↺", stringResource(R.string.pip_size_reset), "preview-reset") { onScale(1f) }
    }
}
