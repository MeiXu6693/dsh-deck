package com.meixu6693.dshdeck.capsule

import com.meixu6693.dshdeck.webshell.PhonePreviewPopup
import com.meixu6693.dshdeck.webshell.PreviewVoice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.TransformOrigin
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.task.ConfirmationNotifier
import com.meixu6693.dshdeck.task.TaskService
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import kotlinx.coroutines.delay

// 胶囊:卡片、语音面板与胶囊本体的界面
/** 卡片窗口里:展开时是卡片,收起时窗口先显式隐藏、内容随后清空。标题栏的电源按钮点过时换成退出的确认。
 * 非标准档时整张卡换 [Density.zoomed] 的密度渲染:宽、字、间距等比缩放;高度上限仍按真实屏幕高换算(在 Provider 里 toDp)。 */
@Composable
internal fun CapsuleController.CardOverlay() {
    val c = card ?: return
    DeckTheme(reduceMotion = animationsOff(context)) {
        val scale = last?.cardScale ?: CapsuleCardScale.DEFAULT
        CompositionLocalProvider(
            LocalDensity provides LocalDensity.current.zoomed(scale.factor),
            LocalCapsuleCardScale provides scale,
        ) {
            val height = if (cardHeight > 0) with(LocalDensity.current) { cardHeight.toDp() } else Dp.Unspecified
            OverlayMotion(open = !closing, origin = ::cardOrigin, onClosed = ::closed, onOpened = {
                cardOut = true
                syncWindowVisibility()
            }) {
                CapsuleCard(
                    c, preview, zoomed, actions, { elapsed(it) }, input = inputUi, thread = thread, height = height, onHandle = ::onHandle,
                    queuedCount = CapsuleCards.conversationOf(c)?.let { id ->
                        followUps.count { it.conversationId == id && !it.claimed && it.source == com.meixu6693.dshdeck.task.QueuedSource.Explicit }
                    } ?: 0,
                    onQueued = { CapsuleCards.conversationOf(c)?.let(::open) },
                )
            }
        }
    }
}

/** 边上那个窗口里:一颗、胶囊或那一条;卡片出来后是空的,卡片往回缩时一颗同时从边上冒出来。胶囊上闪着一句时显示那句。 */
@Composable
internal fun CapsuleController.CapsuleOverlay() {
    val shown = view ?: return
    if (card != null && cardOut && !closing) return
    val waiting by WebPhoneTurns.awaitingHandoff.collectAsState()
    val voiceLabel = PreviewVoice.label.takeIf { PreviewVoice.fromCapsule }
    val v = when {
        voiceLabel != null -> shown.copy(text = voiceLabel, detail = null, count = 0, needCount = 0, pill = true)
        waiting != null && (shown.kind == CapsuleKind.Idle || shown.kind == CapsuleKind.Running) ->
            shown.copy(kind = CapsuleKind.NeedTakeover)
        shown.kind == CapsuleKind.Idle && PhonePreviewPopup.awaitingTakeover -> shown.copy(kind = CapsuleKind.NeedTakeover)
        shown.kind == CapsuleKind.Idle && PhonePreviewPopup.showRunningMark -> shown.copy(kind = CapsuleKind.Running)
        else -> shown
    }
    // A handoff can become visible in Compose before the combined task snapshot arrives.
    if (edgeHidden && !WebApprovals.waiting && waiting == null && !PhonePreviewPopup.awaitingTakeover &&
        CapsuleEdge.eligible(v.kind, v.pill, v.needCount)
    ) {
        DeckTheme(reduceMotion = animationsOff(context)) {
            CapsuleEdgeContent(dock.side, alpha, v) {
                resetTaps()
                wake()
                place()
            }
        }
        return
    }
    val recording = PreviewVoice.fromCapsule && PreviewVoice.recording
    DeckTheme(reduceMotion = animationsOff(context)) {
        OverlayMotion(open = true, origin = { TransformOrigin(if (dock.side == DockSide.Right) 1f else 0f, 0.5f) }, onClosed = {}) {
            CapsuleContent(
                v,
                onTap = ::tapCapsule,
                onSendScreen = ::previewScreen,
                flash = flash,
                onStop = { v.runKey?.let { TaskService.cancel(context, it) } },
                onHandBack = { v.runKey?.let { TaskService.handBack(context, runKey = it) } },
                side = dock.side,
                onSwapSide = if (v.kind == CapsuleKind.HandedOver) null else ::swapSide,
                alpha = alpha,
                holding = recording,
                onTalk = if (canTalk()) ::toggleTalk else null,
                talkLabel = tr(R.string.capsule_voice_talk),
            )
        }
    }
}

/** 用时,每秒更新;不显示用时时为 null。 */
@Composable
internal fun CapsuleController.elapsed(startedAt: Long?): String? {
    if (startedAt == null) return null
    val now by produceState(System.currentTimeMillis(), startedAt) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    return CapsuleModel.clock(now - startedAt)
}

internal fun CapsuleController.appLabel(pkg: String): String = appLabels.getOrPut(pkg) { ConfirmationNotifier.appLabel(context, pkg) }

internal fun CapsuleController.reasonLabel(reason: String): String? = when (reason) {
    "captcha" -> R.string.takeover_reason_captcha
    "login" -> R.string.takeover_reason_login
    "access_blocked" -> R.string.takeover_reason_access_blocked
    "payment" -> R.string.takeover_reason_payment
    // 「需要你决定」接在「需要你：」后面重复了,用模型写的话
    else -> null
}?.let(context::getString)
