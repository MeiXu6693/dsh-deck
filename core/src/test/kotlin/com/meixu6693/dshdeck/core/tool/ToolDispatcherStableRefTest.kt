package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.agent.AgentLoop
import com.meixu6693.dshdeck.core.agent.FakeModel
import com.meixu6693.dshdeck.core.safety.gate.IrreversibleDetector
import com.meixu6693.dshdeck.core.safety.gate.classify
import com.meixu6693.dshdeck.core.model.ModelReply
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.model.StopReason
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.meixu6693.dshdeck.core.assembly.toolDispatcher
import com.meixu6693.dshdeck.core.screen.uistate.interfaces

/** 每次读屏换下一份元素清单;端口编号每屏从 @e1 起,snapshotId 是 p1、p2…;同名元素位置不变。 */
private class ScriptedScreen(private vararg val screens: List<String>) : ScreenPort by FakeScreen() {
    val calls = mutableListOf<String>()
    val gestures = mutableListOf<List<Int>>()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        gestures += listOf(x1, y1, x2, y2)
        return result
    }
    var reads = 0
    var result: ActionResult = ActionResult.Ok()
    private fun build(i: Int) = ScreenSnapshot("p${i + 1}", "com.x", screens[minOf(i, screens.size - 1)].mapIndexed { n, name ->
        UiElement("@e${n + 1}", "button", name, 500, 100 + 200 * name.hashCode().mod(10), listOf(0, 0, 10, 10), null, true, false, false)
    }, 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = build(reads++)
    override suspend fun peek(): ScreenSnapshot = build(maxOf(0, reads - 1))
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { calls += "tapRef $ref $snapshotId"; return result }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { calls += "type $ref $snapshotId"; return result }
    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult { calls += "clear $ref $snapshotId"; return result }
}

class ToolDispatcherStableRefTest {
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c1", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.refOf(name: String) =
        this["elements"]!!.jsonArray.map { it.jsonObject }.single { it.s("name") == name }.s("ref")

    @Test fun observeShowsModelRefsAndSnapshotIds() = runTest {
        val s = ScriptedScreen(listOf("搜索", "返回"), listOf("新的", "搜索", "返回"))
        val d = toolDispatcher(s, stableRefs = true)
        val a = d.execute(call("phone_observe")).content
        val b = d.execute(call("phone_list_elements")).content
        assertEquals("p1", a.s("snapshotId")); assertEquals("p2", b.s("snapshotId"))
        assertEquals(a.refOf("搜索"), b.refOf("搜索"))
        assertEquals("@e3", b.refOf("新的"))
    }

