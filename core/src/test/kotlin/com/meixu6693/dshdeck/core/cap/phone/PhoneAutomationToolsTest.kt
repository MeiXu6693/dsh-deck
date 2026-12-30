package com.meixu6693.dshdeck.core.cap.phone

import com.meixu6693.dshdeck.core.testing.phoneDispatcher
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.FakeScreen
import com.meixu6693.dshdeck.core.run.record.Redactor
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.SystemCommandResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAutomationToolsTest {
    @Test fun commandUsesSystemPortAndRedactsArguments() = runTest {
        var command = ""
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun systemCommand(c: String): SystemCommandResult {
                command = c; return SystemCommandResult(0, "shell")
            }
        }
        val dispatcher = phoneDispatcher(screen)
        val cmd = PhoneCommand.execute(Args(PhoneCommand.def, Json.parseToJsonElement("""{"command":"pm list packages"}""").jsonObject), dispatcher.ctx)
        assertEquals("pm list packages", command)
        assertTrue(cmd.content["output"]!!.jsonPrimitive.content.contains("shell"))
        assertFalse(Redactor.args(Verb.PhoneCommand, """{"command":"echo private"}""", false).contains("private"))
    }
}
