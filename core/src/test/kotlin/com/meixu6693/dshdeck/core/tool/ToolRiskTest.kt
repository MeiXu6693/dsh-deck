package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.safety.gate.gateTargetOf
import com.meixu6693.dshdeck.core.safety.gate.GateTarget
import com.meixu6693.dshdeck.core.model.Part
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import com.meixu6693.dshdeck.core.testing.phoneDispatcher
import com.meixu6693.dshdeck.core.assembly.HarnessPhoneTools

class ToolRiskTest {
    private fun phone(vararg verbs: String) = verbs.map { "phone_$it" }.toSet()

    private val writing = phone("tap", "scroll", "swipe", "type_text", "clear_text", "back", "press_key", "launch_app") + "hand_to_user"
    private val reads = phone("observe", "list_apps", "list_elements") + "request_confirmation"
    private val tools = HarnessPhoneTools.all
    private val names = tools.map { it.name }

    @Test fun writingToolsDerivedFromRisk() {
        val d = phoneDispatcher(FakeScreen())
        assertEquals(writing, names.filter(d::writesScreen).toSet())
        assertEquals(reads, tools.filter { it.readOnly }.map { it.name }.toSet())
        assertEquals(setOf("phone_system_command"), names.toSet() - reads - writing)
        assertEquals(setOf("phone_system_command"), names.filter(d::offScreen).toSet())
    }

    @Test fun onlyReadOnlyToolsCanRunInReadCalls() = runTest {
        val refused = writing + "phone_system_command"
        val d = phoneDispatcher(FakeScreen())
        for (name in names) {
            val r = d.executeRead(Part.ToolCall("c", name, "{}")).content
            assertEquals(name, name in refused, r["error"] == JsonPrimitive("not_a_read"))
        }
    }

    @Test fun externalToolsDeclareHowTheirTargetIsJudged() {
        for (t in tools) assertEquals(t.name, t.risk == Risk.External, t.gateTarget != null || t.approvalRisk != null)
        assertEquals(phone("tap", "type_text", "press_key", "swipe", "scroll"),
            tools.filter { it.risk == Risk.External }.map { it.name }.toSet())
    }

    @Test fun gateTargetsMatchPhoneActions() {
        val perVerb = mapOf("tap" to GateTarget.Tap, "type_text" to GateTarget.Enter, "press_key" to GateTarget.Key, "swipe" to GateTarget.Swipe, "scroll" to GateTarget.Swipe)
        val expected = perVerb.mapKeys { (name, _) -> "phone_$name" }
        for (t in tools.map { it.name } + "do_steps" + "unknown") assertEquals(t, expected[t], gateTargetOf(t))
    }

    @Test fun everyToolHasAUniqueKnownName() {
        assertEquals(names.size, names.toSet().size)
    }
}
