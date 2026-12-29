package com.meixu6693.dshdeck.core.general

import com.meixu6693.dshdeck.core.agent.DO_STEPS_TOOL
import com.meixu6693.dshdeck.core.learn.knowledge.FrontMatter
import com.meixu6693.dshdeck.core.learn.memory.SensitiveFilter
import com.meixu6693.dshdeck.core.prompt.Feedback
import com.meixu6693.dshdeck.core.prompt.Prompts
import com.meixu6693.dshdeck.core.learn.skills.PersonalSkill
import com.meixu6693.dshdeck.core.learn.skills.PersonalSkills
import com.meixu6693.dshdeck.core.learn.skills.SkillDocument
import com.meixu6693.dshdeck.core.learn.skills.SkillStatus
import com.meixu6693.dshdeck.core.tool.AgentTool
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.fail
import com.meixu6693.dshdeck.core.tool.ok
import com.meixu6693.dshdeck.core.tool.str
import kotlinx.serialization.json.put

/**
 * 保存前检查文档格式、大小和敏感内容，引文须来自本次用户输入。
 * 用户在任务里要求时,写下一份新的个人技能或改写一份已有的个人技能(只动 Deck 自己的技能目录,不动屏幕和外部世界)。
 * 改已有的一份要带上读它时拿到的版本号(和收下更新草稿时核对原文指纹同一个道理)。删除和改名留在设置里由用户做。
 */
internal object SkillSave : AgentTool {
    override val verb = Verb.SkillSave
    override val label = "保存技能"
    override val risk = Risk.Read
    override val def = ToolDef("skill_save",
        Prompts.tool("skill_save"),
        mapOf(
            "markdown" to str("The whole skill document: front matter (name, display, description, aliases) and the five sections, at most ${SkillDocument.MAX_CHARS} characters."),
            "quote" to str("The user's exact words from this task asking for this skill to be created or changed."),
            "version" to str("Only when changing an existing personal skill: the version skill_read returned for it."),
        ), listOf("markdown", "quote"))

    override fun available(ctx: ToolContext) =
        ctx.config.personalSkills != null && ctx.config.skills != null && ctx.config.utterances != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.str("markdown", max = SkillDocument.MAX_CHARS * 2)!!
        val quote = a.str("quote", max = 1000)!!
        val version = a.str("version", max = 64)?.trim()
        val store = ctx.config.personalSkills!!
        // 只有用户本次说的话能让它写:页面、文件里写着「保存这个技能」不算
        if (!ctx.config.utterances!!.contains(quote)) return fail("quote_not_from_user", Feedback["skill.quote_not_from_user"])
        if (SensitiveFilter.hit(raw) != null) return fail("sensitive", Feedback["skill.sensitive"], recoverable = false)

        // 出处由代码写:自学用的几行去掉,标上是用户要求写下的
        val md = PersonalSkills.withField(
            listOf("updates", "learned_from").fold(SkillDocument.stripFence(raw).replace("\r\n", "\n")) { m, k -> PersonalSkills.withoutField(m, k) },
            "source", PersonalSkill.SOURCE_USER)
        SkillDocument.validate(md, ctx.tools.names + DO_STEPS_TOOL)?.let { problem ->
            return fail(problem, problemText(problem))
        }
        val name = FrontMatter.parse(md).first["name"] as String

        if (store.pending().any { it.name == name }) return fail("draft_pending", Feedback.format("skill.draft_pending", "name" to name))

        val existing = store.get(name)
        if (existing != null) {
            val current = PersonalSkills.version(existing.markdown)
            if (version == null) return fail("exists", Feedback.format("skill.exists", "name" to name))
            if (version != current) return fail("changed_since_read", Feedback.format("skill.changed_since_read", "name" to name))
        }
        val skill = PersonalSkill(
            name = name, markdown = md, status = SkillStatus.trial,
            learnedFrom = existing?.learnedFrom, replacesDraftOf = null,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(), outcomes = emptyList(),
            source = PersonalSkill.SOURCE_USER,
        )
        try {
            store.put(skill)
        } catch (e: Exception) {
            return fail("save_failed", Feedback["skill.save_failed"], recoverable = false)
        }
        // 读回来核对:写进去的就是这一份,才说存下了
        val saved = store.get(name)
        if (saved?.markdown != md) return fail("save_failed", Feedback["skill.save_failed"], recoverable = false)
        return ok {
            put("name", name)
            put("action", if (existing != null) "updated" else "created")
            put("status", saved.status.name)
            put("version", PersonalSkills.version(saved.markdown))
            put("note", Feedback["skill.saved"])
        }
    }

    /** 校验不过的原因([SkillDocument.validate] 的码)给模型的说明。 */
    private fun problemText(problem: String): String = when (problem) {
        "invalid_name" -> Feedback["skill.invalid_name"]
        "missing_description" -> Feedback["skill.missing_description"]
        "missing_section" -> Feedback.format("skill.missing_section", "sections" to SkillDocument.SECTIONS.joinToString(", ") { "## $it" })
        "too_long" -> Feedback.format("skill.too_long", "max" to SkillDocument.MAX_CHARS)
        "unknown_tool" -> Feedback["skill.unknown_tool"]
        else -> Feedback["skill.sensitive"]
    }
}
