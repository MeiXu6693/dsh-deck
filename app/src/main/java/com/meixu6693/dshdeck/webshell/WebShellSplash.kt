package com.meixu6693.dshdeck.webshell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.theme.DeckSpace
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/** 启动页的三种状态：正在起、宿主就绪等页面首帧、失败。 */
internal sealed interface SplashState {
    data object Starting : SplashState

    /** 宿主已就绪，WebView 正在画第一帧；进度条收尾，页面一出来就撤。 */
    data object Opening : SplashState

    data class Failed(val title: String, val detail: String, val hint: String) : SplashState
}

/** 启动页至少显示多久，避免一闪而过。 */
internal class SplashGate(private val minVisibleMs: Long = 400L) {
    private var shownAtMs: Long? = null

    fun markShown(nowMs: Long, hostReady: Boolean = false) {
        if (!hostReady && shownAtMs == null) shownAtMs = nowMs
    }

    /** 首帧到了、且已经显示够久，才可以撤；否则等下一轮。 */
    fun canHide(nowMs: Long): Boolean {
        val shown = shownAtMs ?: return true
        return nowMs - shown >= minVisibleMs
    }
}

/**
 * 启动阶段到进度条的映射。
 *
 * 三段对应 [WebShellHost.Stage]：运行环境 0→18%、DSH host 18→50%、访问地址 50→92%，
 * 探测通过后由界面收到 100%。[ceiling] 是爬升上限：界面在没有真实进度时慢慢逼近它，
 * 看起来一直在动，又不会提前到 100%。
 */
internal object StartupProgress {
    private const val RUNTIME_END = 0.18f
    private const val HOST_END = 0.50f
    private const val ENDPOINT_END = 0.92f

    fun global(stage: WebShellHost.Stage, local: Float): Float {
        val fraction = local.coerceIn(0f, 1f)
        return when (stage) {
            WebShellHost.Stage.Runtime -> RUNTIME_END * fraction
            WebShellHost.Stage.Host -> RUNTIME_END + (HOST_END - RUNTIME_END) * fraction
            WebShellHost.Stage.Endpoint -> HOST_END + (ENDPOINT_END - HOST_END) * fraction
        }
    }

    fun ceiling(stage: WebShellHost.Stage): Float = when (stage) {
        WebShellHost.Stage.Runtime -> RUNTIME_END - 0.01f
        WebShellHost.Stage.Host -> HOST_END - 0.01f
        WebShellHost.Stage.Endpoint -> ENDPOINT_END - 0.01f
    }
}

/** 鲸鱼按 16:9 放，和雪碧图一格的比例一致。 */
private const val WHALE_RATIO = 16f / 9f

/**
 * 启动页：上面一只会跳的像素鲸鱼，下面一条跟着真实阶段走的进度条。
 *
 * 颜色一律从 [DeckTheme] 取，所以设置里选深色、或系统是深色时自动跟着变：
 * 背景是 colors.bg，鲸鱼用 colors.ink2 加透明度，进度条用 colors.accent。
 */
