package com.meixu6693.dshdeck.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.theme.DeckTheme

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

/** The DSH mark on a compact, high-contrast surface for floating controls. */
@Composable
internal fun DeckFloatingMark(size: Dp, modifier: Modifier = Modifier) {
    val dark = DeckTheme.colors.isDark
    Box(
        modifier.size(size).background(if (dark) Color.Black else Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.dsh_brand_mark), contentDescription = null,
            modifier = Modifier.size(size * 0.88f),
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.tint(if (dark) Color.White else Color.Black),
        )
    }
}
