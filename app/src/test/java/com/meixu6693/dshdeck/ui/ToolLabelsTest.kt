package com.meixu6693.dshdeck.ui

import com.meixu6693.dshdeck.core.assembly.harnessPhoneToolIndex
import com.meixu6693.dshdeck.i18n.ChineseTexts
import com.meixu6693.dshdeck.i18n.ResFileTexts
import com.meixu6693.dshdeck.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ToolLabelsTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun everyPhoneToolHasExactlyOneLocalizedLabel() {
        val tools = harnessPhoneToolIndex()
        val labels = ToolLabels(tools)
        assertEquals(14, tools.names.size)
        assertEquals(tools.names.map(tools::verb).toSet(), ToolLabels.LABELS.keys)
        assertEquals(tools.names.size, ToolLabels.LABELS.values.distinct().size)
        for (name in tools.names) {
            val label = checkNotNull(tools[name]?.label)
            assertEquals(name, label, labels.label(name))
        }
        UiText.source = ResFileTexts.english
        assertEquals("Tap", labels.label("phone_tap"))
        assertEquals("Open app", labels.label("phone_launch_app"))
        assertEquals("System command", labels.label("phone_system_command"))
        assertEquals("Ask for your OK", labels.label("request_confirmation"))
    }

    @Test fun unknownNamesAreNeverInterpretedAsLabels() {
        val labels = ToolLabels(harnessPhoneToolIndex())
        UiText.source = ResFileTexts.english
        assertEquals("unknown_tool_name", labels.label("unknown_tool_name"))
        assertEquals("点击", labels.label("点击"))
    }
}
