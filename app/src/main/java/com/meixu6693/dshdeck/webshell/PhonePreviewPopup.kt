package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayArea
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayDrag
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayHold
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayHost
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayPlacement
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.display.PipInput
import com.meixu6693.dshdeck.capsule.CapsuleController
import com.meixu6693.dshdeck.capsule.CapsuleDock
import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide
import com.meixu6693.dshdeck.capsule.OverlayMotion
import com.meixu6693.dshdeck.core.harness.UserTakeover
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * 手机预览悬浮窗:小窗实时跟着 agent 操作的画面,点一下展开成大窗,第一次点画面内部才把手机交给用户。
 *
 * 窗口借无障碍服务画(和薄荷胶囊同一套 [OverlayHost]),不占「显示在其他应用上层」权限,MIUI 后台也拦不住。
 * 位置、贴角、拖动全部走胶囊的纯函数([CapsuleDocking]、[PopupDocking]);展开/收起效果直接复用 [OverlayMotion]。
 * 接管期间 [UserTakeover] 挂着 agent 的手机调用;收回、隐藏或画面消失时一律交还。
 *
 * 对 agent 完全不可见:不加工具、不写运行记录;观察/截屏前用 [hiddenWhile] 先把浮层藏起来。
 */
object PhonePreviewPopup {
    private const val TAG = "DeckPhonePreview"
    private const val LONG_PRESS_HIDE_MS = 800L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 整屏播放页顶掉悬浮窗时置上,不再画。 */
    @Volatile var suppressed = false

    // 界面状态:Compose 直接读,改了就重组。
    private var frame by mutableStateOf<Bitmap?>(null)
    private var needsYou by mutableStateOf(false)
    private var done by mutableStateOf(false)
    private var expanded by mutableStateOf(false)
    private var takingOver by mutableStateOf(false)
    private var panelOpen by mutableStateOf(false)

    private var appContext: Context? = null
    private var host: OverlayHost? = null
    private var bubble: OverlayWindow? = null
    private var panel: OverlayWindow? = null
    private var pipInput: PipInput? = null
    private var dock: CapsuleDock = CapsuleDock()
    private var bubbleX = 0
    private var bubbleY = 0
    private var dragFromX = 0
    private var dragFromY = 0
    private var lastArea: OverlayArea? = null
    private var warnedUnavailable = false

    /** 画面来了:小窗不在就建,在就只换图。 */
    fun show(context: Context, bitmap: Bitmap, needsYou: Boolean, done: Boolean, pipInput: PipInput?) {
        if (suppressed) return
        val app = context.applicationContext
        main.post { render(app, bitmap, needsYou, done, pipInput) }
    }

    /** 收掉浮层并把手机交还。 */
    fun hide() {
        main.post {
            Log.i(TAG, "overlay hide")
            closeWindows()
        }
    }

