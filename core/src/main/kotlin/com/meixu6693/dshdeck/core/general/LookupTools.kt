package com.meixu6693.dshdeck.core.general

import com.meixu6693.dshdeck.core.learn.knowledge.GuideView
import com.meixu6693.dshdeck.core.learn.knowledge.PERSONAL_KIND
import com.meixu6693.dshdeck.core.prompt.Prompts
import com.meixu6693.dshdeck.core.learn.skills.PersonalSkills
import com.meixu6693.dshdeck.core.tool.AgentTool
import com.meixu6693.dshdeck.core.tool.Args
import com.meixu6693.dshdeck.core.tool.Concurrency
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.tool.ToolDef
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.tool.fail
import com.meixu6693.dshdeck.core.tool.ok
import com.meixu6693.dshdeck.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 查技能(个人技能与插件技能);只读目录,有目录才提供。 */
internal object SkillSearch : AgentTool {
    override val verb = Verb.SkillSearch
    override val label = "查找技能"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("skill_search", Prompts.tool("skill_search"), mapOf("query" to query("Words for the kind of task, 1-200 characters.")), listOf("query"))

    override fun available(ctx: ToolContext) = ctx.config.skills != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        matches(ctx, a.str("query", max = 200)!!)
}

/** 读技能的正文或附件,含用户的个人技能。 */
internal object SkillRead : AgentTool {
    override val verb = Verb.SkillRead
    override val label = "查看技能"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("skill_read",
        Prompts.tool("skill_read"),
        mapOf(
            "name" to str("Skill name from skill_search or from a skill list given to you, optionally as personal:<name> or plugin:<id>/<name>."),
            "file_path" to FILE_PATH,
        ), listOf("name"))

    override fun available(ctx: ToolContext) = ctx.config.skills != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = read(a, ctx)
}

private fun query(description: String): JsonObject = buildJsonObject {
    put("type", "string"); put("description", description); put("minLength", 1); put("maxLength", 200)
}
private val FILE_PATH = str("Optional relative path of an attachment listed in files, for a plugin skill.")

private fun matches(ctx: ToolContext, query: String): ToolExecution {
    val found = ctx.config.skills!!.find(query)
    return ok {
        put("matches", JsonArray(found.map {
            buildJsonObject { put("name", it.name); put("display", it.display); put("kind", it.kind); put("description", it.description) }
        }))
    }
}

private fun read(a: Args, ctx: ToolContext): ToolExecution {
    val name = a.str("name", max = 200)!!
    val file = a.str("file_path", max = 500)
    val catalog = ctx.config.skills!!
    return when (val v = catalog.view(name, file)) {
        is GuideView.Failed -> fail(v.error, v.message)
        is GuideView.Found -> {
            ok {
                put("name", v.info.name); put("kind", v.info.kind); put("file", v.file)
                put("content", v.content); put("truncated", v.truncated)
                put("files", JsonArray(v.info.files.map(::JsonPrimitive)))
                // 个人技能的版本号:改写它(skill_save)时带上,中途被别处改过就对不上
                if (v.info.kind == PERSONAL_KIND && v.file == v.info.files.firstOrNull())
                    ctx.config.personalSkills?.get(v.info.name)?.let { put("version", PersonalSkills.version(it.markdown)) }
            }
        }
    }
}
