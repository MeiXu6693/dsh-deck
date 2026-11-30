package com.meixu6693.dshdeck.setup.ui

import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.ApprovedHarnessRelease
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.Hairline
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.theme.DeckRadius
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首启的一页:选更新通道 → 下载运行环境(带进度);下载的同时把会话级权限(悬浮窗/无障碍/无线调试)配好。
 * 运行环境就绪、三项权限也齐了才自动进 DSH;缺权限时给「进入 DSH」按钮,不拦着。麦克风、相机等不在这一页。
 */
@Composable
fun ChannelSetupScreen(onEnter: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val setup = remember(context) { ChannelSetup(context) }
    val scope = rememberCoroutineScope()
    val state = remember { MutableStateFlow(SetupState(setup.channel)) }
    val current by state.collectAsState()
    val permissions = rememberSetupPermissions()
    var job by remember { mutableStateOf<Job?>(null) }
    var entered by remember { mutableStateOf(false) }
    val busy = current.stage == SetupStage.Checking || current.stage == SetupStage.Downloading ||
        current.stage == SetupStage.Installing

    fun enter() {
        if (entered) return
        entered = true
        setup.markCompleted()
        onEnter()
    }

    fun start(picked: HarnessChannel) {
        if (busy || current.stage == SetupStage.Ready) return
        setup.choose(picked)
        job?.cancel()
        state.value = SetupState(picked, SetupStage.Checking)
        job = scope.launch {
            when (val plan = withContext(Dispatchers.IO) { setup.plan() }) {
                ChannelSetup.Plan.Ready -> state.value = SetupState(picked, SetupStage.Ready)

                ChannelSetup.Plan.NoRelease -> state.value = SetupState(
                    picked, SetupStage.Problem, error = R.string.channel_setup_no_release, retryable = true,
                )

                ChannelSetup.Plan.Unreachable -> state.value = SetupState(
                    picked, SetupStage.Problem, error = R.string.channel_setup_unreachable, retryable = true,
                )

                is ChannelSetup.Plan.Install -> {
                    val release = plan.release
                    state.value = SetupState(picked, SetupStage.Downloading, release = release, total = release.bundleBytes)
                    try {
                        setup.install(release) { received, total ->
                            val snapshot = state.value
                            if (snapshot.stage == SetupStage.Downloading) {
                                state.value = snapshot.copy(received = received, total = total)
                            }
                        }
                        state.value = SetupState(
                            picked, SetupStage.Installing, release = release,
                            received = release.bundleBytes, total = release.bundleBytes,
                        )
                        delay(INSTALL_PAUSE_MS)
                        state.value = SetupState(picked, SetupStage.Ready, release = release)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        state.value = SetupState(
                            picked, SetupStage.Problem, error = R.string.channel_setup_download_failed, retryable = true,
                        )
                    }
                }
            }
        }
    }

    // 运行环境就绪 + 三项会话权限齐了才自动进;权限没配完就停在页面上,用户也能直接进。
    LaunchedEffect(current.stage, permissions.coreGranted) {
        if (current.stage == SetupStage.Ready && permissions.coreGranted) {
            delay(READY_PAUSE_MS)
            enter()
        }
    }

    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 32.dp, start = 8.dp, end = 8.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        painterResource(R.drawable.deck_launcher_art), null,
                        Modifier.size(68.dp).shadow(14.dp, LogoShape, clip = false).clip(LogoShape),
                        contentScale = ContentScale.Crop,
                    )
                    Text(
                        tr(R.string.channel_setup_title), Modifier.padding(top = 16.dp),
                        style = DeckType.LargeTitle, color = DeckTheme.colors.ink, textAlign = TextAlign.Center,
                    )
                    Text(
                        tr(R.string.channel_setup_lead), Modifier.padding(top = 8.dp),
                        style = DeckType.Value, color = DeckTheme.colors.ink2, textAlign = TextAlign.Center,
                    )
                }
                GroupCard(Modifier.padding(top = 20.dp)) {
                    ChannelOption(
                        title = tr(R.string.channel_setup_latest),
                        subtitle = tr(R.string.channel_setup_latest_help),
                        badge = tr(R.string.channel_setup_recommended),
                        selected = current.channel == HarnessChannel.Latest,
                        enabled = !busy,
                        first = true,
                        tag = "channel-setup-latest",
                        onClick = { start(HarnessChannel.Latest) },
                    )
                    ChannelOption(
                        title = tr(R.string.channel_setup_alpha),
                        subtitle = tr(R.string.channel_setup_alpha_help),
                        badge = null,
                        selected = current.channel == HarnessChannel.Alpha,
                        enabled = !busy,
                        first = false,
                        tag = "channel-setup-alpha",
                        onClick = { start(HarnessChannel.Alpha) },
                    )
                }
                if (current.stage != SetupStage.Choosing) {
                    ProgressCard(current, Modifier.padding(top = 16.dp))
                } else {
                    FooterNote(tr(R.string.channel_setup_pick_hint), Modifier.padding(top = 12.dp))
                }
                SetupPermissionsCard(permissions, Modifier.padding(top = 20.dp))
            }
            when {
                current.stage == SetupStage.Problem && current.retryable -> DeckButton(
                    tr(R.string.channel_setup_retry),
                    { start(current.channel) },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("channel-setup-retry"),
                )

                current.stage == SetupStage.Ready -> DeckButton(
                    tr(R.string.channel_setup_enter),
                    { enter() },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("channel-setup-enter"),
                )
            }
        }
    }
}

