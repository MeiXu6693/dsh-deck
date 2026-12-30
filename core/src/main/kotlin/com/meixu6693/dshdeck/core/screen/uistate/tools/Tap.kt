package com.meixu6693.dshdeck.core.screen.uistate.tools

import com.meixu6693.dshdeck.core.screen.uistate.ScreenFamily
import com.meixu6693.dshdeck.core.safety.gate.GateTarget
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.tool.ArgError
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.COORD
import com.meixu6693.dshdeck.core.tool.REF
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.SNAP
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.argStr
import com.meixu6693.dshdeck.core.tool.int
import com.meixu6693.dshdeck.core.tool.str
import com.meixu6693.dshdeck.core.screen.uistate.toPx
import com.meixu6693.dshdeck.core.screen.uistate.DESCRIBED_ELEMENT
import com.meixu6693.dshdeck.core.screen.uistate.DESCRIBED_ROLE
import kotlinx.serialization.json.JsonObject
import com.meixu6693.dshdeck.core.screen.uistate.action
import com.meixu6693.dshdeck.core.screen.uistate.lastOrSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.lastSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.screen
import com.meixu6693.dshdeck.core.screen.uistate.withPortRef

internal class Tap(f: ScreenFamily) : ScreenTool(f, "tap") {
    override val verb = Verb.Tap
    override val label = "点击"
    override val risk = Risk.External
    override val gateTarget = GateTarget.Tap
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def by lazy { ToolDef(name,
        describe(),
        mapOf(
            "ref" to str(REF), "snapshotId" to str(SNAP),
            "x" to int(COORD, 0, 999), "y" to int(COORD, 0, 999),
            "target" to str("Short label of what is being tapped (coordinate taps)."),
            DESCRIBED_ELEMENT to str(DESCRIBE_TAP), DESCRIBED_ROLE to str(DESCRIBE_ROLE),
            "clicks" to int("1 taps once (default), 2 double-taps.", 1, 2),
        )) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val ref = a.ref()
        val x = a.coord("x"); val y = a.coord("y")
        val clicks = a.int("clicks", 1, 2) ?: 1
        a.str("target", max = 80)
        // 执行入口已把描述换成编号;走到这里还带着描述说明没经执行入口,不猜
        if (a.str(DESCRIBED_ELEMENT) != null) throw ArgError(DESCRIBED_ELEMENT, "could not be resolved to an element here; use ref+snapshotId")
        if (ref != null) {
            if (x != null || y != null) throw ArgError("x", "give either ref+snapshotId or x+y, not both")
        } else {
            if (x == null) throw ArgError("x", "required with y when no ref is given")
            if (y == null) throw ArgError("y", "required with x when no ref is given")
        }
        val twice = clicks == 2
        if (ref != null) {
            return ctx.withPortRef(ref) { r ->
                ctx.action(if (twice) ctx.screen.doubleTapRef(r!!.first, r.second) else ctx.screen.tapRef(r!!.first, r.second))
            }
        }
        val s = ctx.lastOrSnapshot()
        return ctx.action(tapAt(ctx, toPx(x!!, s.width), toPx(y!!, s.height), twice))
    }

    private suspend fun tapAt(ctx: ToolContext, x: Int, y: Int, twice: Boolean) =
        if (twice) ctx.screen.doubleTapXY(x, y) else ctx.screen.tapXY(x, y)

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String =
        refTarget(o, ctx.lastSnapshot) ?: o.argStr("target") ?: "${o["x"]},${o["y"]}"
}

internal fun refTarget(o: JsonObject, last: ScreenSnapshot?): String? = o.argStr("ref")?.let { ref ->
    last?.elements?.firstOrNull { it.ref == ref }?.name?.takeIf(String::isNotBlank) ?: ref
}

internal const val DESCRIBE_TAP = "Instead of ref+snapshotId: the element's visible text or accessible name, as shown on the screen. It must match exactly one element on the screen right now."
internal const val DESCRIBE_ROLE = "Optional with element: the element's role as shown in the element list (e.g. button, link, textbox), to tell same-named elements apart."
