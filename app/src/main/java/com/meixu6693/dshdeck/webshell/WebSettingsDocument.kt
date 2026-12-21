package com.meixu6693.dshdeck.webshell

import android.content.Context
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.harness.DshConfigRead
import com.meixu6693.dshdeck.harness.DshHomeStore
import com.meixu6693.dshdeck.harness.DshHomeStores
import java.security.MessageDigest
import org.json.JSONObject
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.MarkedYAMLException
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.SequenceNode

/** File operations for the main-frame Bridge editor. Callers never supply a path. */
internal object WebSettingsDocument {
    private const val MAX_SETTINGS_BYTES = 1024 * 1024
    private const val PROFILE = "web"

    const val FILE_NAME = "cordis.patch.yml"

    fun parse(raw: String): JSONObject? =
        runCatching {
            check(raw.length <= 6 * MAX_SETTINGS_BYTES + 256)
            JSONObject(raw).also { it.getInt("id") }
        }.getOrNull()

    suspend fun handle(context: Context, request: JSONObject): String {
        return handle(DshHomeStores.get(context), context, request)
    }

    internal suspend fun handle(store: DshHomeStore, context: Context, request: JSONObject): String {
        val response = JSONObject().put("id", request.getInt("id"))
        return runCatching {
            val current = store.readConfig(PROFILE)
            val state = configState(current)
            when (request.getString("action")) {
                "read" -> response.put("ok", true).put("text", state.second).put("revision", state.first)
                "save" -> {
                    if (request.getString("revision") != state.first) {
                        response.put("ok", false).put("error", "changed")
                    } else {
                        val draft = request.getString("text")
                        val problem = problem(draft)
                        if (problem != null) return response.put("ok", false).put("error", problem).toString()
                        if (draft != state.second || current is DshConfigRead.Missing) {
                            if (draft != state.second) {
                                val wasRunning = WebShellHostKeeper.isActive()
                                val app = context.applicationContext as? DeckApp
                                if (wasRunning && app != null &&
                                    (app.taskState.busy.value || app.taskState.activeConversations.value.isNotEmpty())
                                ) {
                                    return response.put("ok", false).put("error", "正在执行任务，请等待任务结束后再保存配置").toString()
                                }
                                if (wasRunning) WebShellHostKeeper.stopAndWait(context, CloseReason.Replace)
                                try {
                                    val after = store.readConfig(PROFILE)
                                    val afterState = configState(after)
                                    if (after is DshConfigRead.Failed) {
                                        response.put("ok", false).put("error", "read_failed")
                                    } else if (afterState.first != state.first) {
                                        response.put("ok", false).put("error", "changed")
                                    } else {
                                        val keepPrevious = when (current) {
                                            is DshConfigRead.Present -> problem(current.text) == null
                                            is DshConfigRead.Empty -> true
                                            else -> false
                                        }
                                        val saved = store.saveConfig(PROFILE, state.first, draft, keepPrevious)
                                        if (saved.ok) response.put("ok", true)
                                        else response.put("ok", false).put("error", saved.error ?: "保存失败")
                                    }
                                } finally {
                                    if (wasRunning) WebShellHostKeeper.ensureStarted(context)
                                }
                            } else {
                                response.put("ok", true)
                            }
                        } else {
                            response.put("ok", true)
                        }
                    }
                }
                else -> response.put("ok", false)
            }
        }.getOrElse { response.put("ok", false).put("error", "read_failed") }.toString()
    }

    suspend fun export(context: Context): ByteArray = export(DshHomeStores.get(context))

    internal suspend fun export(store: DshHomeStore): ByteArray = when (val state = store.readConfig(PROFILE)) {
        DshConfigRead.Missing -> byteArrayOf()
        is DshConfigRead.Empty -> byteArrayOf()
        is DshConfigRead.Present -> state.text.toByteArray()
        is DshConfigRead.Failed -> throw java.io.IOException(state.message)
    }

    suspend fun previous(context: Context): String? = previous(DshHomeStores.get(context))

    internal suspend fun previous(store: DshHomeStore): String? = store.readPreviousConfig(PROFILE)

    fun problem(text: String): String? {
        if (text.toByteArray().size > MAX_SETTINGS_BYTES) return "配置超过 1 MiB"
        return try {
            val root = Yaml().compose(text.reader())
            if (root == null || root is SequenceNode) null else "配置最外层应为 YAML 列表"
        } catch (error: MarkedYAMLException) {
            val mark = error.problemMark
            if (mark == null) "YAML 格式错误" else "YAML 格式错误（第 ${mark.line + 1} 行，第 ${mark.column + 1} 列）"
        } catch (_: YAMLException) {
            "YAML 格式错误"
        }
    }

    private fun configState(read: DshConfigRead): Pair<String, String> = when (read) {
        DshConfigRead.Missing -> "missing" to ""
        is DshConfigRead.Empty -> read.revision to ""
        is DshConfigRead.Present -> read.revision to read.text
        is DshConfigRead.Failed -> throw java.io.IOException(read.message)
    }
}
