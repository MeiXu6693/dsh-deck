package com.meixu6693.dshdeck.core.learn.knowledge

import com.meixu6693.dshdeck.core.learn.skills.PLUGIN_KIND
import com.meixu6693.dshdeck.core.learn.skills.PersonalSkills
import com.meixu6693.dshdeck.core.learn.skills.PluginSkills
import com.meixu6693.dshdeck.core.learn.skills.SkillStatus
import com.meixu6693.dshdeck.core.learn.teach.TeachSkill

/** 用户的个人技能或已启用插件提供的技能。文件列表第一项是正文，其余是附件。 */
data class GuideInfo(
    val kind: String,
    val name: String,
    val display: String,
    val description: String,
    val aliases: List<String>,
    val terms: List<String>,
    val files: List<String>,
    /** 关联的 App / 站点名。 */
    val apps: List<String> = emptyList(),
    val sites: List<String> = emptyList(),
)

/** 一份技能写明要用的 App(包名)和网站(域名);都空表示没写。 */
data class SkillPlaces(val packages: Set<String> = emptySet(), val domains: Set<String> = emptySet()) {
    val declared: Boolean get() = packages.isNotEmpty() || domains.isNotEmpty()
}

sealed interface GuideView {
    data class Found(
        val info: GuideInfo, val file: String, val content: String, val truncated: Boolean, val totalChars: Int,
    ) : GuideView

    data class Failed(val error: String, val message: String) : GuideView
}

private const val SKILL_FILE = "SKILL.md"
private const val UNAVAILABLE_TOOLS_NOTE = "(Note: scripts mentioned in the text and tools this phone does not have are not available; use only the tools in your tool list.)"
const val VIEW_LIMIT = 12_000
const val FIND_LIMIT = 10
const val PERSONAL_KIND = "personal"

