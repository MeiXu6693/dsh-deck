package com.meixu6693.dshdeck.webshell

import android.content.Context
import com.meixu6693.dshdeck.harness.DEFAULT_PROFILE_MANIFEST
import com.meixu6693.dshdeck.harness.DshHomeStores
import com.meixu6693.dshdeck.harness.RescueFile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

/** A recovery page can disable an existing bundle, never inject one via package.json. */
internal object WebRescueDocument {
    private val required = setOf("@deepseek-ai/dsh-base", "@deepseek-ai/dsh-web-app")
    private val formatted = Json { prettyPrint = true }

    internal fun plugins(text: String): List<String>? = runCatching {
        val packages = Json.parseToJsonElement(text).jsonObject.getValue("dsh").jsonObject
            .getValue("profile").jsonObject.getValue("bundles").jsonArray.map {
                check(it.jsonPrimitive.isString)
                it.jsonPrimitive.content
            }
        check(packages.containsAll(required))
        packages.filterNot { it in required }.distinct()
    }.getOrNull()

    internal fun disable(text: String, disabled: Set<String>): String {
        val plugins = requireNotNull(plugins(text))
        require(disabled.isNotEmpty() && plugins.containsAll(disabled))
        val manifest = Json.parseToJsonElement(text).jsonObject
        val dsh = manifest.getValue("dsh").jsonObject
        val profile = dsh.getValue("profile").jsonObject
        val keep = profile.getValue("bundles").jsonArray.filterNot { it.jsonPrimitive.content in disabled }
        val updated = JsonObject(profile + ("bundles" to JsonArray(keep)))
        val root = JsonObject(manifest + ("dsh" to JsonObject(dsh + ("profile" to updated))))
        return formatted.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    suspend fun handle(context: Context, request: JSONObject, active: () -> Boolean): String {
        val response = JSONObject().put("id", request.getInt("id"))
        fun fail(error: String) = response.put("ok", false).put("error", error).toString()
        try {
            val file = RescueFile.valueOf(request.getString("file"))
            val store = DshHomeStores.get(context)
            val current = store.readRescueFile(file)
            val action = request.getString("action")
            if (action == "read") {
                response.put("revision", current.revision)
                response.put("backup", store.readRescueFile(file, true).revision != "missing")
                if (file == RescueFile.Plugins) {
                    val names = plugins(current.text)
                    response.put("invalid", names == null)
                    response.put("plugins", JSONArray(names.orEmpty()))
                } else {
                    response.put("text", current.text)
                }
            } else {
                val revision = request.getString("revision")
                val changed = "原文件已更改，请重新打开。"
                if (current.revision != revision) return fail(changed)
                val draft = when {
                    action == "restore" -> {
                        val previous = store.readRescueFile(file, true)
                        if (previous.revision == "missing") return fail("没有可还原的备份")
                        previous.text
                    }
                    file != RescueFile.Plugins && action == "save" -> {
                        val text = request.getString("text")
                        WebSettingsDocument.problem(text)?.let { return fail(it) }
                        text
                    }
                    file == RescueFile.Plugins && action == "disable" -> {
                        val disabled = request.getJSONArray("disabled")
                        disable(current.text, (0 until disabled.length()).map(disabled::getString).toSet())
                    }
                    file == RescueFile.Plugins && action == "reset" && plugins(current.text) == null ->
                        DEFAULT_PROFILE_MANIFEST
                    else -> return fail("无法执行该操作")
                }
                if (!active() || !store.saveRescueFile(file, revision, draft)) return fail(changed)
            }
            return response.put("ok", true).toString()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return fail("无法读写原配置，请检查文件和空间。")
        }
    }
}
