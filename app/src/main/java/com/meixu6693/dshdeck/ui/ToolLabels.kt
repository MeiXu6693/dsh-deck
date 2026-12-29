package com.meixu6693.dshdeck.ui

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.core.tool.ToolIndex
import com.meixu6693.dshdeck.core.tool.Verb

/** Display names follow the actions in the running phone catalog. */
class ToolLabels(private val tools: ToolIndex) {
    fun label(tool: String): String {
        val info = tools[tool] ?: return tool
        return LABELS[info.verb]?.let { tr(it) } ?: info.label ?: tool
    }

    companion object {
        internal val LABELS = mapOf(
            Verb.HandToUser to R.string.tool_takeover,
            Verb.RequestConfirmation to R.string.tool_confirm,
            Verb.ListApps to R.string.tool_list_apps,
            Verb.LaunchApp to R.string.tool_open_app,
            Verb.PhoneCommand to R.string.tool_shell,
            Verb.Observe to R.string.tool_observe,
            Verb.ListElements to R.string.tool_list_elements,
            Verb.Back to R.string.tool_back,
            Verb.PressKey to R.string.tool_press_key,
            Verb.Scroll to R.string.tool_scroll,
            Verb.Swipe to R.string.tool_swipe,
            Verb.Tap to R.string.tool_tap,
            Verb.TypeText to R.string.tool_type,
            Verb.ClearText to R.string.tool_clear,
        )
    }
}