private enum class SetupStage { Choosing, Checking, Downloading, Installing, Ready, Problem }

private data class SetupState(
    val channel: HarnessChannel,
    val stage: SetupStage = SetupStage.Choosing,
    val release: ApprovedHarnessRelease? = null,
    val received: Long = 0L,
    val total: Long = 0L,
    val error: Int? = null,
    val retryable: Boolean = false,
)

@Composable
private fun ChannelOption(
    title: String,
    subtitle: String,
    badge: String?,
    selected: Boolean,
    enabled: Boolean,
    first: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = DeckTheme.colors
    Column {
        if (!first) Hairline(start = 0.dp)
        Row(
            Modifier.fillMaxWidth().testTag(tag)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(20.dp)
                    .border(1.5.dp, if (selected) c.accent else c.hair, CircleShape)
                    .padding(3.5.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Box(Modifier.fillMaxSize().clip(CircleShape).background(c.accent))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = DeckType.BodyStrong, color = c.ink)
                    if (badge != null) Text(
                        badge,
                        Modifier.clip(RoundedCornerShape(50)).background(c.accent.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        style = DeckType.Hint, color = c.accent,
                    )
                }
                Text(subtitle, Modifier.padding(top = 3.dp), style = DeckType.Caption, color = c.ink2)
            }
        }
    }
}

/** 检查 / 下载 / 安装三个阶段的状态和进度。 */
@Composable
private fun ProgressCard(state: SetupState, modifier: Modifier = Modifier) {
    val c = DeckTheme.colors
    val context = LocalContext.current.applicationContext
    val fraction = if (state.total > 0L) (state.received.toFloat() / state.total).coerceIn(0f, 1f) else 0f
    val title = when (state.stage) {
        SetupStage.Checking -> tr(R.string.channel_setup_checking, state.channel.tag)
        SetupStage.Downloading -> tr(R.string.channel_setup_downloading)
        SetupStage.Installing -> tr(R.string.channel_setup_installing)
        SetupStage.Ready -> tr(R.string.channel_setup_ready)
        SetupStage.Problem -> tr(R.string.channel_setup_failed)
        SetupStage.Choosing -> ""
    }
    val detail = when (state.stage) {
        SetupStage.Downloading -> tr(
            R.string.channel_setup_progress,
            (fraction * 100).toInt(),
            Formatter.formatShortFileSize(context, state.received),
            Formatter.formatShortFileSize(context, state.total),
        )
        SetupStage.Ready -> state.release?.let { tr(R.string.channel_setup_ready_help, it.runtimeVersion) }
        SetupStage.Problem -> state.error?.let { tr(it) }
        else -> null
    }
    GroupCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, style = DeckType.Value.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
            if (state.stage == SetupStage.Checking || state.stage == SetupStage.Installing) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    color = c.accent, trackColor = c.fill,
                )
            } else if (state.stage == SetupStage.Downloading) {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp).height(6.dp).clip(CircleShape).background(c.fill),
                ) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(CircleShape).background(c.accent))
                }
            }
            detail?.let { Text(it, Modifier.padding(top = 8.dp), style = DeckType.Caption, color = c.ink2) }
        }
    }
}

private val LogoShape = RoundedCornerShape(DeckRadius.Bubble)

private const val INSTALL_PAUSE_MS = 600L
private const val READY_PAUSE_MS = 300L
