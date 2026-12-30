package com.meixu6693.dshdeck.core.prompt

import com.meixu6693.dshdeck.core.assembly.harnessPhoneToolIndex
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 提示词中的工具名必须和当前工具表一致。 */
class ToolNamesInTextTest {
    private val root = File("src/main/resources/prompts")
    private val known = harnessPhoneToolIndex().names
    private val removed = setOf(
        "do_each", "end_not_done", "handle_obstacle", "history_read", "ask_user", "view_user_screen",
        "view_past_screens", "find_visually", "wechat_send_owner", "list_device_files", "list_folder_files",
        "knowledge_search", "knowledge_read", "run_bundled_script", "run_script",
        "find_skills", "skill_view", "report_barrier", "report_failure", "request_input",
        "user_takeover", "recall_screenshot", "dump_elements", "locate_on_screen",
        "screen_description", "check_screen",
    ) + known.filter { it.startsWith("phone_") }.map { it.removePrefix("phone_") }
    private val prefixed = Regex("(?<![A-Za-z0-9_{.=&/-])(?:phone|web|browser)_[a-z0-9_]*[a-z0-9](?![A-Za-z0-9_])")
    private val word = Regex("(?<![A-Za-z0-9_`{.=&/-])[a-z][a-z0-9]*(?:_[a-z0-9]+)+(?![A-Za-z0-9_`}])")
    private val ticked = Regex("`([a-z][a-z0-9_]*)`")

    @Test fun everyToolMentionIsARegisteredTool() {
        val bad = mutableListOf<String>()
        for (f in root.walkTopDown().filter { it.isFile && it.extension in setOf("md", "json") }) {
            val raw = f.readText()
            // Feedback keys are identifiers, not part of the prompt sent to the model.
            val text = if (f.parentFile == File(root, "feedback") && f.extension == "md" &&
                f.nameWithoutExtension in Feedback.FILES) {
                val entries = Feedback.parse(raw)
                assertTrue(f.path, entries.isNotEmpty())
                entries.joinToString("\n") { it.second }
            } else raw
            val mentions = prefixed.findAll(text).map { it.value } +
                word.findAll(text).map { it.value }.filter { it in removed } +
                ticked.findAll(text).map { it.groupValues[1] }.filter { it in removed }
            mentions.filter { it !in known }.distinct().forEach { bad += "${f.path}: $it" }
        }
        assertTrue("tool names that are not registered:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
