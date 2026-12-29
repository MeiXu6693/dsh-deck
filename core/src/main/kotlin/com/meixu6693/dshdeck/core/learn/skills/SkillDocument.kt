package com.meixu6693.dshdeck.core.learn.skills

import com.meixu6693.dshdeck.core.learn.knowledge.FrontMatter
import com.meixu6693.dshdeck.core.learn.memory.SensitiveFilter

object SkillDocument {
    /** 模型回复外面包着的代码块围栏去掉。 */
    fun stripFence(text: String): String {
        val t = text.trim()
        if (!t.startsWith("```")) return t
        return t.substringAfter('\n').removeSuffix("```").trim()
    }

    const val MAX_CHARS = 4000

    /**
     * 校验用户保存和手动教学的技能。通过时返回 null，否则返回错误码。
     * 名字合法、有描述、五个小节齐全、不超过 [MAX_CHARS] 字、反引号里的工具名都在 [toolNames] 里、敏感过滤不命中。
     */
    fun validate(md: String, toolNames: Set<String>): String? {
        val (meta, body) = FrontMatter.parse(md)
        val name = meta["name"] as? String
        if (name == null || !PersonalSkills.NAME.matches(name)) return "invalid_name"
        if ((meta["description"] as? String).isNullOrBlank()) return "missing_description"
        val headings = body.lines().filter { it.startsWith("## ") }
        if (SECTIONS.any { s -> headings.none { it.removePrefix("## ").trim().startsWith(s) } }) return "missing_section"
        if (md.length > MAX_CHARS) return "too_long"
        if (TOOL_MENTION.findAll(md).any { it.groupValues[1] !in toolNames }) return "unknown_tool"
        if (SensitiveFilter.hit(md) != null) return "sensitive"
        return null
    }
    val SECTIONS = listOf("入口", "步骤", "容易出错的地方", "怎样算办成", "什么时候停下交给用户")
    /** 反引号里形如工具名的标识符。 */
    private val TOOL_MENTION = Regex("`([a-z][a-z0-9_]*)`")
}
