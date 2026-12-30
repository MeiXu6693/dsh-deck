package com.meixu6693.dshdeck.core.cap.phone

import com.meixu6693.dshdeck.core.screen.observation.Untrusted
import com.meixu6693.dshdeck.core.prompt.Feedback
import com.meixu6693.dshdeck.core.prompt.Prompts
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.meixu6693.dshdeck.core.screen.uistate.screen

/** Android shell 身份命令；与沙箱进程的命令入口分开。 */
internal object PhoneCommand : PhoneTool {
    /** 连着失败这么多次就提醒别再换着写法试。 */
    private const val REPEATED_FAILURES = 2
    override val verb = Verb.PhoneCommand
    override val risk = Risk.Write
    override val offScreen = true
    override val label = "系统命令"
    override val def = ToolDef("phone_system_command", Prompts.tool("phone_system_command"), mapOf(
        "command" to str("Android shell command. DECK_DISPLAY_ID is the current task's virtual display ID."),
    ), listOf("command"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val command = a.str("command", max = 4_000)!!
        val phone = ctx.phone
        val purpose = CommandSteer.purpose(command)
        // 已提醒过还在用 shell 点、打字、按键、启动,或用 shell 分享文字:不执行,只说该用哪个工具
        if (CommandSteer.refuses(purpose, phone.commandSteered)) return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "use_phone_tool")
            put("hint", Feedback.format("system_command.refused", "use" to Feedback[purpose!!.feedbackKey]))
        })
        val result = ctx.screen.systemCommand(command) ?: return fail("no_app_open")
        phone.commandFailures = if (result.exitCode == 0) 0 else phone.commandFailures + 1
        if (purpose != null) phone.commandSteered = true
        // 模仿专门工具的命令、连着失败的命令:第一次提醒换回专门工具,照样执行
        val hints = listOfNotNull(
            purpose?.let { Feedback[it.feedbackKey] },
            Feedback["system_command.failed_again"].takeIf { phone.commandFailures >= REPEATED_FAILURES },
        )
        return ToolExecution(buildJsonObject {
            put("ok", result.exitCode == 0); put("exitCode", result.exitCode)
            put("output", Untrusted.wrapWithin(result.output, 65_536))
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        })
    }
}

private fun fail(error: String) = ToolExecution(buildJsonObject { put("ok", false); put("error", error) })
