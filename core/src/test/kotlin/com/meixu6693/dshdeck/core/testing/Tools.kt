package com.meixu6693.dshdeck.core.testing

import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.assembly.knownTools
import com.meixu6693.dshdeck.core.run.RunId
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.vision.ImageOps
import com.meixu6693.dshdeck.core.cap.sandbox.SANDBOX
import com.meixu6693.dshdeck.core.tool.ToolIndex
import com.meixu6693.dshdeck.core.tool.Verb

/** 与运行中的手机会话使用同一注册、权限过滤和工具配置。 */
internal fun phoneDispatcher(
    screen: ScreenPort,
    inlineScreen: Boolean = false,
    adaptiveVision: Boolean = false,
    imageOps: ImageOps? = null,
    recordFrames: Boolean = false,
) = harnessPhoneDispatcher(
    RunSpec(RunId("phone"), "phone", "test"), screen,
    inlineScreen = inlineScreen, adaptiveVision = adaptiveVision, imageOps = imageOps, recordFrames = recordFrames,
)

/** 测试用:Deck 全部工具的声明。 */
internal val TOOLS: ToolIndex get() = knownTools()

/** 测试用:按工具名查它做的动作。 */
internal fun verb(name: String): Verb? = TOOLS.verb(name)

/** 测试用:沙箱一组的工具名。 */
internal val SANDBOX_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == SANDBOX }.toSet()

/** 测试用:不带调用的回复,就是交给用户的最终回答。 */
internal fun answerReply(text: String) =
    com.meixu6693.dshdeck.core.model.ModelReply(listOf(com.meixu6693.dshdeck.core.model.Part.Text(text)), com.meixu6693.dshdeck.core.model.StopReason.EndTurn, null)

/** 测试用:任务办成了,交出的回答是 [answer],没有核对出问题(核实过,或没有可核对的;来源另测)。 */
internal fun assertAnswered(answer: String, end: com.meixu6693.dshdeck.core.agent.TaskState) {
    val s = end as? com.meixu6693.dshdeck.core.agent.TaskState.Succeeded ?: throw AssertionError("not succeeded: $end")
    org.junit.Assert.assertEquals(answer, s.answer)
    org.junit.Assert.assertTrue("$end", !s.doubtful && s.unconfirmed.isEmpty())
}
