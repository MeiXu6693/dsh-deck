package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.safety.gate.gateTargetOf
import com.meixu6693.dshdeck.core.safety.gate.GateTarget
import com.meixu6693.dshdeck.core.model.Part
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import com.meixu6693.dshdeck.core.assembly.toolDispatcher
import com.meixu6693.dshdeck.core.assembly.allTools
import com.meixu6693.dshdeck.core.testing.SANDBOX_TOOLS

class ToolRiskTest {
    private fun phone(vararg verbs: String) = verbs.map { "phone_$it" }.toSet()

    private val writing = phone("tap", "scroll", "swipe", "type_text", "clear_text", "back", "press_key", "diagnose") + setOf(
        "phone_launch_app", "phone_share_text", "phone_share_audio", "phone_share_image", "phone_gesture", "phone_sms_login", "hand_to_user",
        "phone_set_alarm", "phone_set_timer", "phone_show_alarms", "phone_add_calendar_event", "phone_set_wheel",
        "phone_open_link", "phone_app_after_task",
    )
    private val sandbox = setOf("run_command", "read_file", "write_file", "search_files", "share_file", "view_image", "list_folder_files")
    private val names = allTools().map { it.name }

    @Test fun writingToolsDerivedFromRisk() {
        assertEquals(writing, names.filter { isWritingTool(it, JsonObject(emptyMap())) }.toSet())
    }

    @Test fun sandboxMembershipMatchesCatalog() {
        assertEquals(sandbox, names.filter(::isSandboxTool).toSet())
        assertEquals(sandbox, SANDBOX_TOOLS)
    }

    @Test fun onlyReadOnlyToolsCanRunInReadCalls() = runTest {
        val refused = writing + sandbox +
            setOf("phone_find", "phone_collect", "phone_dialog", "phone_run", "do_each", "phone_system_command", "phone_calendar_bulk_insert",
                "list_device_files", "copy_device_file", "search_device_files", "list_device_directory_hints", "update_device_directory_description",
                "wechat_send_owner")
        assertEquals(refused, allTools().filter { !it.readOnly }.map { it.name }.toSet())
        val d = toolDispatcher(FakeScreen(), deviceFiles = object : com.meixu6693.dshdeck.core.cap.devicefiles.DeviceFilesPort {
            override suspend fun search(query: com.meixu6693.dshdeck.core.workspace.DeviceFileSearchQuery): com.meixu6693.dshdeck.core.workspace.DeviceFileSearchResult = error("read call reached device files")
            override suspend fun list(path: String?, cursor: String?, limit: Int): com.meixu6693.dshdeck.core.cap.devicefiles.DeviceFilePage = error("read call reached device files")
            override suspend fun importFile(path: String, workspace: String): com.meixu6693.dshdeck.core.workspace.DeviceFileImport = error("read call reached device files")
        }, wechatOwner = com.meixu6693.dshdeck.core.cap.wechat.WechatOwnerPort {
            com.meixu6693.dshdeck.core.cap.wechat.WechatOwnerResult(com.meixu6693.dshdeck.core.cap.wechat.WechatOwnerResult.Status.Unavailable)
        })
        for (name in names) {
            val r = d.executeRead(Part.ToolCall("c", name, "{}")).content
            assertEquals(name, name in refused, r["error"] == JsonPrimitive("not_a_read"))
        }
    }

    @Test fun externalToolsDeclareHowTheirTargetIsJudged() {
        for (t in allTools()) assertEquals(t.name, t.risk == Risk.External, t.gateTarget != null || t.approvalRisk != null)
        assertEquals(phone("tap", "type_text", "press_key", "swipe", "scroll"),
            allTools().filter { it.risk == Risk.External }.map { it.name }.toSet())
    }

    @Test fun gateTargetsMatchPhoneActions() {
        val perVerb = mapOf("tap" to GateTarget.Tap, "type_text" to GateTarget.Enter, "press_key" to GateTarget.Key, "swipe" to GateTarget.Swipe, "scroll" to GateTarget.Swipe)
        val expected = perVerb.mapKeys { (name, _) -> "phone_$name" }
        for (t in allTools().map { it.name } + "do_steps" + "unknown") assertEquals(t, expected[t], gateTargetOf(t))
    }

    @Test fun everyToolHasAUniqueKnownName() {
        assertEquals(names.size, names.toSet().size)
    }
}
