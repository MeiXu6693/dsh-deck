package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * DSH `settings/catalog` 的数据投影（原设置页删除后保留，供凭据仓库等非界面代码使用）。
 */

/** 一个 DSH settings 字段：path 是写回时的完整路径，secret 字段的值永远为空。 */
internal data class DshSettingField(
    val namespace: String,
    val revision: Int,
    val key: String,
    val path: List<String>,
    val title: String?,
    val type: String,
    val valueText: String?,
    val secret: Boolean,
    val set: Boolean,
    val choices: List<DshSettingChoice>,
) {
    val label: String get() = title?.takeIf { it.isNotBlank() } ?: key

    /** 只把 DSH 明确标成 enum/string/boolean 的字段做可编辑，其余只读展示。 */
    val writableType: Boolean get() = type == "enum" || type == "string" || type == "boolean"

    val booleanValue: Boolean get() = valueText == "true"

    /** 关键词命中 namespace、字段 key 或 title 任意一处即可。 */
    fun matches(keywords: List<String>): Boolean {
        if (keywords.isEmpty()) return true
        val ns = namespace.lowercase()
        val name = key.lowercase()
        val caption = title?.lowercase()
        return keywords.any { keyword ->
            val needle = keyword.trim().lowercase()
            needle.isNotEmpty() && (
                ns.contains(needle) || name.contains(needle) || caption?.contains(needle) == true
            )
        }
    }

    companion object {
        fun parse(namespace: String, revision: Int, json: JsonObject): DshSettingField? {
            val key = json.wireString("key")?.takeIf { it.isNotBlank() } ?: return null
            val path = json.wireStrings("path").ifEmpty { key.split(".") }
                .filter { it.isNotEmpty() }
            if (path.isEmpty()) return null
            val raw = json["value"]
            val valueText = (raw as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
            return DshSettingField(
                namespace = namespace,
                revision = revision,
                key = key,
                path = path,
                title = json.wireString("title")?.takeIf { it.isNotBlank() },
                type = json.wireString("type")?.lowercase() ?: "unknown",
                valueText = valueText,
                secret = json.wireBoolean("secret"),
                set = json.wireBoolean("set"),
                choices = (json["choices"] as? JsonArray)?.mapNotNull { element ->
                    val primitive = element as? JsonPrimitive ?: return@mapNotNull null
                    val text = primitive.contentOrNull ?: return@mapNotNull null
                    DshSettingChoice(text, primitive)
                }.orEmpty(),
            )
        }
    }
}

/** enum 的一个可选值；element 保留原始 JSON 类型，写回时不再二次转换。 */
internal data class DshSettingChoice(val value: String, val element: JsonElement)

/** `settings/catalog` 的解析结果：整体是否可写，加上扁平化的字段列表。 */
internal data class DshSettingsCatalog(
    val writable: Boolean,
    val fields: List<DshSettingField>,
    val namespaces: List<String> = emptyList(),
) {
    companion object {
        suspend fun load(control: HarnessHostControl): DshSettingsCatalog = parse(control.settingsCatalog())

        fun parse(json: JsonObject): DshSettingsCatalog {
            val namespaces = (json["namespaces"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val fields = namespaces.flatMap { namespace ->
                val name = namespace.wireString("namespace")?.takeIf { it.isNotBlank() }
                    ?: return@flatMap emptyList()
                val revision = namespace.wireInt("revision") ?: 0
                (namespace["fields"] as? JsonArray)
                    ?.mapNotNull { it as? JsonObject }
                    ?.mapNotNull { DshSettingField.parse(name, revision, it) }
                    .orEmpty()
            }
            val names = namespaces.mapNotNull { entry ->
                entry.wireString("namespace")?.takeIf { it.isNotBlank() }
            }
            return DshSettingsCatalog(json.wireBoolean("writable"), fields, names)
        }
    }
}

/** 缓存里的 JSON 还原成设置目录；结构不符时返回 null。 */
internal fun HarnessCatalogEntry.asDshSettingsCatalog(): DshSettingsCatalog? =
    (payload as? JsonObject)?.let { runCatching { DshSettingsCatalog.parse(it) }.getOrNull() }

/** 把宿主/IO 失败翻成一句话；没有信息时统一退回不可达提示。 */
internal fun harnessFailureText(failure: Throwable, unreachable: String): String = when {
    failure is java.io.IOException -> unreachable
    failure.message.isNullOrBlank() -> unreachable
    else -> failure.message!!.trim()
}