@Composable
internal fun WebShellSplash(
    state: SplashState,
    starting: HostState.Starting?,
    onDefaults: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onRepair: () -> Unit,
) {
    val colors = DeckTheme.colors
    val reduceMotion = DeckTheme.reduceMotion
    val stage = starting?.stage ?: WebShellHost.Stage.Runtime
    val progress = starting?.progress ?: 0f
    val shown = splashProgress(stage, progress, state)
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.bg)
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = DeckSpace.S24, vertical = DeckSpace.S24),
    ) {
        when (state) {
            is SplashState.Failed -> SplashFailure(state, onRetry, onClose, onRepair, Modifier.align(Alignment.CenterStart))
            else -> Column(Modifier.fillMaxWidth().align(Alignment.Center)) {
                PixelWhale(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        // 平板上铺满整屏会大得离谱，鲸鱼最多 560dp 宽。
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .aspectRatio(WHALE_RATIO)
                        // 网页版是 opacity .18 + 灰阶；深色底上同样透明度会偏淡，抬一点。
                        .graphicsLayer { alpha = if (colors.isDark) 0.85f else 0.8f },
                    color = colors.ink,
                    reduceMotion = reduceMotion,
                )
                Spacer(Modifier.height(DeckSpace.S16))
                Text(
                    text = when {
                        starting?.slow == true -> "启动用时较长，就绪后将自动进入…"
                        starting?.rescue == true -> "正在使用默认配置启动 DSH…"
                        else -> stageLabel(stage, state)
                    },
                    style = DeckType.Caption,
                    color = colors.ink2,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                Spacer(Modifier.height(DeckSpace.S12))
                SplashProgressBar(shown, colors.accent, colors.fill)
                if (starting?.slow == true) {
                    Row(Modifier.align(Alignment.CenterHorizontally)) {
                        if (!starting.rescue) {
                            TextButton(onClick = onDefaults) { Text("使用默认配置启动") }
                        } else {
                            TextButton(onClick = onRetry) { Text("重试原配置") }
                        }
                    }
                } else if (stage == WebShellHost.Stage.Runtime && starting?.rescue == false) {
                    Spacer(Modifier.height(DeckSpace.S8))
                    Text(
                        text = "第一次启动要解运行环境，可能要等几十秒。",
                        style = DeckType.Hint,
                        color = colors.ink3,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }
            }
        }
    }
}

@Composable
private fun SplashFailure(
    state: SplashState.Failed,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onRepair: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DeckTheme.colors
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(state.title, style = DeckType.Title, color = colors.ink)
        Spacer(Modifier.height(DeckSpace.S12))
        Row {
            TextButton(onClick = onRetry) { Text("重试") }
            TextButton(onClick = onRepair) { Text("修复配置") }
            TextButton(onClick = onClose) { Text("关闭") }
        }
        Text(state.detail, style = DeckType.Body, color = colors.ink2)
        Spacer(Modifier.height(DeckSpace.S8))
        Text(state.hint, style = DeckType.Hint, color = colors.ink3)
        Spacer(Modifier.height(DeckSpace.S24))

    }
}

/** 进度条：圆角细条，宽度就是进度；没有真实进度时靠 [splashProgress] 的爬升保持动感。 */
@Composable
private fun SplashProgressBar(progress: Float, color: Color, track: Color) {
    val fraction = progress.coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxWidth().height(3.dp)) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(color = track, cornerRadius = radius)
        if (fraction > 0f) {
            drawRoundRect(
                color = color,
                size = Size(size.width * fraction, size.height),
                cornerRadius = radius,
            )
        }
    }
}

/** 真实进度直接跳；没有真实进度的空档用 16 秒线性爬升逼近本段上限，不会停住。 */
@Composable
private fun splashProgress(stage: WebShellHost.Stage, progress: Float, state: SplashState): Float {
    val creep = remember { Animatable(0f) }
    LaunchedEffect(stage, state, progress) {
        val base = maxOf(creep.value, progress.coerceIn(0f, 1f))
        val target = when {
            state is SplashState.Failed -> base
            state is SplashState.Opening -> 0.99f
            else -> maxOf(StartupProgress.ceiling(stage), base)
        }
        creep.snapTo(base)
        if (target > base) {
            creep.animateTo(
                targetValue = target,
                animationSpec = tween(
                    durationMillis = if (state is SplashState.Opening) 1_200 else 16_000,
                    easing = LinearEasing,
                ),
            )
        }
    }
    return maxOf(creep.value, progress.coerceIn(0f, 1f)).coerceIn(0f, 0.995f)
}

private fun stageLabel(stage: WebShellHost.Stage, state: SplashState): String = when (state) {
    SplashState.Opening -> "页面就要出来了…"
    else -> when (stage) {
        WebShellHost.Stage.Runtime -> "正在准备运行环境…"
        WebShellHost.Stage.Host -> "正在启动 DSH 服务…"
        WebShellHost.Stage.Endpoint -> "正在等待 DSH Web 就绪…"
    }
}