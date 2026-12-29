package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.model.ModelReply
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.model.StopReason
import com.meixu6693.dshdeck.core.tool.FakeScreen
import com.meixu6693.dshdeck.core.cap.web.FakeWebPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import com.meixu6693.dshdeck.core.assembly.toolDispatcher

class AgentLoopWebPromptTest {
    private var n = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("w${++n}", name, args)
    private fun reply(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private fun go(url: String) = reply(call("web_navigate", """{"url":"$url"}"""))
    private val finish get() = com.meixu6693.dshdeck.core.testing.answerReply("ok")

    private suspend fun run(task: String, vararg script: ModelReply, web: FakeWebPort? = FakeWebPort()): FakeModel {
        val m = FakeModel(*script)
        AgentLoop(m, toolDispatcher(FakeScreen(), web = web), "BASE").run(task)
        return m
    }

    @Test fun webPromptOnlyWhenWebAvailable() = runTest {
        val groups = { offered: Set<String> -> com.meixu6693.dshdeck.core.capability.PromptEnv(offered, false).gate(SystemPrompt.read("groups")) }
        val phone = SystemPrompt.read("phone").lines().filterNot { "<!-- needs: phone_open_link -->" in it || "<!-- needs: phone_find_visually -->" in it || "<!-- needs: phone_sms_login -->" in it }.joinToString("\n")
        val web = SystemPrompt.read("web").lines().filterNot { "<!-- needs: share_file -->" in it }.joinToString("\n")
        // 两组都收着:只有入口一段和选渠道一段
        val collapsed = run("t", finish)
        val entries = groups(setOf("phone_launch_app", "phone_set_alarm", "web_read_page", "web_navigate"))
        assertEquals("BASE\n\n$entries\n\n" + SystemPrompt.read("channels"), collapsed.system)
        // 打开网页、再打开 App:两组都展开,段落按固定的先后
        val withWeb = run("t", go("https://shop.example.com/a"), reply(call("phone_launch_app", """{"package":"com.x"}""")), finish)
        assertEquals("BASE\n\n$entries\n\n" + SystemPrompt.read("channels") + "\n\n" + SystemPrompt.read("handover") + "\n\n" + phone + "\n\n" + web, withWeb.system)
        val phoneOnly = run("t", reply(call("phone_launch_app", """{"package":"com.x"}""")), finish, web = null)
        assertEquals("BASE\n\n" + groups(setOf("phone_launch_app", "phone_set_alarm")) + "\n\n" + SystemPrompt.read("handover") + "\n\n" + phone, phoneOnly.system)
    }
}