    @Test fun tapTranslatesToPortRef() = runTest {
        val s = ScriptedScreen(listOf("搜索", "返回"), listOf("新的", "搜索", "返回"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        val r = d.execute(call("phone_tap", """{"ref":"@e2","snapshotId":"p2"}"""))
        // 模型的 @e2(返回)在端口第二屏是 @e3
        assertEquals(listOf("tapRef @e3 p2"), s.calls)
        assertEquals("true", r.content.s("ok"))
        assertNull(r.content["relocated"])
        assertNull(r.content["portRef"]) // 端口编号不给模型
        assertEquals("@e3", r.record.s("portRef"))
        assertEquals("p2", r.record.s("portSnapshotId"))
        d.execute(call("phone_type_text", """{"ref":"@e1","snapshotId":"p2","text":"x"}"""))
        d.execute(call("phone_clear_text", """{"ref":"@e1","snapshotId":"p2"}"""))
        assertEquals(listOf("tapRef @e3 p2", "type @e2 p2", "clear @e2 p2"), s.calls)
    }

    @Test fun olderSnapshotStillCurrentIsRelocated() = runTest {
        val s = ScriptedScreen(listOf("搜索", "返回"), listOf("新的", "搜索", "返回"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        val r = d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        assertEquals(listOf("tapRef @e2 p2"), s.calls)
        assertEquals("true", r.content.s("relocated"))
    }

    @Test fun staleRefReturnsStaleError() = runTest {
        val s = ScriptedScreen(listOf("搜索", "返回"), listOf("新的"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        for (args in listOf("""{"ref":"@e1","snapshotId":"p1"}""")) {
            val r = d.execute(call("phone_tap", args))
            assertEquals("ref_expired", r.content.s("error"))
            assertTrue("Read the screen again" in r.content.s("message"))
        }
        assertEquals("ref_expired", d.execute(call("phone_type_text", """{"ref":"@e2","snapshotId":"p1","text":"x"}""")).content.s("error"))
        assertTrue(s.calls.isEmpty())
    }

    @Test fun gateSeesModelRefsInTheirSnapshot() = runTest {
        val s = ScriptedScreen(listOf("发送", "返回"), listOf("新的", "发送", "返回"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")); d.execute(call("phone_observe"))
        val args = Json.parseToJsonElement("""{"ref":"@e1","snapshotId":"p2"}""").jsonObject
        val snap = d.interfaces.actionTarget(d.declared("phone_tap"), args).aimed
        assertNotNull(snap); assertEquals("p2", snap!!.snapshotId)
        assertEquals("发送", snap.elements.single { it.ref == "@e1" }.name)
        assertNotNull(IrreversibleDetector.classify("phone_tap", args, snap, d.interfaces.peek()))
        // 旧 snapshotId 但编号仍在最新一屏:按最新一屏判(真正点下去的是最新一屏里的它)
        val old = Json.parseToJsonElement("""{"ref":"@e1","snapshotId":"p1"}""").jsonObject
        assertTrue(d.interfaces.actionTarget(d.declared("phone_tap"), old).aimed!!.elements.any { it.name == "新的" })
        assertNotNull(IrreversibleDetector.classify("phone_tap", old, d.interfaces.actionTarget(d.declared("phone_tap"), old).aimed, d.interfaces.peek()))
    }

    @Test fun flagOffPassesRefsThrough() = runTest {
        val s = ScriptedScreen(listOf("搜索"))
        val d = toolDispatcher(s)
        assertEquals("p1", d.execute(call("phone_observe")).content.s("snapshotId"))
        val r = d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        assertEquals(listOf("tapRef @e1 p1"), s.calls)
        assertNull(r.record["portRef"])
        assertNull(r.record["portSnapshotId"])
    }

    @Test fun runRecordKeepsBothRefs() {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(mediaId: Int, png: ByteArray) {}
        }
        fun reply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
        val m = FakeModel(
            reply(Part.ToolCall("a", "phone_observe", "{}")),
            reply(Part.ToolCall("b", "phone_observe", "{}")),
            reply(Part.ToolCall("c", "phone_tap", """{"ref":"@e2","snapshotId":"p2"}""")),
            com.meixu6693.dshdeck.core.testing.answerReply("好了"),
        )
        val s = ScriptedScreen(listOf("搜索", "返回"), listOf("新的", "搜索", "返回"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(m, toolDispatcher(s, stableRefs = true), "BASE", sink = sink).run("看看")
        }
        val tap = events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "phone_tap" }
        val rec = Json.parseToJsonElement(tap.resultJson).jsonObject
        assertEquals("@e3", rec.s("portRef")); assertEquals("p2", rec.s("portSnapshotId"))
        assertFalse(m.requests.any { msgs -> msgs.any { msg -> msg.parts.any { it is Part.ToolResult && "portRef" in it.content } } })
    }

    @Test fun gateBlockedResultRecordsPortRef() {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(mediaId: Int, png: ByteArray) {}
        }
        fun reply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
        val m = FakeModel(
            reply(Part.ToolCall("a", "phone_observe", "{}")),
            reply(Part.ToolCall("b", "phone_observe", "{}")),
            reply(Part.ToolCall("c", "phone_tap", """{"ref":"@e1","snapshotId":"p2"}""")),
            com.meixu6693.dshdeck.core.testing.answerReply("没发"),
        )
        val s = ScriptedScreen(listOf("提交订单", "返回"), listOf("新的", "提交订单", "返回"))
        kotlinx.coroutines.runBlocking {
            AgentLoop(m, toolDispatcher(s, stableRefs = true), "BASE", sink = sink,
                confirmations = com.meixu6693.dshdeck.core.safety.gate.ConfirmationGate()).run("看看")
        }
        assertTrue(s.calls.isEmpty())
        val tap = events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "phone_tap" }
        val rec = Json.parseToJsonElement(tap.resultJson).jsonObject
        assertEquals("@e2", rec.s("portRef")); assertEquals("p2", rec.s("portSnapshotId"))
    }

    @Test fun ordinaryAdmissionKeepsTheSnapshotForItsCurrentStep() = runTest {
        val s = ScriptedScreen(listOf("搜索", "返回"), listOf("新的", "搜索", "返回"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe"))
        val r = withContext(PhoneCallAdmission("t", { true }, androidUse = false)) {
            d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        }
        assertEquals("true", r.content.s("ok"))
        assertEquals(listOf("tapRef @e1 p1"), s.calls)
    }

    @Test fun v3ElementTapResolvesAgainstFreshSnapshot() = runTest {
        val s = ScriptedScreen(
            listOf("搜索", "返回"),
            listOf("新的", "搜索", "返回"),
        )
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe")) // p1: 搜索=@e1
        val admission = PhoneCallAdmission("t", { true }, androidUse = true)
        val r = withContext(admission) {
            d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        }
        assertEquals("true", r.content.s("ok"))
        // Fresh p2 has 新的=@e1, 搜索=@e2; stable model id @e1 still names 搜索.
        assertEquals("@e2", r.record.s("portRef"))
        assertEquals(listOf("tapRef @e2 p2"), s.calls)
    }

    @Test fun v3GoneElementDoesNotDispatch() = runTest {
        val s = ScriptedScreen(
            listOf("搜索", "返回"),
            listOf("新的"),
        )
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe"))
        val admission = PhoneCallAdmission("t", { true }, androidUse = true)
        val r = withContext(admission) {
            d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        }
        assertEquals("ref_expired", r.content.s("error"))
        assertTrue(s.calls.isEmpty())
    }

    @Test fun oneElementActionNeverInvokesThePortTwiceOnFailure() = runTest {
        val s = ScriptedScreen(listOf("Send"))
        val d = toolDispatcher(s, stableRefs = true)
        d.execute(call("phone_observe"))
        s.result = ActionResult.Failed("ref_expired")
        val result = withContext(PhoneCallAdmission("t", { true }, androidUse = true)) {
            d.execute(call("phone_tap", """{"ref":"@e1","snapshotId":"p1"}"""))
        }
        assertEquals("ref_expired", result.content.s("error"))
        assertEquals(listOf("tapRef @e1 p2"), s.calls)
    }

    @Test fun lowerScreenScrollAvoidsBottomInsetWithoutReadingOrRetrying() = runTest {
        val screen = ScriptedScreen(listOf("List"))
        val d = toolDispatcher(screen)
        val window = AndroidUseMetadata("com.x", 0, 3, 1, "a", 1080, 2400, AndroidUseBounds(0, 0, 1080, 2400), "display:3:gen:1")
        withContext(PhoneCallAdmission("turn", { true }, window)) {
            for (y in listOf(666, 750)) {
                val result = d.execute(call("phone_scroll", """{"x":500,"y":$y,"direction":"down","amount":10}"""))
                assertNull(result.content["changed"])
                assertNull(result.content["effect"])
            }
        }
        assertEquals(2, screen.gestures.size)
        for ((x1, y1, x2, y2) in screen.gestures) {
            assertEquals(x1, x2)
            assertTrue(y1 in 1500..2159 && y2 in 240 until y1)
        }
        assertEquals(0, screen.reads)
    }

    @Test fun scrollUsesInnermostMatchingViewportOnlyUntilInputOrWindowChange() = runTest {
        val window = AndroidUseMetadata("com.x", 0, 3, 1, "a", 1080, 2400, AndroidUseBounds(0, 0, 1080, 2400), "display:3:gen:1")
        val screen = ScriptedScreen(listOf("List"))
        val port = object : ScreenPort by screen {
            override suspend fun snapshot(): ScreenSnapshot {
                val tree = screen.snapshot()
                val outer = tree.elements.single().copy(role = "ScrollView", scrollable = true, bounds = listOf(0, 0, 999, 999))
                val inner = outer.copy(ref = "@e2", name = "Inner", bounds = listOf(100, 300, 800, 800))
                return tree.copy(androidUseWindow = window, elements = listOf(outer, inner))
            }
        }
        val d = toolDispatcher(port)
        val request = call("phone_scroll", """{"x":500,"y":750,"direction":"down","amount":10}""")
        withContext(PhoneCallAdmission("turn", { true }, window)) {
            d.execute(call("phone_list_elements"))
            d.execute(request)
            d.execute(request)
            d.execute(call("phone_list_elements"))
        }
        withContext(PhoneCallAdmission("turn", { true }, window.copy(generation = 2))) {
            d.execute(request)
        }
        assertEquals(2, screen.reads)
        assertEquals(3, screen.gestures.size)
        val (_, from, _, to) = screen.gestures.first()
        assertTrue(from in 1500..1810 && to in 830 until from)
        for (gesture in screen.gestures.drop(1)) assertTrue(gesture[3] in 240..500)
    }

    @Test fun scrollStaysInsideTheSelectedDialogAndKeepsItsAxis() = runTest {
        val s = ScriptedScreen(listOf("List"))
        val d = toolDispatcher(s)
        val window = AndroidUseMetadata("com.x", 0, 3, 1, "a", 1000, 1000, AndroidUseBounds(2, 10, 180, 150), "display:3:gen:1")
        withContext(PhoneCallAdmission("turn", { true }, window)) {
            d.execute(call("phone_scroll", """{"x":15,"y":80,"direction":"down"}"""))
            d.execute(call("phone_scroll", """{"x":35,"y":12,"direction":"left"}"""))
            d.execute(call("phone_scroll", """{"x":500,"y":12,"direction":"left"}"""))
        }
        assertEquals(2, s.gestures.size)
        val (x1, y1, x2, y2) = s.gestures[0]
        assertTrue(x1 == 15 && x2 == 15 && y1 in 10..159 && y2 in 10 until y1)
        val (x3, y3, x4, y4) = s.gestures[1]
        assertTrue(y3 == 12 && y4 == 12 && x3 in 2..181 && x4 in (x3 + 1)..181)
        assertEquals(0, s.reads)
    }
}
