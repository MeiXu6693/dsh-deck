package com.meixu6693.dshdeck.core.cap.web

import com.meixu6693.dshdeck.core.screen.observation.Untrusted
import com.meixu6693.dshdeck.core.prompt.Prompts
import com.meixu6693.dshdeck.core.tool.ArgError
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.fail
import com.meixu6693.dshdeck.core.tool.failCode
import com.meixu6693.dshdeck.core.tool.int
import com.meixu6693.dshdeck.core.tool.ok
import com.meixu6693.dshdeck.core.tool.str
import kotlinx.serialization.json.put
import com.meixu6693.dshdeck.core.screen.uistate.lastSnapshot

private fun timeoutProp() = int("Time limit, 1000-$READ_SCRIPT_MAX_TIMEOUT_MS ms (default $READ_SCRIPT_DEFAULT_TIMEOUT_MS).", 1000, READ_SCRIPT_MAX_TIMEOUT_MS)

/** 读数据脚本跑在端口上;结果来自网页,交给模型时套不可信标记,也作为观察交给核查。 */
private suspend fun readScript(ctx: ToolContext, code: String, timeoutMs: Int): ToolExecution {
    val r = try {
        ctx.web!!.evaluate(code, timeoutMs.toLong())
    } catch (e: WebTabCrashed) {
        return failCode("tab_crashed")
    } catch (e: WebTabHandedOver) {
        return failCode("handed_over")
    } catch (e: WebDialogOpen) {
        return failCode(DIALOG_OPEN)
    }
    val url = ctx.lastSnapshot?.web?.url
    return when (r) {
        is EvalJs.Failed -> fail(r.error, r.message)
        is EvalJs.Ok -> ok {
            put("result", Untrusted.wrap(r.json))
            put("truncated", r.truncated)
            if (r.fresh) put("state", "new")
        }.observing(webRead("网页数据脚本的结果(${url ?: "当前网页"})\n${r.json}", url))
    }
}

/** 读数据脚本:在当前页面的读取世界里只读地跑(真实 DOM、同源 GET);要动页面走动作工具。 */
internal object EvaluateJs : WebTool {
    override val verb = Verb.EvaluateJs
    override val label = "读取网页数据"
    override val risk = Risk.Read
    override val def = ToolDef("web_evaluate_js",
        Prompts.tool("web_evaluate_js", "result_max" to EVAL_RESULT_MAX_CHARS, "default_seconds" to READ_SCRIPT_DEFAULT_TIMEOUT_MS / 1000),
        mapOf(
            "script" to str("JavaScript, 1-$EVAL_SCRIPT_MAX_CHARS characters: one expression (e.g. `document.title`), or the body of an async function that returns the result."),
            "timeoutMs" to timeoutProp(),
        ),
        listOf("script"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val script = a.str("script", max = EVAL_SCRIPT_MAX_CHARS)!!
        PageScriptProtocol.codeProblem(script)?.let { throw ArgError("script", it) }
        val timeout = a.int("timeoutMs", 1000, READ_SCRIPT_MAX_TIMEOUT_MS) ?: READ_SCRIPT_DEFAULT_TIMEOUT_MS
        return readScript(ctx, script, timeout)
    }
}
