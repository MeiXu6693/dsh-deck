package com.meixu6693.dshdeck.cap.phone.a11y

import android.graphics.Rect
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.core.cap.phone.ClickPolicy
import com.meixu6693.dshdeck.core.harness.TargetPolicy
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.BackAffordance
import com.meixu6693.dshdeck.core.screen.uistate.DEFAULT_SWIPE_MS
import com.meixu6693.dshdeck.core.screen.uistate.SystemCommandResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import com.meixu6693.dshdeck.harness.PhoneDispatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 点 / 滑 / 滚 / 返回等动作:下发触摸、点击、滚动、按键,并核对结果。
 * 共享 [AndroidScreen] 的字段与方法经 [screen] 后向引用访问。
 */
internal class ScreenActions(private val screen: AndroidScreen) {

    private suspend fun verifyTarget(
        ref: String? = null, snapshotId: String? = null, x: Int? = null, y: Int? = null,
    ): String? {
        val ctx = currentCoroutineContext()[TargetValidationContext] ?: return null
        val decision = AndroidUseTargetVerifier(screen).verifyTarget(
            ctx.expected, ctx.basis, ctx.action, ref, snapshotId, x, y,
        )
        return if (decision == TargetPolicy.Decision.CONTINUE) null else (screen.verificationError ?: "ref_expired")
    }

