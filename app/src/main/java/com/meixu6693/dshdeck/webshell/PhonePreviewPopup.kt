package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import com.meixu6693.dshdeck.capsule.WebApprovals
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.height
import com.meixu6693.dshdeck.ui.components.floatShadow
import com.meixu6693.dshdeck.ui.theme.DeckRadius
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayArea
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayDrag
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayHold
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayHost
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayPlacement
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.display.PreviewPhoneInput
import com.meixu6693.dshdeck.cap.phone.display.PipInput
import com.meixu6693.dshdeck.capsule.CapsuleController
import com.meixu6693.dshdeck.capsule.CapsuleDock
import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide
import com.meixu6693.dshdeck.capsule.OverlayMotion
import com.meixu6693.dshdeck.takeover.Takeover
import com.meixu6693.dshdeck.task.TaskRun
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.ui.components.DeckFloatingMark
import com.meixu6693.dshdeck.ui.components.TakeoverYellow
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.core.run.ManualControl
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * 手机预览悬浮窗:小窗实时跟着 agent 操作的画面,点一下展开成大窗,第一次点画面内部才把手机交给用户。
 *
 * 窗口借无障碍服务画(和薄荷胶囊同一套 [OverlayHost]),不占「显示在其他应用上层」权限,MIUI 后台也拦不住。
 * 位置、贴角、拖动全部走胶囊的纯函数([CapsuleDocking]、[PopupDocking]);展开/收起效果直接复用 [OverlayMotion]。
 * 接管时由当前任务的手动控制保护副屏，处理完成后交还对应的等待请求。
 *
 * 对 agent 完全不可见:不加工具、不写运行记录;观察/截屏前用 [hiddenWhile] 先把浮层藏起来。
 */
object PhonePreviewPopup {
    private const val TAG = "DeckPhonePreview"
    private const val HANDOFF_TAG = "DeckHandoff"
    /** 收起的小窗让开网页顶栏/输入框的高度(dp);展开时只让开系统栏。 */
    private const val COLLAPSED_TOP_DP = 56
    private const val COLLAPSED_BOTTOM_DP = 72
    /** 弹簧归位的响应时长(秒),与薄荷小窗一致。 */
    private const val SPRING_RESPONSE_S = 0.4

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 整屏播放页顶掉悬浮窗时置上,不再画。 */
    @Volatile var suppressed = false

    // 界面状态:Compose 直接读,改了就重组。
    private var frameSize by mutableStateOf<PopupSize?>(null)
    private var needsYou by mutableStateOf(false)
    private var displayFinished by mutableStateOf(false)
    private var activeSessions by mutableStateOf<Set<String>?>(null)
    private var previewVisible = false
    private var captureDepth = 0

    internal fun setPreviewVisible(visible: Boolean) {
        if (previewVisible == visible) return
        previewVisible = visible
        if (!visible && !moving && !changingControl && mainInput == null && manualRun == null) {
            closeWindows()
            frameSize = null
            latestFrame = null
            pipInput = null
            previewRun = null
        }
        syncVisibility()
    }

    private fun syncVisibility() {
        // Explicit Web handoff stays visible even when passive previews are disabled.
        val visible = previewVisible || (expanded && previewRun?.webPhoneWire != null)
        val show = !suppressed && captureDepth == 0 && (mainInput != null || visible)
        panel?.setVisible(show && expanded)
        bubble?.setVisible(show && !expanded)
    }

    private var dismissed = false
    private val done: Boolean get() {
        val session = (pipInput as? PreviewPhoneInput)?.sessionId
        return displayFinished || (session != null && activeSessions?.contains(session) == false)
    }

    internal val hasRunningSessions get() = !activeSessions.isNullOrEmpty()

    // Remote reports are decorative only. They cannot finish local previews or block a runtime switch.
    private var remoteIndicator by mutableStateOf<Any?>(null)
    internal val showRunningMark get() = hasRunningSessions || remoteIndicator != null
    internal val awaitingTakeover get() = frameSize != null && needsYou && !done && mainInput == null

    internal fun openWaitingPreview(): Boolean {
        if (!awaitingTakeover || moving) return false
        expand()
        return expanded
    }

    internal fun handlingOnMain(run: TaskRun) = previewRun === run && mainInput != null

    internal fun showRemoteActivity(owner: Any, running: Boolean) {
        if (running) remoteIndicator = owner else if (remoteIndicator === owner) remoteIndicator = null
    }

    fun runningChanged(active: Set<String>) {
        val session = (pipInput as? PreviewPhoneInput)?.sessionId
        if (session in active && activeSessions?.contains(session) == false) dismissed = false
        activeSessions = active
        if (session != null && session !in active && appContext?.let { FeatureFlags.get(it).previewAutoHide() } == true) {
            // Keep late frames from reopening the finished session before lease release.
            dismissed = true
            hide()
        }
    }

    internal fun finishPreview(autoHide: Boolean) {
        displayFinished = true
        if (autoHide) hide()
    }

    private fun dismissPreview() {
        if (moving || mainInput != null) return
        dismissed = true
        closeWindows()
    }
    private var expanded by mutableStateOf(false)
    private var takingOver by mutableStateOf(false)
    private var panelOpen by mutableStateOf(false)

    private var appContext: Context? = null
    private var host: OverlayHost? = null
    private var bubble: OverlayWindow? = null
    private var panel: OverlayWindow? = null
    private var pipInput by mutableStateOf<PipInput?>(null)
    private var mainInput by mutableStateOf<PreviewPhoneInput?>(null)
    private var moving by mutableStateOf(false)

