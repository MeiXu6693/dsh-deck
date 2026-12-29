package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.run.RunId
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.testing.PromptSurface
import com.meixu6693.dshdeck.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSurfaceTest {
    @Test fun phoneDefinitionsMatchTheRunningTurn() {
        val spec = RunSpec(RunId("catalog"), "check", "thread")
        val offered = harnessPhoneDispatcher(spec, FakeScreen()).offeredNow(all = true)
        val actual = PromptSurface.tools(offered.sortedBy { it.name })
        assertEquals(PromptSurface.tools(harnessPhoneToolSpecs().sortedBy { it.name }), actual)
        PromptSurface.check("tools", actual)
    }

    @Test fun phoneAdviceMentionsOnlyOfferedActions() {
        val tools = harnessPhoneToolSpecs()
        val names = tools.map { it.name }.toSet()
        val action = Regex("""\b(?:phone_[a-z_]+|hand_to_user|request_confirmation|ask_user)\b""")
        for (tool in tools) {
            val text = tool.description + "\n" + tool.parametersJsonSchema
            val unknown = action.findAll(text).map { it.value }.toSet() - names
            assertTrue("unavailable in ${tool.name}: $unknown", unknown.isEmpty())
        }
    }

    @Test fun feedbackFromTools() = runTest {
        PromptSurface.check("feedback-tools", PromptSurfaceFeedback.tools())
    }
}
