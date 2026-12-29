package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.run.RunId
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.testing.PromptSurface
import com.meixu6693.dshdeck.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PromptSurfaceTest {
    @Test fun phoneDefinitionsMatchTheRunningTurn() {
        val spec = RunSpec(RunId("catalog"), "check", "thread")
        val offered = harnessPhoneDispatcher(spec, FakeScreen()).offeredNow(all = true)
        val actual = PromptSurface.tools(offered.sortedBy { it.name })
        assertEquals(PromptSurface.tools(harnessPhoneToolSpecs().sortedBy { it.name }), actual)
        PromptSurface.check("tools", actual)
    }

    @Test fun feedbackFromTools() = runTest {
        PromptSurface.check("feedback-tools", PromptSurfaceFeedback.tools())
    }
}