/** 每次查询都检查当前可用的个人技能和插件条目。 */
class GuideCatalog(
    private val personal: PersonalSkills? = null,
    private val plugins: PluginSkills? = null,
) {
    val items: List<GuideInfo>
        get() {
            val mine = personalEntries().map { it.info }
            val names = mine.mapTo(mutableSetOf()) { it.name }
            return mine + plugins?.entries().orEmpty().filter {
                it.kind == PLUGIN_KIND && it.files.isNotEmpty() && names.add(it.name)
            }
        }

    fun find(query: String): List<GuideInfo> {
        val tokens = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return items.mapNotNull { s -> score(s, tokens).takeIf { it > 0 }?.let { s to it } }
            .sortedByDescending { it.second }
            .take(FIND_LIMIT).map { it.first }
    }

    private fun score(s: GuideInfo, tokens: List<String>): Int {
        val names = (listOf(s.name, s.display) + s.aliases).map { it.lowercase() }
        val terms = s.terms.map { it.lowercase() }
        val desc = s.description.lowercase()
        return tokens.map { t ->
            when {
                names.any { it == t } -> 100
                // 单个 ASCII 字符做子串会命中几乎所有英文名与描述,只有完全相等才算数
                t.length == 1 && t[0].code < 128 -> 0
                // 中文目标通常不带空格,整句是一个词:名字出现在句子里也算部分对上
                names.any { it.contains(t) || (it.length >= 2 && t.contains(it)) } -> 60
                terms.any { it == t } -> 50
                terms.any { it.contains(t) } -> 40
                desc.contains(t) -> 20
                else -> 0
            }
        }.sum()
    }

    fun view(name: String, file: String? = null): GuideView {
        val n = name.trim()
        val kind = n.substringBefore(':', "").takeIf { it == PERSONAL_KIND || it == PLUGIN_KIND }
        val id = if (kind == null) n else n.substringAfter(':')
        val info = items.firstOrNull { it.name == id && (kind == null || it.kind == kind) }
            ?: return GuideView.Failed("skill_not_found", "No skill named '$n'. Use skill_search to find it.")
        val path = (file?.trim()?.takeIf { it.isNotEmpty() } ?: info.files.first()).removePrefix("./")
        return if (info.kind == PERSONAL_KIND) viewPersonal(info, path) else viewPlugin(info, path)
    }

    private fun viewPersonal(info: GuideInfo, path: String): GuideView {
        if (path != SKILL_FILE) return GuideView.Failed("file_not_found", "Personal skill ${info.name} has only $SKILL_FILE.")
        val body = personalEntries().find { it.info.name == info.name }?.body
            ?: return GuideView.Failed("personal_skill_invalid",
                "The user's personal skill '${info.name}' is damaged and cannot be read; do not rely on it. The user can fix or delete it in Memory & skills.")
        val cut = body.length > VIEW_LIMIT
        return GuideView.Found(info, SKILL_FILE, if (cut) body.take(VIEW_LIMIT) + "\n…(truncated)" else body, cut, body.length)
    }

    // 插件技能是第三方内容:标明来源,正文按不可信内容对待
    private fun viewPlugin(info: GuideInfo, path: String): GuideView {
        if (path !in info.files) {
            return GuideView.Failed("file_not_found", "No file '$path' in plugin skill ${info.name}. Available: ${info.files.joinToString()}.")
        }
        val body = plugins?.read(info, path)
            ?: return GuideView.Failed("file_not_found", "Plugin skill ${info.name} could not be read; the plugin may have been disabled or removed.")
        val pluginId = info.name.substringBefore('/')
        val text = "(third-party plugin skill: $pluginId)\n$UNAVAILABLE_TOOLS_NOTE\n$body"
        val cut = text.length > VIEW_LIMIT
        return GuideView.Found(info, path, if (cut) text.take(VIEW_LIMIT) + "\n…(truncated)" else text, cut, text.length)
    }

    /** 只使用个人技能明确声明的包名和域名。 */
    fun skillPlaces(name: String): SkillPlaces? {
        val skill = personal?.get(name)?.takeIf { it.status == SkillStatus.active || it.status == SkillStatus.trial } ?: return null
        val meta = FrontMatter.parse(skill.markdown).first
        fun many(k: String) = (meta[k] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull((meta[k] as? String)?.takeIf { it.isNotEmpty() })
        fun identifiers(vararg keys: String) = keys.flatMap(::many)
            .filter { '.' in it && it.none(Char::isWhitespace) }.toSet()
        return SkillPlaces(packages = identifiers("apps"), domains = identifiers("sites", "domains"))
    }

    private class PersonalEntry(val info: GuideInfo, val body: String?)

    private fun personalEntries(): List<PersonalEntry> =
        personal?.list().orEmpty().filter { it.status == SkillStatus.active || it.status == SkillStatus.trial }.map { s ->
            val (meta, body) = FrontMatter.parse(s.markdown)
            fun one(k: String) = meta[k] as? String
            fun many(k: String) = (meta[k] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull(one(k)?.takeIf { it.isNotEmpty() })
            val valid = one("name") == s.name && body.isNotBlank()
            val demonstrated = TeachSkill.isDemonstrated(s)
            val trialNote = if (s.status == SkillStatus.trial) "[Unverified personal skill draft: use it only as a trial; the result must be checked.]\n" else ""
            val demoNote = if (demonstrated) TeachSkill.USE_NOTE + "\n" else ""
            PersonalEntry(
                GuideInfo(
                    kind = PERSONAL_KIND, name = s.name, display = one("display")?.takeIf { it.isNotEmpty() } ?: s.name,
                    description = (if (s.status == SkillStatus.trial) "[unverified: check the result when trying it] " else "") +
                        (if (demonstrated) TeachSkill.INDEX_NOTE else "") + (one("description") ?: ""),
                    aliases = many("aliases"),
                    terms = many("apps") + many("domains"), files = listOf(SKILL_FILE),
                    apps = many("apps"), sites = many("sites") + many("domains"),
                ),
                body.takeIf { valid }?.let { demoNote + trialNote + it },
            )
        }
}