    fun releaseFinishedInput() {
        if (mainInput?.closed == true) {
            mainInput = null
            endInlineControl()
            syncVisibility()
        }
        if ((pipInput as? PreviewPhoneInput)?.closed == true) {
            displayFinished = true
            pipInput = null
            endInlineControl()
        }
    }

    private fun switchDisplay() {
        if (moving) return
        val previous = mainInput
        val input = previous ?: pipInput as? PreviewPhoneInput ?: return
        // Returning the task can suspend while Android redraws. Never answer a newer wait.
        val returning = previewRun?.takeover?.takeIf { previous != null && it.stage.value == Takeover.Stage.Waiting }
        val waitKey = returning?.waitKey
        moving = true
        scope.launch {
            try {
                if (previous == null) {
                    if (manualRun != null || changingControl) {
                        Log.i(HANDOFF_TAG, "switchDisplay skipped: manual=${manualRun?.key} changing=$changingControl")
                        return@launch
                    }
                    if (input.takeToMain()) {
                        Log.i(HANDOFF_TAG, "switchDisplay to main ok")
                        mainInput = input
                        takingOver = true
                        panelClosed()
                    } else {
                        Log.i(HANDOFF_TAG, "switchDisplay to main failed")
                        endInlineControl()
                        message("无法将副屏任务移到主屏")
                    }
                } else if (input.returnToPreview()) {
                    Log.i(HANDOFF_TAG, "switchDisplay back to preview ok")
                    mainInput = null
                    endInlineControl()
                    if (returning != null && waitKey != null && !returning.handBack(waitKey))
                        message("接管请求已结束")
                } else {
                    Log.i(HANDOFF_TAG, "switchDisplay back to preview failed")
                    message("交还失败，请再点一次完成")
                }
            } catch (_: Exception) {
                Log.i(HANDOFF_TAG, "switchDisplay threw")
                if (input.onMain) {
                    mainInput = input
                    panelClosed()
                } else endInlineControl()
                message("未能完成屏幕切换")
            } finally {
                moving = false
                syncVisibility()
            }
        }
    }

    private fun message(text: String) {
        appContext?.let { android.widget.Toast.makeText(it, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    private fun endInlineControl() {
        if (takingOver && mainInput == null) {
            releaseControl()
        }
    }
    private var previewRun: TaskRun? = null
    private var manualRun: TaskRun? = null
    private var manualWaitKey: Int? = null
    private var changingControl = false
    private var dock: CapsuleDock = CapsuleDock()
    // A tab belongs to this preview only. Do not carry it over to the next run or save it as a dock.
    private var tabbed by mutableStateOf(false)
    private var pressedAtEdge = false
    private var edgeMotion by mutableStateOf<PreviewEdgeMotion?>(null)
    private var edgePull by mutableFloatStateOf(0f)
    private var bubbleX = 0
    private var bubbleY = 0
    private var dragFromX = 0
    private var dragFromY = 0
    // 松手速度(像素/秒):照薄荷小窗,甩一下要能飞到另一边。
    private var dragVx = 0f
    private var dragVy = 0f
    private var dragLastDx = 0f
    private var dragLastDy = 0f
    private var dragLastAt = 0L
    // 弹簧归位的代次:新动作一开始就把旧的作废。
    private var settleToken = 0
    private var lastArea: OverlayArea? = null
    private var warnedUnavailable = false
    // Share frame content across both windows, including when either window is hidden.
    private var latestFrame by mutableStateOf<Bitmap?>(null)

    /** 画面来了:小窗不在就建,在就只换图。 */
    fun show(context: Context, bitmap: Bitmap, needsYou: Boolean, done: Boolean, run: TaskRun? = null) {
        if (suppressed) return
        val app = context.applicationContext
        fun showFrame() {
            if (!previewVisible && (run == null || manualRun !== run)) return
            render(app, bitmap, needsYou, done, run)
        }
        if (Looper.myLooper() == main.looper) showFrame() else main.post { showFrame() }
    }

    /**
     * 兜底：把副屏面板展开并在面板里接管。会话卡片、通知和预览弹窗里的「我来操作」
     * 都先走 [openOrHandToMain] 把 App 交到主屏；只有交到主屏失败时才回到这里。
     * 返回 false 表示当前没有可接管的预览或接管没有启动。
     */
    internal suspend fun openHandoff(context: Context, run: TaskRun, waitKey: Int): Boolean {
        if (run.job?.isActive != true || !isWaiting(run, waitKey)) return false
        if (manualRun === run && manualWaitKey == waitKey && takingOver) return true
        val bitmap = run.phoneFrames.value ?: return false
        if (suppressed || manualRun?.let { it !== run } == true) return false
        if (!previewVisible && run.webPhoneWire == null) return false
        dismissed = false
        render(context.applicationContext, bitmap, needs = true, finished = false, run = run)
        expand()
        return startControl(run, waitKey)
    }

    /**
     * 「我来操作」的唯一实现：会话卡片、通知和预览弹窗里的同名按钮都走这里。
     * 把副屏预览移到主屏，并留下「完成」悬浮窗：点击「完成」会把 App 挪回副屏并调用
     * [Takeover.handBack] 交还控制权。不要走 Takeover.handOver + 隐藏预览那条路，
     * 那条只靠接管胶囊归还，没有「完成」悬浮窗；三个入口必须完全一致。
     * 只有移不到主屏（例如别的任务正在接管）时才回退到 [openHandoff] 的副屏面板内接管。
     */
    internal suspend fun openOrHandToMain(context: Context, run: TaskRun, waitKey: Int?): Boolean {
        if (waitKey != null && !isWaiting(run, waitKey)) {
            Log.i(HANDOFF_TAG, "handoff to main stale waitKey: run=${run.key} waitKey=$waitKey")
            return false
        }
        // 别的事正在接管时不动它的浮层，也不替它挪 App；失败原因留给调用方提示。
        if (manualRun != null && manualRun !== run) {
            Log.i(HANDOFF_TAG, "handoff blocked by another manual run: run=${run.key}")
            return false
        }
        if (moving || changingControl) {
            Log.i(HANDOFF_TAG, "handoff to main busy: run=${run.key} moving=$moving changing=$changingControl")
            return false
        }
        val input = (run.pipInput.value as? PreviewPhoneInput)
            ?: (pipInput as? PreviewPhoneInput)?.takeIf { previewRun === run }
            ?: run {
                Log.i(HANDOFF_TAG, "handoff to main no preview input: run=${run.key}")
                return false
            }
        Log.i(HANDOFF_TAG, "handoff to main start run=${run.key} waitKey=$waitKey " +
            "input.onMain=${input.onMain} previewRun=${previewRun?.key} bubble=${bubble != null} panel=${panel != null}")
        var moved = false
        moving = true
        try {
            moved = input.takeToMain()
            if (moved) {
                mainInput = input
                takingOver = true
                // 会话卡片可能对应另一条预览流；接管后以本次任务为准，确保「完成」归还的是它。
                if (previewRun !== run) previewRun = run
                if (pipInput !== input) pipInput = input
                panelClosed()
                if (bubble == null) {
                    run.phoneFrames.value?.let { bitmap ->
                        dismissed = false
                        render(context.applicationContext, bitmap, needs = true, finished = false, run = run)
                    }
                }
            }
        } catch (_: Exception) {
            Log.i(HANDOFF_TAG, "handoff to main threw run=${run.key} input.onMain=${input.onMain}")
            if (input.onMain) {
                moved = true
                mainInput = input
                takingOver = true
                panelClosed()
            }
        } finally {
            moving = false
            syncVisibility()
        }
        if (moved) {
            Log.i(HANDOFF_TAG, "handoff to main done run=${run.key} " +
                "bubble=${bubble != null} mainInput=${mainInput != null}")
            return true
        }
        Log.i(HANDOFF_TAG, "handoff to main failed run=${run.key} waitKey=$waitKey")
        endInlineControl()
        // 挪不动：退回副屏面板，至少让用户能在面板里操作并归还控制权。
        if (waitKey != null) {
            val inline = openHandoff(context, run, waitKey)
            Log.i(HANDOFF_TAG, "handoff fallback run=${run.key} inline=$inline")
            return inline
        }
        return false
    }

    internal fun clearEndedControl() {
        releaseFinishedInput()
        manualRun?.takeIf { it.job?.isActive != true }?.let { releaseControl() }
    }

    /** 收掉浮层并把手机交还。 */
    fun hide() {
        if (Looper.myLooper() != main.looper) {
            main.post { hide() }
            return
        }
        if (!moving && (mainInput == null || mainInput?.closed == true)) {
            mainInput = null
            closeWindows()
        }
    }

    /**
     * 藏起来做 [block](agent 观察/截屏时用),做完再放回。
     * 浮层不在时直接执行;恢复时按展开状态决定露出哪个窗口。
     */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        val hidden = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
            if (bubble == null && panel == null) return@withContext false
            captureDepth++
            syncVisibility()
            true
        }
        if (!hidden) return block()
        return try {
            withContext(Dispatchers.Main.immediate) { repeat(2) { awaitFrame() } }
            block()
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
                captureDepth--
                syncVisibility()
            }
        }
    }

