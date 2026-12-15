package com.meixu6693.dshdeck.harness

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 凭据在页面上的分组；声明顺序就是展示顺序。 */
internal enum class CredentialScope(val label: String) {
    Models("模型服务"),
    WebSearch("网页搜索"),
    Plugins("插件"),
    Other("其他"),
}

/** DSH `settings` 里一个 secret 字段的定位信息；写回用，值本身从不读取。 */
internal data class CredentialSecretField(
    val namespace: String,
    val path: List<String>,
    val revision: Int,
)

/**
 * 一条凭据的只读状态：[ref] 来自凭据服务，[secretField] 来自 settings 的 secret 字段，
 * 两者至多有一个；[name]、[configured] 和 [source] 都由 DSH 给出。
 */
internal data class CredentialRow(
    val name: String,
    val scope: CredentialScope,
    val ref: String?,
    val configured: Boolean,
    val source: String?,
    val writable: Boolean,
    val secretField: CredentialSecretField? = null,
    val detail: String? = null,
) {
    /** 稳定的行标识（测试用），不代表 DSH 的引用。 */
    val key: String get() = ref ?: secretField?.let { "${it.namespace}.${it.path.joinToString(".")}" } ?: name
}

/** 页面一次读取的全部状态；[problems] 是某个数据源失败时的提示，其他行仍然可用。 */
internal data class CredentialsSnapshot(
    val rows: List<CredentialRow>,
    val problems: List<String> = emptyList(),
) {
    /** 按「模型服务 / 网页搜索 / 插件 / 其他」分组，空组不出现。 */
    fun groups(): List<Pair<CredentialScope, List<CredentialRow>>> =
        CredentialScope.values().mapNotNull { scope ->
            rows.filter { it.scope == scope }.takeIf { it.isNotEmpty() }?.let { scope to it }
        }
}

/** 凭据服务 `describe` 的一行；值永远不在返回里。 */
internal data class CredentialState(
    val ref: String,
    val configured: Boolean,
    val source: String?,
    val writable: Boolean,
) {
    companion object {
        fun parseRows(json: JsonObject): List<CredentialState> =
            (json["credentials"] as? JsonArray).orEmpty().mapNotNull { element ->
                val entry = element as? JsonObject ?: return@mapNotNull null
                val ref = entry.wireString("ref")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                CredentialState(
                    ref = ref,
                    configured = entry.wireBoolean("configured"),
                    source = entry.wireString("source")?.takeIf { it.isNotBlank() },
                    writable = entry.wireBoolean("writable"),
                )
            }
    }
}

/**
 * 「密钥与凭据」的数据层：只读目录 + 写入/清除。
 *
 * 三个来源都来自 DSH 自己：settings 目录里的 secret 字段、provider 目录里的 credential ref、
 * 以及宿主控制通道的 credentials/list。这里不缓存值，也不把值写进日志或界面状态。
 */