    suspend fun systemCommand(command: String): SystemCommandResult? = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext null
        PhoneDispatch.current()?.let {
            if (!it.command) it.check("phone_permission_denied")
            it.mark()
        }
        val result = screen.shell.runSystemCommand(screen.displayId, command)
        SystemCommandResult(result.getInt("exitCode", -1), result.getString("output").orEmpty())
    }

    // ---------- 风控策略 ----------


    /** 动作后看一眼页面上的风控文案：只记录，不拦截（是否操作只由权限控制决定）。 */
    private suspend fun audit(result: ActionResult): ActionResult {
        if (result is ActionResult.Ok) {
            val texts = runCatching { screen.read().texts }.getOrDefault(emptyList())
            ClickPolicy.looksLikeRisk(texts)?.let(ClickPolicy::markRisk)
        }
        return result
    }

    // ---------- 动作 ----------

    suspend fun tapRef(ref: String, snapshotId: String): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        val live = currentCoroutineContext()[TargetValidationContext]
        val node: AccessibilityNodeInfo
        val relocatedTo: String?
        val target: AccessibilityNodeInfo?
        if (live != null) {
            verifyTarget(ref, snapshotId)?.let { return@withContext ActionResult.Failed(it) }
            node = screen.verifiedNode ?: return@withContext ActionResult.Failed("ref_expired")
            target = screen.verifiedTarget ?: return@withContext ActionResult.Failed("ref_expired")
            relocatedTo = screen.verifiedRelocatedTo
            screen.clearTargetVerification()
        } else {
            val resolved = screen.resolve(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
            node = resolved.first
            relocatedTo = resolved.second
            target = screen.ancestorOrSelf(node) { screen.isClickableTarget(it) }
        }
        val rect = Rect().also(node::getBoundsInScreen)
        if (live != null) {
            val liveTarget = target ?: return@withContext ActionResult.Failed("ref_expired")
            val outward = ClickFallback.mayBeOutward(ScreenReader.labelOf(node), node.viewIdResourceName) ||
                ClickFallback.mayBeOutward(ScreenReader.labelOf(liveTarget), liveTarget.viewIdResourceName)
            return@withContext screen.verified(
                relocatedTo = relocatedTo,
                retryWhenUnchanged = !outward,
            ) {
                screen.harnessInput()
                ClickPolicy.record("node")
                live?.let { TargetActionTrace.attempt(it, "element_click") }
                val delivered = liveTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (delivered) live?.let { TargetActionTrace.event(it, "element_click", 1) }
                delivered
            }
        }
        val touchFallback: suspend (AndroidScreen.EventClock) -> Boolean = { clock ->
            clock.mark()
            ClickPolicy.record("touch")
            screen.touch(screen.pacing.within(rect.left, rect.top, rect.right, rect.bottom))
        }
        if (target == null) return@withContext screen.verified(relocatedTo = relocatedTo) {
            screen.touch(screen.pacing.within(rect.left, rect.top, rect.right, rect.bottom))
        }
        val outward = ClickFallback.mayBeOutward(ScreenReader.labelOf(node), node.viewIdResourceName) ||
            ClickFallback.mayBeOutward(ScreenReader.labelOf(target), target.viewIdResourceName)
        audit(screen.verified(relocatedTo = relocatedTo, fallback = touchFallback, retryWhenUnchanged = !outward) {
            screen.harnessInput()
            ClickPolicy.record("node")
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        })
    }

    suspend fun tapXY(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        if (currentCoroutineContext()[TargetValidationContext] != null) {
            delay(screen.pacing.approach())
            val at = screen.pacing.near(x, y)
            verifyTarget(x = at.first, y = at.second)?.let { return@withContext ActionResult.Failed(it) }
            screen.clearTargetVerification()
            return@withContext screen.verified {
                ClickPolicy.record("touch")
                screen.touch(at, delayApproach = false)
            }
        }
        audit(screen.verified(fallback = { clock -> screen.clickNodeAt(x, y, clock) }) {
            ClickPolicy.record("touch")
            screen.tapAt(x, y)
        })
    }

    suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        val live = currentCoroutineContext()[TargetValidationContext]
        if (live != null) {
            delay(screen.pacing.approach())
            verifyTarget(ref, snapshotId)?.let { return@withContext ActionResult.Failed(it) }
            val point = screen.verifiedPoint ?: return@withContext ActionResult.Failed("ref_expired")
            val relocatedTo = screen.verifiedRelocatedTo
            screen.clearTargetVerification()
            return@withContext screen.verified(relocatedTo = relocatedTo) {
                doubleTapAt(point, delayApproach = false)
            }
        }
        val target = screen.resolve(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
        val rect = android.graphics.Rect().also { target.first.getBoundsInScreen(it) }
        screen.verified(relocatedTo = target.second) { doubleTapAt(screen.pacing.within(rect.left, rect.top, rect.right, rect.bottom)) }
    }

    suspend fun doubleTapXY(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        if (currentCoroutineContext()[TargetValidationContext] != null) {
            delay(screen.pacing.approach())
            val at = screen.pacing.near(x, y)
            verifyTarget(x = at.first, y = at.second)?.let { return@withContext ActionResult.Failed(it) }
            screen.clearTargetVerification()
            return@withContext screen.verified { doubleTapAt(at, delayApproach = false) }
        }
        screen.verified { doubleTapAt(screen.pacing.near(x, y)) }
    }

    // 双击只能是一次手势里的两笔:分两次下发,中间的回调延迟可能超过系统认双击的时限
    internal suspend fun doubleTapAt(at: Pair<Int, Int>, delayApproach: Boolean = true): Boolean {
        if (delayApproach) delay(screen.pacing.approach())
        screen.harnessInput()
        val trace = screen.activeTargetTrace
        trace?.let { TargetActionTrace.attempt(it, "double_tap") }
        val delivered = screen.a11y.taps(
            screen.displayId, at.first.toFloat(), at.second.toFloat(), 2,
            screen.pacing.doublePress(), screen.pacing.doubleGap(),
        )
        if (delivered) trace?.let { TargetActionTrace.event(it, "double_tap", 2) }
        return delivered
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        val live = currentCoroutineContext()[TargetValidationContext]
        if (live != null) {
            if (screen.pacing.paced && PhoneDispatch.current() == null) delay(screen.pacing.approach())
            verifyTarget(x = (x1 + x2) / 2, y = (y1 + y2) / 2)?.let { return@withContext ActionResult.Failed(it) }
            if (live.action == TargetPolicy.Action.SCROLL) {
                val container = screen.verifiedScroll ?: return@withContext ActionResult.Failed("ref_expired")
                val rect = Rect().also(container::getBoundsInScreen)
                val points = listOf(x1 to y1, (x1 + x2) / 2 to (y1 + y2) / 2, x2 to y2)
                if (points.any { !rect.contains(it.first, it.second) }) {
                    rejectVerifiedDispatch(live, "swipe_outside_container")
                    screen.clearTargetVerification()
                    return@withContext ActionResult.Failed("ref_expired")
                }
            }
            screen.clearTargetVerification()
        }
        screen.verified {
            screen.drag(listOf(x1 to y1, x2 to y2), durationMs, bow = true, delayApproach = live == null)
        }
    }

    suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        if (paths.isEmpty() || paths.size > 2 || paths.any { it.size < 2 || it.size > 32 }) return@withContext ActionResult.Failed("invalid_gesture")
        screen.verified {
            // 一根手指照着画好的路径走,按节奏排快慢;几根手指一起动的只让时长浮动一点
            if (paths.size == 1) return@verified screen.drag(paths.single(), durationMs, bow = false)
            delay(screen.pacing.approach())
            screen.a11y.gesture(screen.displayId, paths.map(screen::pathOf), screen.pacing.duration(durationMs))
        }
    }

    suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        val live = currentCoroutineContext()[TargetValidationContext]
        if (live != null) {
            verifyTarget(ref, snapshotId)?.let { return@withContext ActionResult.Failed(it) }
            val node = screen.verifiedScroll ?: return@withContext ActionResult.Failed("ref_expired")
            val relocatedTo = screen.verifiedRelocatedTo
            screen.clearTargetVerification()
            val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            return@withContext screen.verified(relocatedTo = relocatedTo) {
                screen.harnessInput()
                live?.let { TargetActionTrace.attempt(it, "scroll_node") }
                val delivered = node.performAction(action)
                if (delivered) live?.let { TargetActionTrace.event(it, "scroll_node", 1) }
                delivered
            }
        }
        var relocatedTo: String? = null
        val start = if (ref != null && snapshotId != null) {
            val target = screen.resolve(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
            relocatedTo = target.second
            target.first
        } else {
            screen.read().entries.firstOrNull { it.element.scrollable }?.node
        }
        val node = start?.let { screen.ancestorOrSelf(it) { n -> n.isScrollable } }
        if (node == null) {
            // 没有可滚动的控件时用屏幕中部的滑动代替
            val cx = screen.screenWidth / 2
            val (from, to) = if (down) screen.screenHeight * 3 / 4 to screen.screenHeight / 4 else screen.screenHeight / 4 to screen.screenHeight * 3 / 4
            val r = swipe(cx, from, cx, to)
            return@withContext if (r is ActionResult.Ok && relocatedTo != null) r.copy(relocated = true, relocatedTo = relocatedTo) else r
        }
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        screen.verified(relocatedTo = relocatedTo) { screen.harnessInput(); node.performAction(action) }
    }

    /**
     * 停留时顺手轻轻滚一下:在占了大半屏的那块可滚动内容(信息流、正文)正中慢慢划 [fraction] 个屏高,停稳再抬手、不甩。
     * 弹着输入法、输入框拿着焦点、上面盖着别的窗口(弹框、浮层)、没有够大的可滚动内容时不滚。
     */
    suspend fun idleScroll(fraction: Double): Boolean = withContext(Dispatchers.IO) {
        if (PhoneDispatch.current() != null) return@withContext false
        if (!screen.hasDisplay || screen.textInput.imeBox() != null || screen.focusedEditable() != null) return@withContext false
        if (ScreenReader.contentWindows(screen.windows()).count { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } > 1) return@withContext false
        val area = screen.read().entries.filter { it.element.scrollable }
            .map { e -> android.graphics.Rect().also { e.node.getBoundsInScreen(it) } }
            .maxByOrNull { it.width().toLong() * it.height() } ?: return@withContext false
        if (area.width().toLong() * area.height() < screen.screenWidth.toLong() * screen.screenHeight * AndroidScreen.IDLE_MIN_AREA) return@withContext false
        val dist = (screen.screenHeight * kotlin.math.abs(fraction)).roundToInt().coerceAtMost(area.height() / 2)
        if (dist < AndroidScreen.IDLE_MIN_PX) return@withContext false
        val cx = area.centerX()
        val mid = area.centerY()
        // 往下看(fraction 为正)手指往上划
        val (from, to) = if (fraction > 0) mid + dist / 2 to mid - dist / 2 else mid - dist / 2 to mid + dist / 2
        screen.drag(listOf(cx to from, cx to to), AndroidScreen.IDLE_SCROLL_MS, bow = true)
    }

    suspend fun back(): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        val live = currentCoroutineContext()[TargetValidationContext]
        if (live != null) {
            verifyTarget()?.let { return@withContext ActionResult.Failed(it) }
            screen.clearTargetVerification()
        }
        // 按键注入 → 点屏上返回控件。逐级降级,不把某个设备上的单点失败当整体不可用。
        // 不再退回 performGlobalAction(GLOBAL_ACTION_BACK):它作用在服务当前聚焦的屏,焦点在主屏时会把主屏退掉一层(#789)。
        screen.verified(fallback = { clock -> tapBackControl(clock) }) {
            screen.harnessInput()
            live?.let { TargetActionTrace.attempt(it, "back") }
            val delivered = screen.shell.injectKey(screen.displayId, KeyEvent.KEYCODE_BACK)
            if (delivered) live?.let { TargetActionTrace.event(it, "back", 1) }
            delivered
        }
    }

    /** back 注入没生效时,点屏上可见的返回控件。认不到返回控件就 false,不硬点。 */
    internal suspend fun tapBackControl(clock: AndroidScreen.EventClock): Boolean {
        val c = BackAffordance.find(screen.peek().elements, screen.screenWidth, screen.screenHeight) ?: return false
        clock.mark()
        return screen.tapAt(c.centerX, c.centerY)
    }

    suspend fun pressKey(keyCode: Int): ActionResult = withContext(Dispatchers.IO) {
        if (!screen.hasDisplay) return@withContext AndroidScreen.NO_APP_OPEN
        val live = currentCoroutineContext()[TargetValidationContext]
        if (live != null) {
            verifyTarget()?.let { return@withContext ActionResult.Failed(it) }
            screen.clearTargetVerification()
        }
        screen.verified {
            screen.harnessInput()
            live?.let { TargetActionTrace.attempt(it, "key") }
            val delivered = screen.shell.injectKey(screen.displayId, keyCode)
            if (delivered) live?.let { TargetActionTrace.event(it, "key", 1) }
            delivered
        }
    }
}