    private fun render(context: Context, bitmap: Bitmap, needs: Boolean, finished: Boolean, run: TaskRun?) {
        val input = run?.pipInput?.value
        if (suppressed || (!previewVisible && mainInput == null && run?.webPhoneWire == null)) return
        // 已经交到主屏的 App 不再重画预览小窗；等「处理好了」把 App 挪回副屏后再恢复。
        if (run?.takeover?.stage?.value == Takeover.Stage.HandedOver) {
            if (previewRun === run) hide()
            return
        }
        if (mainInput?.let { !it.closed && input !== it } == true) return
        val controlled = manualRun
        val waitKey = manualWaitKey
        if (controlled != null && (controlled.job?.isActive != true ||
                waitKey != null && !isWaiting(controlled, waitKey))
        ) releaseControl()
        if (manualRun?.let { it !== run } == true) return
        val changedRun = previewRun !== run
        if (changedRun) resetEdge()
        previewRun = run
        appContext = context
        // Both window views observe the latest frame; only size changes affect layout.
        latestFrame = bitmap
        val dimensions = PopupSize(bitmap.width, bitmap.height)
        val sizeChanged = dimensions != frameSize
        frameSize = dimensions
        needsYou = needs
        releaseFinishedInput()
        displayFinished = finished || (input as? PreviewPhoneInput)?.closed == true
        if (dismissed && (input === pipInput || (input as? PreviewPhoneInput)?.closed == true)) return
        dismissed = false
        pipInput = input
        val created = ensureBubble(context)
        val area = host?.area()
        // 新建时摆一次;转屏、折叠改了可用区域时也重摆(位置按记下的角还原)。
        if (created || changedRun || area != lastArea || sizeChanged && (edgeMotion != null || tabbed)) {
            edgeMotion = null
            edgePull = 0f
            pressedAtEdge = false
            settleToken++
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
        bubble?.holdable(hold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
        bubble?.onTouch {
            // Test the starting position, never the release position. A fling across the
            // screen must finish docking before a second gesture can tuck the preview.
            val area = host?.area()
            pressedAtEdge = canTab() && area != null &&
                PopupDocking.atEdge(dock, dockArea(area, context), bubbleSize(context).width, bubbleX)
        }
        bubble?.onResize { placeBubble(context) }
        return true
    }

    private fun canTab() = !tabbed && edgeMotion == null && !expanded && mainInput == null && !moving &&
        !changingControl && manualRun == null && !takingOver

    private fun resetEdge() {
        edgeMotion = null
        edgePull = 0f
        pressedAtEdge = false
        tabbed = false
    }

    private fun setTabbed(context: Context, value: Boolean) {
        if (tabbed == value || edgeMotion != null) return
        val area = host?.area() ?: return
        val a = dockArea(area, context)
        val size = bubbleSize(context)
        val tab = previewTabSize(context.resources.displayMetrics.density)
        val (tx, ty) = PopupDocking.tabPosition(dock, a, size.height, tab)
        // Fold from the actual release point. Unfold to the previously saved dock.
        val x = if (value) bubbleX else PopupDocking.dockX(dock, a, size.width)
        val y = if (value) bubbleY else PopupDocking.dockY(dock, a, size.height)
        settleToken++
        pressedAtEdge = false
        if (!animationsOff(context)) {
            edgeMotion = PreviewEdgeMotion(
                IntRect(x, y, x + size.width, y + size.height),
                IntRect(tx, ty, tx + tab.width, ty + tab.height),
                value, edgePull, kotlin.math.abs(dragVx),
            )
        }
        edgePull = 0f
        tabbed = value
        placeBubble(context)
    }

    private fun finishEdgeMotion(finished: PreviewEdgeMotion) {
        if (edgeMotion !== finished) return
        edgeMotion = null
        appContext?.let(::placeBubble)
    }

    private fun placeBubble(context: Context) {
        val window = bubble ?: return
        val area = host?.area() ?: return
        val bounds = edgeMotion?.bounds
        if (bounds != null && mainInput == null && area == lastArea) {
            window.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, bounds.left, bounds.top))
            return
        }
        edgeMotion = null
        val size = bubbleSize(context)
        val dockArea = dockArea(area, context)
        val (x, y) = if (tabbed && mainInput == null) {
            PopupDocking.tabPosition(dock, dockArea, size.height, previewTabSize(context.resources.displayMetrics.density))
        } else {
            PopupDocking.dockX(dock, dockArea, size.width) to PopupDocking.dockY(dock, dockArea, size.height)
        }
        bubbleX = x
        bubbleY = y
        window.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, x, y))
        syncVisibility()
    }

    /** 展开:面板铺满整屏,里面按最近的位置摆画面;小窗先藏起来。 */
    private fun expand() {
        val context = appContext ?: return
        val overlays = host ?: return
        if (expanded) return
        resetEdge()
        expanded = true
        takingOver = false
        panel?.close()
        // 先立起来再建窗口:首帧就按「展开」摆,不会被当成刚收起。
        panelOpen = true
        panel = overlays.open(OverlayPlacement(Gravity.TOP or Gravity.LEFT, 0, 0)) {
            DeckTheme(reduceMotion = animationsOff(context)) { Panel() }
        }
        panel?.setFullScreen(true)
        syncVisibility()
    }

    /** 收起:先让面板缩回去,收尾在 [panelClosed]。 */
    private fun collapse() {
        if (moving || !expanded || !panelOpen) return
        panelOpen = false
    }

    /** 面板收完了:关窗、交还手机、把小窗放回来。 */
    private fun panelClosed() {
        panel?.close()
        panel = null
        expanded = false
        if (mainInput != null) resetEdge()
        endInlineControl()
        syncVisibility()
    }

    private fun closeWindows() {
        settleToken++
        resetEdge()
        endInlineControl()
        panelOpen = false
        expanded = false
        panel?.close()
        panel = null
        bubble?.close()
        bubble = null
        host = null
        lastArea = null
    }

    /** 松手:按速度投射落点决定贴哪边,再用临界阻尼弹簧滑过去(可从甩出的速度接着走)。 */
    private fun releaseBubble(context: Context, vx: Float = 0f, vy: Float = 0f) {
        val area = host?.area() ?: return
        val a = dockArea(area, context)
        val size = bubbleSize(context)
        val next = PopupDocking.snap(bubbleX, bubbleY, vx, vy, size.width, size.height, a)
        dock = next
        FeatureFlags.get(context).setPhonePreviewDock(next)
        val toX = PopupDocking.dockX(next, a, size.width)
        val toY = PopupDocking.dockY(next, a, size.height)
        if (animationsOff(context) || (toX == bubbleX && toY == bubbleY)) {
            settleToken++
            bubbleX = toX
            bubbleY = toY
            bubble?.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, toX, toY))
            return
        }
        settle(toX.toFloat(), toY.toFloat(), vx, vy)
    }

    /**
     * 临界阻尼弹簧归位(响应 0.4s,阻尼比 1):不回弹、能接着松手速度走,随时可被下一次拖动打断。
     * 只动窗口位置,不碰布局。
     */
    private fun settle(toX: Float, toY: Float, vx0: Float, vy0: Float) {
        val omega = (2.0 * Math.PI / SPRING_RESPONSE_S).toFloat()
        var x = bubbleX.toFloat()
        var y = bubbleY.toFloat()
        var vx = vx0
        var vy = vy0
        var lastAt = 0L
        val token = ++settleToken
        val step = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (token != settleToken || bubble == null) return
                val dt = if (lastAt == 0L) 1f / 60f else ((frameTimeNanos - lastAt) / 1e9f).coerceIn(0f, 0.032f)
                lastAt = frameTimeNanos
                vx += (-omega * omega * (x - toX) - 2f * omega * vx) * dt
                vy += (-omega * omega * (y - toY) - 2f * omega * vy) * dt
                x += vx * dt
                y += vy * dt
                bubbleX = x.roundToInt()
                bubbleY = y.roundToInt()
                bubble?.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, bubbleX, bubbleY))
                val still = kotlin.math.abs(x - toX) < 0.5f && kotlin.math.abs(y - toY) < 0.5f &&
                    kotlin.math.abs(vx) < 8f && kotlin.math.abs(vy) < 8f
                if (!still) Choreographer.getInstance().postFrameCallback(this)
            }
        }
        Choreographer.getInstance().postFrameCallback(step)
    }

    private fun bubbleSize(context: Context): PopupSize {
        val dimensions = frameSize
        val density = context.resources.displayMetrics.density
        val window = bubble
        if (mainInput != null && window != null && window.width > 0 && window.height > 0) {
            return PopupSize(window.width, window.height)
        }
        return PopupSizing.small(dimensions?.width ?: 1, dimensions?.height ?: 1, density)
    }

    /**
     * 可摆范围:收起时让开网页顶栏和输入框(别挡住打字和顶栏按钮),展开时整块背景已经压暗、那些按钮本来也点不到,
     * 小窗改放到整屏、只让开系统栏。
     */
    private fun dockArea(area: OverlayArea, context: Context): DockArea {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val margin = dp(CapsuleController.EDGE_MARGIN_DP)
        val gap = dp(CapsuleController.TOP_GAP_DP)
        val extraTop = if (expanded) 0 else dp(COLLAPSED_TOP_DP)
        val extraBottom = if (expanded) 0 else dp(COLLAPSED_BOTTOM_DP)
        val top = area.insetTop + gap + extraTop
        val bottom = (area.height - area.insetBottom - gap - extraBottom).coerceAtLeast(top)
        return DockArea(
            width = area.width,
            left = area.insetLeft + margin,
            top = top,
            right = area.width - area.insetRight - margin,
            bottom = bottom,
            edgeLeft = area.insetLeft,
            edgeRight = area.width - area.insetRight,
        )
    }

    /** 第一下点/滑:在副屏面板里进入接管,并把 agent 的手机调用挂起。 */
    private fun beginTakeover() {
        val run = previewRun ?: return
        scope.launch {
            val key = run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting }?.waitKey
            startControl(run, key)
        }
    }

    /** 预览弹窗里的「我来操作」按钮：和会话卡片、通知共用 openOrHandToMain。 */
    private fun handOverToMain() {
        val run = previewRun ?: return
        val context = appContext ?: return
        val key = run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting }?.waitKey
        val request = WebPhoneTurns.awaitingHandoff.value
        scope.launch {
            if (run.webPhoneWire != null && key != null) {
                if (request == null || WebPhoneTurns.handoffRun(request) !== run) {
                    message(context.getString(R.string.phone_handoff_not_waiting))
                    return@launch
                }
                WebPhoneTurns.openHandoff(context, request.session, request.callId)?.let { message(context.getString(it)) }
            } else if (!openOrHandToMain(context, run, key)) message("无法将副屏任务移到主屏")
        }
    }

    /** Only the owning Web turn watches for physical touches. Never consume or store the tap. */
    internal suspend fun watchMainControl(run: TaskRun) {
        val wire = run.webPhoneWire ?: return
        WebPhoneTurns.previewOwner.collectLatest { owner ->
            if (owner != wire) return@collectLatest
            try {
                coroutineScope {
                    // The notification or chat card can also complete an explicit handoff.
                    launch {
                        run.manualControl.state.collectLatest control@{ state ->
                            if (state != ManualControl.State.Manual) return@control
                            val waiting = run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting } ?: return@control
                            waiting.stage.first { it != Takeover.Stage.Waiting }
                            run.finishScreenControl(null)
                        }
                    }
                    ScreenAccessibility.instance.collectLatest service@{ service ->
                        if (service != null) mainControlWindow(run, service)
                    }
                }
            } finally {
                if (run.manualControl.state.value == ManualControl.State.Manual) {
                    withContext(NonCancellable) { run.endScreenControl() }
                }
            }
        }
    }

    private suspend fun mainControlWindow(run: TaskRun, service: ScreenAccessibility) = coroutineScope {
        val overlays = service.overlays()
        val area = overlays.area()
        var doneWindow: OverlayWindow? = null
        val placement = OverlayPlacement(Gravity.TOP or Gravity.RIGHT, area.insetRight,
            area.insetTop + (48 * service.resources.displayMetrics.density).roundToInt())
        // Keep the touch observer empty. A resized surface can briefly show its last button frame.
        val observer = overlays.open(placement, touchable = false, ignoreOverlayTouches = true, onOutside = {
            if (!overlays.sendingGesture && run.manualControl.state.value == ManualControl.State.Automatic &&
                WebPhoneTurns.previewOwner.value == run.webPhoneWire && run.controllingMainScreen
            ) launch { run.beginScreenControl() }
        }) { Box(Modifier.size(1.dp)) } ?: return@coroutineScope
        // The indicator must stay touch-through even when the Done button becomes clickable.
        var flowing by mutableStateOf(false)
        var waiting by mutableStateOf(false)
        val edge = overlays.open(OverlayPlacement(Gravity.TOP or Gravity.LEFT), touchable = false) {
            androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier.fillMaxSize(), factory = ::ControlRim,
                update = { it.flowing = flowing; it.waiting = waiting || WebApprovals.waiting },
            )
        }
        try {
            edge?.setFullScreen(true)
            val motion = !animationsOff(service)
            // The touch observer must still pause input and let the user return control.
            combine(run.manualControl.state, run.takeoverStage, FeatureFlags.get(service).floatingWindowsChanges()) {
                state, stage, windows -> Triple(state, stage, windows)
            }.collect { (state, stage, windows) ->
                if (state == ManualControl.State.Manual && doneWindow == null) {
                    // A handback can already have completed while this update was queued.
                    if (run.manualControl.state.value == state && run.controllingMainScreen) {
                        doneWindow = overlays.open(placement) {
                            DeckTheme(reduceMotion = !motion) {
                                DoneButton(false) {
                                    if (run.manualControl.state.value == ManualControl.State.Manual)
                                        launch { run.continueAfterScreenControl() }
                                }
                            }
                        }
                        DeckLog.overlay(if (doneWindow != null) "main control button shown" else "main control button unavailable")
                    }
                } else if (state != ManualControl.State.Manual && doneWindow != null) {
                    doneWindow?.close()
                    doneWindow = null
                    DeckLog.overlay("main control button closed")
                }
                waiting = stage == Takeover.Stage.Waiting
                flowing = windows && motion && state == ManualControl.State.Automatic && stage == Takeover.Stage.None
                edge?.setVisible(windows)
            }
        } finally {
            edge?.close()
            doneWindow?.close()
            observer.close()
        }
    }

    private suspend fun startControl(run: TaskRun, waitKey: Int?): Boolean {
        if (!panelOpen || previewRun !== run || changingControl) return false
        if (manualRun != null) return manualRun === run && manualWaitKey == waitKey
        if (waitKey != null && !isWaiting(run, waitKey)) return false
        changingControl = true
        try {
            if (!run.beginScreenControl()) return false
            if (!panelOpen || previewRun !== run ||
                waitKey != null && !isWaiting(run, waitKey)
            ) {
                run.endScreenControl()
                return false
            }
            manualRun = run
            manualWaitKey = waitKey
            takingOver = true
            return true
        } finally {
            changingControl = false
        }
    }

    private fun isWaiting(run: TaskRun, key: Int): Boolean =
        run.takeover?.let { it.waitKey == key && it.stage.value == Takeover.Stage.Waiting } == true

    private fun finishTakeover() {
        val run = manualRun ?: return
        if (changingControl) return
        changingControl = true
        scope.launch {
            try {
                val waitKey = manualWaitKey ?: run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting }?.waitKey
                if (run.finishScreenControl(waitKey)) {
                    manualRun = null
                    manualWaitKey = null
                    takingOver = false
                    collapse()
                } else {
                    if (waitKey != null && !isWaiting(run, waitKey)) {
                        run.endScreenControl()
                        manualRun = null
                        manualWaitKey = null
                        takingOver = false
                    }
                    appContext?.let {
                        android.widget.Toast.makeText(it, R.string.screen_control_failed, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                changingControl = false
            }
        }
    }

    private fun releaseControl() {
        val run = manualRun
        manualRun = null
        manualWaitKey = null
        takingOver = false
        if (run != null && !changingControl) scope.launch { run.endScreenControl() }
    }

    private fun tapPreview(fx: Float, fy: Float) {
        if (!takingOver) {
            beginTakeover()
            return
        }
        sendGesture(fx, fy, fx, fy, 0L, swipe = false)
    }

    private fun sendGesture(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long, swipe: Boolean) {
        val run = manualRun ?: return
        val bitmap = latestFrame ?: return
        if (changingControl) return
        val width = bitmap.width
        val height = bitmap.height
        fun pixel(fraction: Float, size: Int) = (fraction * size).toInt().coerceIn(0, size - 1)
        scope.launch {
            run.touchScreen(width, height, pixel(fromX, width), pixel(fromY, height),
                pixel(toX, width), pixel(toY, height), durationMs, swipe)
        }
    }

    private fun swipePreview(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long) {
        sendGesture(fromX, fromY, toX, toY, durationMs, swipe = true)
    }

    private suspend fun awaitFrame() = suspendCancellableCoroutine<Unit> { continuation ->
        Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(Unit) }
    }

    private val drag = object : OverlayDrag {
        private var accepted = false

        override fun start() {
            accepted = !tabbed && edgeMotion == null
            if (!accepted) return
            settleToken++
            dragFromX = bubbleX
            dragFromY = bubbleY
            dragVx = 0f
            dragVy = 0f
            dragLastDx = 0f
            dragLastDy = 0f
            dragLastAt = 0L
        }

        override fun move(dx: Float, dy: Float) {
            if (!accepted || tabbed || edgeMotion != null) return
            val context = appContext ?: return
            val area = host?.area() ?: return
            val a = dockArea(area, context)
            val size = bubbleSize(context)
            trackVelocity(dx, dy)
            val proposed = dragFromX + dx.roundToInt()
            bubbleX = PopupDocking.dragX(proposed, a, size.width)
            bubbleY = PopupDocking.dragY(dragFromY + dy.roundToInt(), a, size.height)
            // Beyond the display edge let the picture follow the finger with slight resistance.
            val spill = (proposed - bubbleX).toFloat()
            val outward = if (dock.side == DockSide.Right) spill > 0f else spill < 0f
            edgePull = if (outward && pressedAtEdge && canTab() && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                spill / (1f + kotlin.math.abs(spill) / (size.width * 0.48f))
            } else 0f
            bubble?.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, bubbleX, bubbleY))
        }

        override fun end(dx: Float, dy: Float) {
            if (!accepted || tabbed || edgeMotion != null) return
            accepted = false
            val context = appContext ?: return
            val fromEdge = pressedAtEdge
            pressedAtEdge = false
            if (fromEdge && canTab() &&
                PopupDocking.pushOut(dock.side, dx, dy, context.resources.displayMetrics.density)
            ) {
                setTabbed(context, true)
                return
            }
            edgePull = 0f
            releaseBubble(context, dragVx, dragVy)
        }

        override fun cancel(dx: Float, dy: Float) {
            if (!accepted) return
            accepted = false
            edgePull = 0f
            pressedAtEdge = false
            appContext?.let(::placeBubble)
        }

        /** 指数平滑的松手速度;两次采样间隔太短或太长都不算。 */
        private fun trackVelocity(dx: Float, dy: Float) {
            val now = System.nanoTime()
            if (dragLastAt != 0L) {
                val dt = (now - dragLastAt) / 1e9f
                if (dt > 0.001f && dt < 0.2f) {
                    val vx = (dx - dragLastDx) / dt
                    val vy = (dy - dragLastDy) / dt
                    dragVx = dragVx * 0.6f + vx * 0.4f
                    dragVy = dragVy * 0.6f + vy * 0.4f
                }
            }
            dragLastDx = dx
            dragLastDy = dy
            dragLastAt = now
        }
    }

    private val hold = object : OverlayHold {
        override fun start(rawX: Float, rawY: Float) { if (done && !tabbed && edgeMotion == null) dismissPreview() }
        override fun move(rawX: Float, rawY: Float) = Unit
        override fun end(rawX: Float, rawY: Float) = Unit
        override fun cancel() = Unit
    }

    // 界面

    /** Rotate only the gradient. Pausing keeps the last angle and stops scheduling frames. */
    private class ControlRim(context: Context) : android.view.View(context) {
        private val density = resources.displayMetrics.density
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
        }
        private val transform = android.graphics.Matrix()
        private val bounds = android.graphics.RectF()
        private var radius = 0f
        private var angle = 0f
        private var previous = 0L
        private var gradient: android.graphics.SweepGradient? = null
        var waiting = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }
        var flowing = false
            set(value) {
                if (field == value) return
                field = value
                previous = 0L
                invalidate()
            }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val inset = 1.75f * density
            bounds.set(inset, inset, w - inset, h - inset)
            val corner = if (android.os.Build.VERSION.SDK_INT >= 31) {
                rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius
            } else null
            radius = ((corner?.toFloat() ?: 16f * density) - inset).coerceAtLeast(0f)
            gradient = android.graphics.SweepGradient(w / 2f, h / 2f,
                intArrayOf(0xffe2ffff.toInt(), 0xff42ebda.toInt(), 0xff378bf7.toInt(),
                    0xff856aff.toInt(), 0xffe2ffff.toInt(), 0xff4ecbff.toInt(),
                    0xff566bff.toInt(), 0xff2ec6bf.toInt(), 0xffe2ffff.toInt()),
                floatArrayOf(0f, .04f, .20f, .42f, .50f, .54f, .74f, .94f, 1f))
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            if (flowing) {
                val now = android.os.SystemClock.uptimeMillis()
                if (previous != 0L) angle = (angle + (now - previous) * .06f) % 360f
                previous = now
                postInvalidateDelayed(32L)
            }
            transform.setRotate(angle, bounds.centerX(), bounds.centerY())
            paint.shader = if (waiting) null else gradient
            if (waiting) paint.color = TakeoverYellow.toArgb() else gradient?.setLocalMatrix(transform)
            fun stroke(dp: Float, opacity: Int) {
                paint.strokeWidth = dp * density
                paint.alpha = opacity
                canvas.drawRoundRect(bounds, radius, radius, paint)
            }
            stroke(22f, 21)
            stroke(14f, 38)
            stroke(8f, 65)
            stroke(3.5f, 245)
        }
    }

    @Composable
    private fun FrameCanvas(modifier: Modifier) {
        androidx.compose.ui.viewinterop.AndroidView(
            modifier = modifier,
            factory = ::PhonePreviewFrame,
            update = { view -> view.bitmap = latestFrame },
        )
    }

    @Composable
    private fun DoneButton(moving: Boolean, onDone: () -> Unit) {
        val colors = DeckTheme.colors
        Row(
            Modifier.height(40.dp).floatShadow(colors, DeckShapes.Pill)
                .background(colors.glass, DeckShapes.Pill).border(0.5.dp, colors.glassEdge, DeckShapes.Pill)
                .clip(DeckShapes.Pill).clickable(enabled = !moving, onClick = onDone)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(DeckIcons.Check, null, Modifier.size(16.dp), tint = colors.accent)
            Text(if (moving) "交还中…" else "完成", color = colors.ink, style = DeckType.Label)
        }
    }

    @Composable
    private fun Bubble() {
        val dimensions = frameSize ?: return
        val context = LocalContext.current
        val colors = DeckTheme.colors
        if (mainInput != null) {
            DoneButton(moving, ::switchDisplay)
            return
        }
        val borderColor = when {
            done -> colors.glassEdge
            needsYou || WebApprovals.waiting -> TakeoverYellow
            else -> colors.ok
        }
        val motion = edgeMotion
        if (tabbed && motion == null) {
            PreviewEdgeHandle(if (done) colors.ink2 else borderColor) {
                if (tabbed && !moving && mainInput == null) setTabbed(context, false)
            }
            return
        }
        val density = context.resources.displayMetrics.density
        val size = PopupSizing.small(dimensions.width, dimensions.height, density)
        val hideLabel = stringResource(R.string.preview_hide)
        val border = if (motion == null) Modifier.border(
            if (done) 0.5.dp else 2.dp, borderColor, DeckShapes.Card,
        ) else Modifier
        PreviewEdgeSurface(
            size, motion, { edgePull }, borderColor, if (done) colors.ink2 else borderColor,
            done, ::finishEdgeMotion,
        ) {
            Box(
                Modifier.fillMaxSize().alpha(if (done) 0.85f else 1f)
                    .background(colors.glass, DeckShapes.Card).then(border)
                    .clip(DeckShapes.Card).clickable(enabled = motion == null) {
                        if (!tabbed && edgeMotion == null && !moving && !WebApprovals.open()) expand()
                    }.semantics {
                        if (done && motion == null) onLongClick(label = hideLabel) { dismissPreview(); true }
                    }.padding(3.dp),
            ) {
                FrameCanvas(Modifier.fillMaxSize().clip(DeckShapes.Chip))
                DeckFloatingMark(
                    18.dp, Modifier.align(Alignment.TopStart).padding(4.dp),
                    running = !done || WebApprovals.waiting, waiting = (needsYou && !done) || WebApprovals.waiting,
                )
            }
        }
    }

    @Composable
    private fun Panel() {
        val dimensions = frameSize ?: return
        val context = LocalContext.current
        // 转屏、折叠时跟着重算。
        LocalConfiguration.current
        val area = host?.area() ?: return
        val density = context.resources.displayMetrics.density
        // 展开后可以按 ± 缩放(0.65–1.8 倍);倍率留在下次。
        val flags = FeatureFlags.get(context)
        var scale by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(flags.phonePreviewScale()) }
        val size = PopupSizing.expanded(
            dimensions.width, dimensions.height, area.width, area.height, density,
            area.insetLeft, area.insetTop, area.insetRight, area.insetBottom,
            zoom = scale,
        )
        val a = dockArea(area, context)
        val x = ((area.width - size.width) / 2).coerceAtLeast(a.left)
        val y = CapsuleDocking.fitY((a.top + a.bottom - size.height) / 2, a, size.height)
        val widthDp = with(androidx.compose.ui.platform.LocalDensity.current) { size.width.toDp() }
        val heightDp = with(androidx.compose.ui.platform.LocalDensity.current) { size.height.toDp() }
        Box(Modifier.fillMaxSize().background(DeckTheme.colors.floatShadow.copy(alpha = 0.12f))
            .pointerInput(Unit) { detectTapGestures { collapse() } }) {
            Box(Modifier.offset { IntOffset(x, y) }.size(widthDp, heightDp)) {
                OverlayMotion(
                    open = panelOpen,
                    origin = { TransformOrigin(0.5f, 0.5f) },
                    onClosed = { panelClosed() },
                ) {
                    PreviewCard(
                        frameAspect = dimensions.width.toFloat() / dimensions.height,
                        scale = scale,
                        onScale = { next ->
                            scale = PopupSizing.scale(next)
                            flags.setPhonePreviewScale(scale)
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun PreviewCard(frameAspect: Float, scale: Float, onScale: (Float) -> Unit) {
        val shape = DeckShapes.Sheet
        val colors = DeckTheme.colors
        var dragStart by remember { mutableStateOf(Offset.Zero) }
        var dragAt by remember { mutableStateOf(Offset.Zero) }
        var dragFrom by remember { mutableStateOf(0L) }
        // 首次拖动仍只接管，避免把接管时正在变化的画面滑走。
        var swallowDrag by remember { mutableStateOf(false) }
        val ring = if (takingOver) colors.warnSolid else if (done) colors.glassEdge else if (needsYou) TakeoverYellow else colors.ok
        Box(
            Modifier
                .fillMaxSize()
                .floatShadow(colors, shape).background(colors.glass, shape)
                .border(if (done && !takingOver) 0.5.dp else 2.dp, ring, shape).clip(shape),
        ) {
            Box(Modifier.fillMaxSize().padding(4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.aspectRatio(frameAspect).clip(RoundedCornerShape(DeckRadius.Bubble))) {
                    FrameCanvas(Modifier.matchParentSize())
                    Box(
                        Modifier.matchParentSize()
                            .pointerInput(frameAspect) {
                                detectTapGestures { at -> tapPreview(at.x / size.width, at.y / size.height) }
                            }
                            .pointerInput(frameAspect) {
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
                                        swipePreview(dragStart.x / size.width, dragStart.y / size.height, dragAt.x / size.width, dragAt.y / size.height, duration)
                                    },
                                )
                            },
                    )
                }
            }
            Row(Modifier.align(Alignment.TopStart).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PreviewButton(DeckIcons.EyeOff, stringResource(R.string.preview_hide), ::dismissPreview, "preview-hide")
            }
            Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                PreviewButton(DeckIcons.Close, stringResource(R.string.collapse), ::collapse, "preview-collapse")
            }
            if (pipInput is PreviewPhoneInput) {
                val action = when {
                    takingOver -> ::finishTakeover
                    else -> ::handOverToMain
                }
                Row(Modifier.align(Alignment.BottomStart).padding(8.dp)
                    .floatShadow(colors, DeckShapes.Pill).background(colors.glass, DeckShapes.Pill)
                    .clip(DeckShapes.Pill).clickable(enabled = !moving && !changingControl, onClick = action)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(DeckIcons.Hand, null, Modifier.size(14.dp), tint = colors.accent)
                    Text(if (moving) "切换中…" else if (takingOver) stringResource(R.string.action_hand_back) else stringResource(R.string.screen_control_start),
                        style = DeckType.Hint, color = colors.ink)
                }
            }
            PreviewZoomControls(scale, onScale, Modifier.align(Alignment.CenterEnd).padding(6.dp))
        }
    }
}