internal object HarnessCredentialsRepository {
    suspend fun load(control: HarnessHostControl): CredentialsSnapshot {
        val problems = mutableListOf<String>()

        val settings = attempt(problems, "无法读取 DSH 设置目录") {
            DshSettingsCatalog.parse(control.settingsCatalog())
        }
        val providers = attempt(problems, "无法读取 DSH 服务商目录") {
            HarnessProviderCatalog.load(control)
        }

        val refs = providers?.routes.orEmpty()
            .mapNotNull { route -> route.credentialRef?.takeIf { it.isNotBlank() } }
            .distinct()
        val states = attempt(problems, "无法读取 DSH 凭据状态") {
            CredentialState.parseRows(control.credentialsList(refs))
        }.orEmpty()

        val statesByRef = states.associateBy { it.ref }
        val rows = mutableListOf<CredentialRow>()
        val seenRefs = mutableSetOf<String>()

        providers?.routes.orEmpty()
            .filter { !it.credentialRef.isNullOrBlank() }
            .groupBy { it.credentialRef.orEmpty() }
            .toSortedMap()
            .forEach { (ref, routes) ->
                seenRefs += ref
                val state = statesByRef[ref]
                val credential = routes.mapNotNull { it.credential }.firstOrNull()
                rows += CredentialRow(
                    name = routes.joinToString(" / ") { it.name },
                    scope = CredentialScope.Models,
                    ref = ref,
                    configured = state?.configured ?: credential?.configured ?: routes.any { it.configured },
                    source = state?.source ?: credential?.source,
                    writable = state?.writable ?: credential?.writable ?: true,
                    detail = routes.map { it.id }.distinct().joinToString(" / ").takeIf { it.isNotBlank() },
                )
            }

        states.filter { seenRefs.add(it.ref) }.forEach { state ->
            rows += CredentialRow(
                name = credentialRefLabel(state.ref),
                scope = CredentialScope.Models,
                ref = state.ref,
                configured = state.configured,
                source = state.source,
                writable = state.writable,
                detail = state.ref,
            )
        }

        val settingsCatalog = settings
        if (settingsCatalog != null) {
            settingsCatalog.fields.filter { it.secret }.forEach { field ->
                rows += CredentialRow(
                    name = field.label,
                    scope = classifyCredential(field.namespace, field.key, field.title),
                    ref = null,
                    configured = field.set,
                    source = null,
                    writable = settingsCatalog.writable,
                    secretField = CredentialSecretField(field.namespace, field.path, field.revision),
                    detail = "${field.namespace}.${field.key}",
                )
            }
        }

        return CredentialsSnapshot(
            rows = rows.sortedWith(compareBy<CredentialRow>({ it.scope.ordinal }, { !it.configured }, { it.name.lowercase() })),
            problems = problems,
        )
    }

    /** 写入一条密钥；值只交给宿主，不在本地保存或回显。 */
    suspend fun set(control: HarnessHostControl, row: CredentialRow, value: String) {
        require(value.isNotEmpty()) { "凭据不能为空" }
        val field = row.secretField
        if (field != null) {
            control.writeSettingPath(field.namespace, field.path, JsonPrimitive(value), field.revision)
            return
        }
        val ref = row.ref ?: error("这条凭据没有可写入的引用")
        control.credentialsSet(ref, value)
    }

    /**
     * 清除一条密钥：settings 字段写空字符串，凭据服务走 delete。
     * 两种方式都只传位置，不传旧值。
     */
    suspend fun clear(control: HarnessHostControl, row: CredentialRow) {
        val field = row.secretField
        if (field != null) {
            control.writeSettingPath(field.namespace, field.path, JsonPrimitive(""), field.revision)
            return
        }
        val ref = row.ref ?: return
        control.credentialsDelete(ref)
    }

    private suspend fun <T> attempt(
        problems: MutableList<String>,
        fallback: String,
        block: suspend () -> T,
    ): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        problems += failure.message?.takeIf { it.isNotBlank() } ?: fallback
        null
    }
}

/** `OPENCODE_API_KEY` 这类引用的人话名字；只在 DSH 没给服务商名时兜底。 */
internal fun credentialRefLabel(ref: String): String {
    val base = ref.removeSuffix("_API_KEY").removeSuffix("_KEY").removeSuffix("_TOKEN").removeSuffix("_SECRET")
    val words = base.split('_', '-', '.').filter { it.isNotBlank() }
    if (words.isEmpty()) return ref
    return words.joinToString(" ") { word ->
        word.lowercase().replaceFirstChar { char -> char.uppercase() }
    }
}

private val MODEL_CREDENTIAL_HINTS = listOf("llm", "provider", "model", "api-key", "apikey", "credential")
private val SEARCH_CREDENTIAL_HINTS = listOf("search", "tavily", "serper", "exa", "brave", "jina", "firecrawl", "perplexity", "bing")
private val PLUGIN_CREDENTIAL_HINTS = listOf("plugin", "mcp", "extension", "market", "index")

/** 用 namespace/key/title 归类；只影响页面分组，不改变凭据的写回方式。 */
internal fun classifyCredential(namespace: String, key: String, title: String?): CredentialScope {
    val text = listOf(namespace, key, title.orEmpty()).joinToString(" ").lowercase()
    return when {
        MODEL_CREDENTIAL_HINTS.any { text.contains(it) } -> CredentialScope.Models
        SEARCH_CREDENTIAL_HINTS.any { text.contains(it) } -> CredentialScope.WebSearch
        PLUGIN_CREDENTIAL_HINTS.any { text.contains(it) } -> CredentialScope.Plugins
        else -> CredentialScope.Other
    }
}
