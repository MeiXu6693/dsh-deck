package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.learn.knowledge.PERSONAL_KIND
import com.meixu6693.dshdeck.core.learn.knowledge.GuideCatalog
import com.meixu6693.dshdeck.core.learn.knowledge.GuideInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.meixu6693.dshdeck.core.tool.Verb

internal const val SKILL_INDEX_HEADER = "All skills you have, one line each (when one fits this task, read its full text with skill_read before acting on it):"

internal object GuideRecommender {
    fun id(info: GuideInfo) = "${info.kind}:${info.name}"
    fun line(info: GuideInfo) = "- ${id(info)}(${info.display}):${info.description}"

    fun index(catalog: GuideCatalog): String? {
        val skills = catalog.items.sortedBy { it.name }
        return if (skills.isEmpty()) null else skills.joinToString("\n", prefix = "$SKILL_INDEX_HEADER\n", transform = ::line)
    }

    /** skill_read 成功读了个人技能时给出技能名。 */
    fun viewedPersonal(verb: Verb?, content: JsonObject): String? {
        if (verb != Verb.SkillRead || content["ok"] != JsonPrimitive(true)) return null
        if ((content["kind"] as? JsonPrimitive)?.contentOrNull != PERSONAL_KIND) return null
        return (content["name"] as? JsonPrimitive)?.contentOrNull
    }
}
