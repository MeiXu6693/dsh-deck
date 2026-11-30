package com.meixu6693.dshdeck.webshell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckMotion
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckSize
import com.meixu6693.dshdeck.ui.theme.DeckSpace
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/**
 * 原生快捷面板的四个固定入口。只描述入口本身,不进任何旧的对话 / 任务 / 设置页面;
 * 点哪一项由调用方的 [QuickPanel] onSelect 决定。
 */
enum class QuickPanelAction(
    val title: String,
    val hint: String,
    val icon: ImageVector,
) {
    ScheduledTasks("定时任务", "查看定时任务和提醒", DeckIcons.Clock),
    Running("运行中", "正在运行的任务", DeckIcons.Refresh),
    Notifications("通知", "最近的通知", DeckIcons.Message),
    Settings("Deck 设置", "打开 Deck 的应用设置", DeckIcons.Gear),
}

/** 手势面板的进场 / 退场动画:220ms;系统关了动画时直接到位。 */
internal fun <T> edgeMotion(reduceMotion: Boolean): FiniteAnimationSpec<T> =
    if (reduceMotion) snap() else tween(DeckMotion.PAGE_MS, easing = DeckMotion.Decelerate)

/**
 * 右边缘左滑后升起的原生底部 sheet,样式跟 Deck 主题走。
 *
 * 显示 / 隐藏由外部状态驱动:进入时从底部滑上来,退场时滑回去;
 * 点遮罩、点右上角关闭或按返回键都会走 [onDismiss]。
 */
@Composable
fun QuickPanel(
    visible: Boolean,
    onDismiss: () -> Unit,
    onSelect: (QuickPanelAction) -> Unit,
    modifier: Modifier = Modifier,
    highlighted: QuickPanelAction? = null,
) {
    val reduceMotion = DeckTheme.reduceMotion
    // 用过渡状态保证第一次显示也从底部滑上来(直接 visible = true 会跳过进场动画)。
    val shown = remember { MutableTransitionState(false) }
    LaunchedEffect(visible) { shown.targetState = visible }
    Box(modifier.fillMaxSize()) {
        val scrimAlpha by animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = edgeMotion(reduceMotion),
            label = "deck-quick-panel-scrim",
        )
        if (scrimAlpha > 0f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.32f * scrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onDismiss() },
            )
        }
        AnimatedVisibility(
            visibleState = shown,
            enter = slideInVertically(animationSpec = edgeMotion(reduceMotion)) { it } + fadeIn(edgeMotion(reduceMotion)),
            exit = slideOutVertically(animationSpec = edgeMotion(reduceMotion)) { it } + fadeOut(edgeMotion(reduceMotion)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            QuickPanelSheet(highlighted = highlighted, onSelect = onSelect, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun QuickPanelSheet(
    highlighted: QuickPanelAction?,
    onSelect: (QuickPanelAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = DeckTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("deck-quick-panel")
            .clip(DeckShapes.SheetTop)
            .background(c.surface)
            .navigationBarsPadding()
            .padding(bottom = DeckSpace.S8),
    ) {
        Box(
            Modifier.fillMaxWidth().padding(top = DeckSpace.S8),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(c.hair))
        }
        Row(
            Modifier.fillMaxWidth().padding(start = DeckSpace.S16, end = DeckSpace.S8, top = DeckSpace.S8, bottom = DeckSpace.S4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("快捷面板", style = DeckType.Title, color = c.ink)
                Text("原生快捷入口", style = DeckType.Hint, color = c.ink3)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.testTag("deck-quick-panel-close")) {
                Icon(
                    DeckIcons.Close,
                    contentDescription = "关闭快捷面板",
                    tint = c.ink2,
                    modifier = Modifier.size(DeckSize.SmallIcon),
                )
            }
        }
        QuickPanelAction.values().forEachIndexed { index, action ->
            if (index > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DeckSpace.S16)
                        .height(1.dp)
                        .background(c.hair),
                )
            }
            QuickPanelRow(action = action, highlighted = highlighted == action) { onSelect(action) }
        }
        Spacer(Modifier.height(DeckSpace.S4))
    }
}

@Composable
private fun QuickPanelRow(
    action: QuickPanelAction,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val c = DeckTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("deck-quick-panel-" + action.name)
            .heightIn(min = 60.dp)
            .background(if (highlighted) c.accentSoft else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = DeckSpace.S16, vertical = DeckSpace.S8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(DeckSize.Tile).clip(DeckShapes.Tile).background(c.neutralSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                action.icon,
                contentDescription = null,
                tint = if (highlighted) c.accent else c.ink2,
                modifier = Modifier.size(DeckSize.TileIcon),
            )
        }
        Spacer(Modifier.width(DeckSpace.S12))
        Column(Modifier.weight(1f)) {
            Text(
                action.title,
                style = DeckType.BodyStrong,
                color = if (highlighted) c.accent else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                action.hint,
                style = DeckType.Hint,
                color = c.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            DeckIcons.Chevron,
            contentDescription = null,
            tint = c.ink3,
            modifier = Modifier.size(DeckSize.SmallIcon),
        )
    }
}