    /**
     * 藏起来做 [block](agent 观察/截屏时用),做完再放回。
     * 浮层不在时直接执行;恢复时按展开状态决定露出哪个窗口。
     */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        if (bubble == null && panel == null) return block()
        withContext(Dispatchers.Main.immediate) {
            bubble?.setVisible(false)
            panel?.setVisible(false)
            repeat(2) { awaitFrame() }
        }
        return try {
            block()
        } finally {
            withContext(Dispatchers.Main.immediate) {
                if (!suppressed && (bubble != null || panel != null)) {
                    panel?.setVisible(expanded)
                    bubble?.setVisible(!expanded)
                }
            }
        }
    }

    private fun render(context: Context, bitmap: Bitmap, needs: Boolean, finished: Boolean, input: PipInput?) {
        if (suppressed) return
        appContext = context
        frame = bitmap
        needsYou = needs
        done = finished
        pipInput = input
        val created = ensureBubble(context)
        val area = host?.area()
        // 新建时摆一次;转屏、折叠改了可用区域时也重摆(位置按记下的角还原)。
        if (created || area != lastArea) {
            lastArea = area
            placeBubble(context)
        }
    }

    /** 小窗没有就建一个;无障碍服务换了(重连)也算没有。[true] 表示这次新建了。 */
    private fun ensureBubble(context: Context): Boolean {
        val service = ScreenAccessibility.instance.value
        if (service == null) {
            if (!warnedUnavailable) {
                warnedUnavailable = true
                Log.i(TAG, "accessibility_unavailable")
            }
            return false
        }
        val overlays = service.overlays()
        if (bubble?.isOpen == true && host === overlays) return false
        closeWindows()
        host = overlays
        warnedUnavailable = false
        dock = FeatureFlags.get(context).phonePreviewDock()
        val content = context
        bubble = overlays.open(OverlayPlacement(Gravity.TOP or Gravity.LEFT, 0, 0)) {
            DeckTheme(reduceMotion = animationsOff(content)) { Bubble() }
        } ?: return false
        bubble?.draggable(drag)
        bubble?.holdable(hold, LONG_PRESS_HIDE_MS)
        bubble?.onResize { placeBubble(context) }
        return true
    }

    private fun placeBubble(context: Context) {
        val window = bubble ?: return
        val area = host?.area() ?: return
        val size = bubbleSize(context)
        val dockArea = dockArea(area, context)
        val x = PopupDocking.dockX(dock, dockArea, size.width)
        val y = PopupDocking.dockY(dock, dockArea, size.height)
        bubbleX = x
        bubbleY = y
        window.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, x, y))
        window.setVisible(!expanded)
    }

    /** 展开:面板铺满整屏,里面按最近的位置摆画面;小窗先藏起来。 */
    private fun expand() {
        val context = appContext ?: return
        val overlays = host ?: return
        if (expanded) return
        expanded = true
        takingOver = false
        panel?.close()
        // 先立起来再建窗口:首帧就按「展开」摆,不会被当成刚收起。
        panelOpen = true
        panel = overlays.open(OverlayPlacement(Gravity.TOP or Gravity.LEFT, 0, 0)) {
            DeckTheme(reduceMotion = animationsOff(context)) { Panel() }
        }
        panel?.setFullScreen(true)
        bubble?.setVisible(false)
    }

    /** 收起:先让面板缩回去,收尾在 [panelClosed]。 */
    private fun collapse() {
        if (!expanded || !panelOpen) return
        panelOpen = false
    }

    /** 面板收完了:关窗、交还手机、把小窗放回来。 */
    private fun panelClosed() {
        panel?.close()
        panel = null
        expanded = false
        takingOver = false
        UserTakeover.end()
        bubble?.setVisible(!suppressed)
    }

    private fun closeWindows() {
        takingOver = false
        UserTakeover.end()
        panelOpen = false
        expanded = false
        panel?.close()
        panel = null
        bubble?.close()
        bubble = null
        host = null
        lastArea = null
    }

    /** 松手贴到最近的角,再把窗口滑过去。 */
    private fun releaseBubble(context: Context) {
        val area = host?.area() ?: return
        val a = dockArea(area, context)
        val size = bubbleSize(context)
        val next = PopupDocking.snap(bubbleX, bubbleY, size.width, size.height, a)
        dock = next
        FeatureFlags.get(context).setPhonePreviewDock(next)
        val toX = PopupDocking.dockX(next, a, size.width)
        val toY = PopupDocking.dockY(next, a, size.height)
        if (animationsOff(context) || (toX == bubbleX && toY == bubbleY)) {
            bubbleX = toX
            bubbleY = toY
            bubble?.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, toX, toY))
            return
        }
        // 照薄荷胶囊的贴边动画:整窗平移,时长同一份。
        val fromX = bubbleX
        val fromY = bubbleY
        android.animation.ValueAnimator.ofFloat(0f, 1f).setDuration(CapsuleController.SNAP_MS).apply {
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                val x = (fromX + (toX - fromX) * t).roundToInt()
                val y = (fromY + (toY - fromY) * t).roundToInt()
                bubbleX = x
                bubbleY = y
                bubble?.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, x, y))
            }
            start()
        }
    }

    private fun bubbleSize(context: Context): PopupSize {
        val bitmap = frame
        val density = context.resources.displayMetrics.density
        return PopupSizing.small(bitmap?.width ?: 1, bitmap?.height ?: 1, density)
    }

    private fun dockArea(area: OverlayArea, context: Context): DockArea {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        return DockArea.of(area, margin = dp(CapsuleController.EDGE_MARGIN_DP), gap = dp(CapsuleController.TOP_GAP_DP), room = 0)
    }

    /** 第一下点/滑:进入接管,并把 agent 的手机调用挂起。 */
    private fun beginTakeover() {
        takingOver = true
        UserTakeover.begin()
    }

    private fun tapPreview(fx: Float, fy: Float) {
        if (!takingOver) {
            beginTakeover()
            return
        }
        val input = pipInput ?: return
        scope.launch { runCatching { input.tap(fx, fy) } }
    }

    private fun swipePreview(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long) {
        val input = pipInput ?: return
        scope.launch { runCatching { input.swipe(listOf(fromX to fromY, toX to toY), durationMs) } }
    }

    private suspend fun awaitFrame() = suspendCancellableCoroutine<Unit> { continuation ->
        Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(Unit) }
    }

    private val drag = object : OverlayDrag {
        override fun start() {
            dragFromX = bubbleX
            dragFromY = bubbleY
        }

        override fun move(dx: Float, dy: Float) {
            val context = appContext ?: return
            val area = host?.area() ?: return
            val a = dockArea(area, context)
            val size = bubbleSize(context)
            bubbleX = PopupDocking.dragX(dragFromX + dx.roundToInt(), a, size.width)
            bubbleY = PopupDocking.dragY(dragFromY + dy.roundToInt(), a, size.height)
            bubble?.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, bubbleX, bubbleY))
        }

        override fun end(dx: Float, dy: Float) {
            val context = appContext ?: return
            releaseBubble(context)
        }
    }

    private val hold = object : OverlayHold {
        override fun start(rawX: Float, rawY: Float) = Unit
        override fun move(rawX: Float, rawY: Float) = Unit
        override fun end(rawX: Float, rawY: Float) { hide() }
        override fun cancel() = Unit
    }

    // 界面

    @Composable
    private fun Bubble() {
        val bitmap = frame ?: return
        val context = LocalContext.current
        val density = context.resources.displayMetrics.density
        val size = PopupSizing.small(bitmap.width, bitmap.height, density)
        val shape = RoundedCornerShape(18.dp)
        val ring = when {
            needsYou -> Color(0xFFFF9F0A)
            done -> Color(0x00000000)
            else -> Color(0xFF34C759)
        }
        Box(
            Modifier
                .size(size.width.dp, size.height.dp)
                .alpha(if (done) 0.85f else 1f)
                .clip(shape)
                .background(Color(0xCC101010))
                .then(if (ring.alpha > 0f) Modifier.border(2.dp, ring, shape) else Modifier)
                .clickable { expand() },
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(3.dp),
            )
        }
    }

    @Composable
    private fun Panel() {
        val bitmap = frame ?: return
        val context = LocalContext.current
        // 转屏、折叠时跟着重算。
        LocalConfiguration.current
        val area = host?.area() ?: return
        val density = context.resources.displayMetrics.density
        val size = PopupSizing.expanded(
            bitmap.width, bitmap.height, area.width, area.height, density,
            area.insetLeft, area.insetTop, area.insetRight, area.insetBottom,
        )
        val a = dockArea(area, context)
        val x = ((area.width - size.width) / 2).coerceAtLeast(a.left)
        val y = CapsuleDocking.fitY((a.top + a.bottom - size.height) / 2, a, size.height)
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { collapse() } }) {
            Box(Modifier.offset { IntOffset(x, y) }.size(size.width.dp, size.height.dp)) {
                OverlayMotion(
                    open = panelOpen,
                    origin = { TransformOrigin(0.5f, 0.5f) },
                    onClosed = { panelClosed() },
                ) {
                    PreviewCard(bitmap, size, context.getString(R.string.preview_takeover))
                }
            }
        }
    }

    @Composable
    private fun PreviewCard(bitmap: Bitmap, size: PopupSize, takeoverLabel: String) {
        val width = size.width.coerceAtLeast(1).toFloat()
        val height = size.height.coerceAtLeast(1).toFloat()
        val shape = RoundedCornerShape(18.dp)
        var dragStart by remember { mutableStateOf(Offset.Zero) }
        var dragAt by remember { mutableStateOf(Offset.Zero) }
        var dragFrom by remember { mutableStateOf(0L) }
        // 进入接管的第一下(点或滑)只交权,不落到 App 上。
        var swallowDrag by remember { mutableStateOf(false) }
        val ring = if (takingOver) Color(0xFFFF9F0A) else Color(0xFF34C759)
        Box(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(Color(0xCC101010))
                .border(if (takingOver) 3.dp else 2.dp, ring, shape)
                .pointerInput(Unit) {
                    detectTapGestures { at -> tapPreview(at.x / width, at.y / height) }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { at ->
                            dragStart = at
                            dragAt = at
                            dragFrom = System.currentTimeMillis()
                            swallowDrag = !takingOver
                            if (!takingOver) beginTakeover()
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            dragAt += amount
                        },
                        onDragEnd = {
                            if (swallowDrag) return@detectDragGestures
                            val duration = (System.currentTimeMillis() - dragFrom).coerceAtLeast(40)
                            swipePreview(dragStart.x / width, dragStart.y / height, dragAt.x / width, dragAt.y / height, duration)
                        },
                    )
                },
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(3.dp),
            )
            if (takingOver) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xE61A1A1A))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    BasicText(takeoverLabel, style = TextStyle(color = Color(0xFFFF9F0A), fontSize = 12.sp))
                }
            }
        }
    }
}
