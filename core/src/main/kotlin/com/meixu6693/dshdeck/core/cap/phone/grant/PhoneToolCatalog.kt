package com.meixu6693.dshdeck.core.cap.phone.grant

/** 对外开放的手机操作各自对应一个能力组。交互确认和接管由会话单独控制。 */
object PhoneToolCatalog {
    private val groups = mapOf(
        "phone_observe" to PhoneCapabilityGroup.OBSERVE,
        "phone_list_elements" to PhoneCapabilityGroup.OBSERVE,
        "phone_list_apps" to PhoneCapabilityGroup.OBSERVE,
        "phone_tap" to PhoneCapabilityGroup.INPUT,
        "phone_type_text" to PhoneCapabilityGroup.INPUT,
        "phone_clear_text" to PhoneCapabilityGroup.INPUT,
        "phone_scroll" to PhoneCapabilityGroup.INPUT,
        "phone_swipe" to PhoneCapabilityGroup.INPUT,
        "phone_back" to PhoneCapabilityGroup.INPUT,
        "phone_press_key" to PhoneCapabilityGroup.INPUT,
        "phone_launch_app" to PhoneCapabilityGroup.LAUNCH_APP,
        "phone_system_command" to PhoneCapabilityGroup.SYSTEM_COMMAND,
    )

    internal val publicTools: Set<String> get() = groups.keys
    fun isPublic(tool: String): Boolean = tool in groups

    // Android Use 的授权窗口取图沿用观察权限，不加入公开工具目录。
    fun groupOf(tool: String): PhoneCapabilityGroup? =
        if (tool == "phone_screenshot") PhoneCapabilityGroup.OBSERVE else groups[tool]
}
