package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * 全屏 WebView 的横向手势宿主。
 *
 * 页面内横向滑动默认作为导航手势上报给 [Listener]:右滑 → [Gesture.SwipeRight],
 * 左滑 → [Gesture.SwipeLeft];具体切 tab、页面返回还是开关侧栏由 DSH 侧插件决定。
 * 按下的控件若由 DSH 自己处理横向拖动(轨迹进度条、slider、可横向滚动容器),页面会在
 * pointerdown 时声明 [horizontalCapture],这次手势原样交给 WebView,不再拦截。
 * 手势横向移过 40dp 且横向位移至少是竖向的 1.4 倍才成立;
 * 还没横向走够就竖向移过 28dp 的当作滚动,不再跟踪。成立时给一次系统触感反馈。
 *
 * 系统手势排除区只取左右边缘的中段(屏幕高度 20%–80%),给系统通知栏下拉和底部
 * 返回 / 主页手势留出两头。[setGesturesEnabled] 为 false(输入法弹起、全屏视频、
 * 快捷面板打开、页面进程退出)时清空排除区并停止跟踪。
 */
@SuppressLint("ClickableViewAccessibility")
class EdgeGestureHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /** Semantic page gestures. Direction only; the Activity maps them to DSH actions. */
    enum class Gesture { SwipeLeft, SwipeRight }

    fun interface Listener {
        fun onGesture(gesture: Gesture)
    }

    internal val shellInsets = ShellInsets(this)

    var listener: Listener? = null

    /** True when a DSH control under the finger owns the upcoming horizontal gesture. */
    var horizontalCapture: () -> Boolean = { false }

    /** Runs on every ACTION_DOWN before the page sees the event, so the page can claim it. */
    var onGestureStart: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val edgeWidthPx = EDGE_WIDTH_DP * density
    private val commitPx = COMMIT_DP * density
    private val verticalCancelPx = VERTICAL_CANCEL_DP * density

    var gesturesEnabled: Boolean = true
        private set

    private var activeEdge: Gesture? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var committed = false

    /** 输入法弹起、全屏视频等情况下关掉手势;关掉时也把系统手势排除区清空。 */
    fun setGesturesEnabled(enabled: Boolean) {
        if (gesturesEnabled == enabled) return
        gesturesEnabled = enabled
        if (!enabled) resetGesture()
        refreshGestureExclusion()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshGestureExclusion()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        refreshGestureExclusion()
    }

    private fun refreshGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        post {
            if (!isAttachedToWindow || width <= 0 || height <= 0) return@post
            systemGestureExclusionRects = if (gesturesEnabled) {
                val half = (EXCLUSION_MAX_DP * density / 2f).toInt()
                val top = (height / 2 - half).coerceAtLeast(0)
                val bottom = (height / 2 + half).coerceAtMost(height)
                val strip = (edgeWidthPx + EXCLUSION_MARGIN_DP * density).toInt().coerceAtMost(width / 2)
                listOf(
                    Rect(0, top, strip, bottom),
                    Rect(width - strip, top, width, bottom),
                )
            } else {
                emptyList()
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!gesturesEnabled) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onGestureStart?.invoke()
                resetGesture()
                if (ev.pointerCount == 1) {
                    activePointerId = ev.getPointerId(0)
                    downX = ev.x
                    downY = ev.y
                    // Any horizontal swipe in the page frame is a navigation gesture;
                    // the direction decides sidebar (right) vs quick panel (left).
                    activeEdge = null
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> resetGesture()
            MotionEvent.ACTION_MOVE -> {
                if (horizontalCapture()) {
                    // The page owns this drag (timeline scrubber, slider, horizontal scroller).
                    resetGesture()
                    return false
                }
                if (committed) return true
                if (ev.pointerCount > 1) {
                    resetGesture()
                    return false
                }
                val index = ev.findPointerIndex(activePointerId)
                if (index < 0) {
                    resetGesture()
                    return false
                }
                val x = ev.getX(index)
                val y = ev.getY(index)
                val rawDx = x - downX
                val dy = abs(y - downY)
                val edge = activeEdge
                if (edge == null) {
                    if (abs(rawDx) >= commitPx && abs(rawDx) >= dy * HORIZONTAL_DOMINANCE) {
                        val next = if (rawDx > 0) Gesture.SwipeRight else Gesture.SwipeLeft
                        activeEdge = next
                        committed = true
                        performSwipeHaptic()
                        listener?.onGesture(next)
                        return true
                    }
                    if (dy >= verticalCancelPx) activeEdge = null
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> resetGesture()
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val handled = committed
                resetGesture()
                return handled
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!committed) resetGesture()
        }
        return committed
    }

    private fun resetGesture() {
        activeEdge = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        committed = false
        downX = 0f
        downY = 0f
    }

    private fun performSwipeHaptic() {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        performHapticFeedback(constant)
    }

    companion object {
        /** 触发滑动的边缘宽度。 */
        const val EDGE_WIDTH_DP = 24f
        /** 横向位移超过它就算这次手势成立。 */
        const val COMMIT_DP = 40f
        /** 还没横向走够就竖向走这么远,当作滚动而不是边缘手势。 */
        const val VERTICAL_CANCEL_DP = 28f
        /** 横向位移至少是竖向的这么多倍,才算横向手势。 */
        const val HORIZONTAL_DOMINANCE = 1.4f
        private const val EXCLUSION_MARGIN_DP = 8f
        private const val EXCLUSION_MAX_DP = 200f
    }
}
