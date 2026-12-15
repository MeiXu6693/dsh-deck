package com.meixu6693.dshdeck.core.cap.phone.grant

/**
 * 工具名 → 能力组。名字与设计 §3 冻结的 13 个工具一致；未知工具返回 null（不参与授权）。
 * 工具名是 agent 唯一看到的契约，这里也是权限模型与工具的唯一边界。
 */
object PhoneToolCatalog {
    private val observe = setOf("phone_observe", "phone_screenshot", "phone_list_elements", "phone_list_apps")
    // MCP 上实际暴露的是 *_text 名字；旧名保留兼容，两个名字都必须落到同一组，
    // 否则 groupOf 返回 null，授权直接被跳过（PhoneToolCatalogCoverageTest 钉住这一点）。
    private val input = setOf(
        "phone_tap", "phone_type", "phone_type_text", "phone_clear", "phone_clear_text",
        "phone_scroll", "phone_swipe", "phone_back",
    )
    private val launch = setOf("phone_launch_app")
    private val command = setOf("phone_system_command")

    fun groupOf(tool: String): PhoneCapabilityGroup? = when (tool) {
        in observe -> PhoneCapabilityGroup.OBSERVE
        in input -> PhoneCapabilityGroup.INPUT
        in launch -> PhoneCapabilityGroup.LAUNCH_APP
        in command -> PhoneCapabilityGroup.SYSTEM_COMMAND
        else -> null
    }
}