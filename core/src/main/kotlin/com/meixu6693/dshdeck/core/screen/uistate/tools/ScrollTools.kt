package com.meixu6693.dshdeck.core.screen.uistate.tools

import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.session
import com.meixu6693.dshdeck.core.screen.uistate.ScreenFamily
import kotlinx.coroutines.currentCoroutineContext
import com.meixu6693.dshdeck.core.safety.gate.GateTarget
import com.meixu6693.dshdeck.core.screen.uistate.DEFAULT_SWIPE_MS
import com.meixu6693.dshdeck.core.tool.ArgError
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.COORD
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.argStr
import com.meixu6693.dshdeck.core.tool.int
import com.meixu6693.dshdeck.core.tool.str
import com.meixu6693.dshdeck.core.screen.uistate.toPx
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.meixu6693.dshdeck.core.screen.uistate.action
import com.meixu6693.dshdeck.core.screen.uistate.lastOrSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.screen

/** 滑动(横滑可能是「滑动删除」,要按目标判不可逆)。 */
internal class Scroll(f: ScreenFamily) : ScreenTool(f, "scroll") {
    override val verb = Verb.Scroll
    override val batchable = true
    override val routable = f.routable
    override val label = "滚动"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Swipe
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name,
        describe(),
        mapOf(
            "direction" to str("Where the content you want to see is: down = further down the page, up = further up.", listOf("up", "down", "left", "right")),
            "amount" to int("How far, 1-20 (default 3).", 1, 20),
            "x" to int(COORD, 0, 999), "y" to int(COORD, 0, 999),
        ), listOf("direction")) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val dir = a.str("direction")!!
        if (dir !in listOf("up", "down", "left", "right")) throw ArgError("direction", "must be up, down, left or right")
        val amount = a.int("amount", 1, 20) ?: 3
        val x = a.coord("x"); val y = a.coord("y")
        if ((x == null) != (y == null)) throw ArgError("x", "give both x and y or neither")
        val cx = x ?: 500; val cy = y ?: 500
        // direction 是内容移动方向,手指反向滑动。
        val dist = min(650, amount * 100)
        val dx = when (dir) { "left" -> dist; "right" -> -dist; else -> 0 }
        val dy = when (dir) { "up" -> dist; "down" -> -dist; else -> 0 }
        fun bound(v: Double) = max(50, min(949, v.roundToInt()))
        // 手机默认纵向滚动先让无障碍控件执行滚动;端口找不到可滚控件时自己退到手势。
        val window = currentCoroutineContext()[PhoneCallAdmission]?.expectedAndroidUse
        val r = if (family.id == "phone" && window != null) {
            val box = window.bounds
            val px = x?.let { toPx(it, window.displayWidth) } ?: (box.x + box.width / 2)
            val py = y?.let { toPx(it, window.displayHeight) } ?: (box.y + box.height / 2)
            // Validate the requested point before shifting a gesture inside the viewport.
            if (px !in box.x until (box.x + box.width) || py !in box.y until (box.y + box.height)) {
                throw ArgError("x", "outside the selected window")
            }
            val snapshot = ctx.session.run { lastSnapshot.takeUnless { stale } }
            val path = windowScroll(window, snapshot, px, py, dx, dy)
            ctx.action(ctx.screen.swipe(path.x1, path.y1, path.x2, path.y2))
        } else if (family.id == "phone" && dir in setOf("up", "down") && x == null && amount == 3) {
            ctx.action(ctx.screen.scroll(null, null, dir == "down"))
        } else swipeNormalized(ctx, bound(cx - dx / 2.0), bound(cy - dy / 2.0), bound(cx + dx / 2.0), bound(cy + dy / 2.0))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        val finger = when (dir) { "up" -> "down"; "down" -> "up"; "left" -> "right"; else -> "left" }
        // Android Use only acknowledges dispatch. DSH checks for movement on its next observation.
        val content = r.content + mapOf("direction" to JsonPrimitive(dir), "fingerMoved" to JsonPrimitive(finger))
        return ToolExecution(JsonObject(content), changed = r.changed)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("direction")
}

private data class ScrollStroke(val x1: Int, val y1: Int, val x2: Int, val y2: Int)

/** Android Use supplies a point over the content. Keep the whole drag in one visible viewport. */
private fun windowScroll(
    window: AndroidUseMetadata, snapshot: ScreenSnapshot?, x: Int, y: Int, dx: Int, dy: Int,
): ScrollStroke {
    val box = window.bounds
    val vertical = dy != 0
    val tree = snapshot?.takeIf {
        it.androidUseWindow == window && it.packageName == window.packageName && !it.changedDuringRead &&
            it.width == window.displayWidth && it.height == window.displayHeight
    }
    // Nested lists own the touch before their parent. Never redirect to a nearby sibling.
    val viewport = tree?.elements?.asSequence()?.filter {
        it.scrollable && it.bounds.size == 4 && when (it.role) {
            "HorizontalScrollView" -> !vertical
            "ScrollView", "NestedScrollView", "ListView" -> vertical
            else -> true
        }
    }?.mapNotNull { element ->
        val (l, t, r, b) = element.bounds
        val left = max(box.x, toPx(l, window.displayWidth))
        val top = max(box.y, toPx(t, window.displayHeight))
        val right = min(box.x + box.width, toPx(r, window.displayWidth))
        val bottom = min(box.y + box.height, toPx(b, window.displayHeight))
        if (x !in left until right || y !in top until bottom) null
        else AndroidUseBounds(left, top, right - left, bottom - top)
    }?.minByOrNull { it.width.toLong() * it.height } ?: box

    val origin = if (vertical) viewport.y else viewport.x
    val size = if (vertical) viewport.height else viewport.width
    val anchor = if (vertical) y else x
    val delta = if (vertical) dy else dx
    // Reserve both edges for system gestures, headers and bottom padding. Shift the
    // segment as a unit instead of clipping its start to the last pixel of the display.
    val inset = max(1, size / 10)
    val low = origin + inset
    val high = origin + size - 1 - inset
    val distance = (delta * size / 999.0).roundToInt()
    if (distance == 0 || high - low < abs(distance)) throw ArgError("amount", "viewport too small to scroll")
    val start = anchor.coerceIn(low - min(0, distance), high - max(0, distance))
    val end = start + distance
    return if (vertical) ScrollStroke(x, start, x, end) else ScrollStroke(start, y, end, y)
}

internal class Swipe(f: ScreenFamily) : ScreenTool(f, "swipe") {
    override val verb = Verb.Swipe
    override val batchable = true
    override val routable = f.routable
    override val label = "滑动"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Swipe
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name,
        describe(),
        mapOf(
            "startX" to int(COORD, 0, 999), "startY" to int(COORD, 0, 999),
            "endX" to int(COORD, 0, 999), "endY" to int(COORD, 0, 999),
            "durationMs" to int("Gesture duration 50-5000 ms (default 400).", 50, 5000),
        ), listOf("startX", "startY", "endX", "endY")) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val x1 = a.coord("startX")!!; val y1 = a.coord("startY")!!
        val x2 = a.coord("endX")!!; val y2 = a.coord("endY")!!
        val ms = a.int("durationMs", 50, 5000)?.toLong() ?: DEFAULT_SWIPE_MS
        return swipeNormalized(ctx, x1, y1, x2, y2, ms)
    }
}

private suspend fun swipeNormalized(ctx: ToolContext, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ToolExecution {
    val s = ctx.lastOrSnapshot()
    return ctx.action(ctx.screen.swipe(toPx(x1, s.width), toPx(y1, s.height), toPx(x2, s.width), toPx(y2, s.height), durationMs))
}
