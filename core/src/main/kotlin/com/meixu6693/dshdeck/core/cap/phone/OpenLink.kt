package com.meixu6693.dshdeck.core.cap.phone

import com.meixu6693.dshdeck.core.safety.gate.IrreversibleDetector
import com.meixu6693.dshdeck.core.prompt.Prompts
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.argStr
import com.meixu6693.dshdeck.core.tool.fail
import com.meixu6693.dshdeck.core.tool.str
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.meixu6693.dshdeck.core.tool.LinkPolicy
import com.meixu6693.dshdeck.core.screen.uistate.action
import com.meixu6693.dshdeck.core.screen.uistate.session

/** 只开放系统设置动作，打开后的每一步仍走正常检查。 */
internal object OpenLink : PhoneTool {
    override val verb = Verb.OpenLink
    override val batchable = true
    override val routable = true
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_open_link",
        Prompts.tool("phone_open_link", "settings_actions" to LinkPolicy.SETTINGS_ACTIONS.joinToString(), "app_details" to LinkPolicy.APP_DETAILS),
        mapOf(
            "action" to str("An Android settings action from the list above."),
            "uri" to str("Use package:<name> only for the app details action."),
        ), listOf("action"))

    override fun available(ctx: ToolContext) = ctx.phone.deepLinks

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val uri = a.str("uri", max = 2000)?.trim()
        val action = a.str("action")!!.trim()
        LinkPolicy.check(action, uri, null)?.let { return fail("invalid_link", it) }
        // 换了页面,之前被拒的付款申报就不是这次的了
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.openLink(action, uri, null))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        val s = ctx.session.peek()
        val pay = s?.let { IrreversibleDetector.paymentPage(it) }
        val hints = listOfNotNull((r.content["hint"] as? JsonPrimitive)?.content)
        return ToolExecution(JsonObject(r.content.filterKeys { it != "hint" } + buildMap {
            put("currentApp", s?.packageName?.let(::JsonPrimitive) ?: JsonNull)
            if (pay != null) put("paymentPage", JsonPrimitive(true))
            if (hints.isNotEmpty()) put("hint", JsonPrimitive(hints.joinToString(" ")))
        }), changed = r.changed)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("action")
}
