package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal class HarnessSettingsMcp(
    private val context: Context,
    private val control: suspend () -> HarnessHostControl,
) {
    private suspend fun read(setting: HarnessSetting): SettingState = withContext(Dispatchers.IO) {
        val binding = setting.binding
        if (binding == SettingBinding.DefaultModel) {
            val selection = control().modelSelection()
            return@withContext SettingState(JsonPrimitive(selection.model), selection = selection)
        }
        if (binding == SettingBinding.Providers) {
            return@withContext SettingState(configured = control().hasConfiguredProvider())
        }
        if (binding is SettingBinding.Sandbox) {
            val sandbox = HarnessSandboxMode.defaultSandboxMode(control())
            val mode = JsonPrimitive(sandbox.mode)
            return@withContext SettingState(mode, options = sandbox.modes.filter { it.available }.map { it.id })
        }
        HarnessSettingCatalog.readLocal(context, binding)
    }

    private suspend fun write(setting: HarnessSetting, old: SettingState, value: JsonPrimitive): Boolean {
        val binding = setting.binding
        if (binding !is SettingBinding.Sandbox) require(value.isString && value.content in setting.choices)
        return when (binding) {
            is SettingBinding.Preference -> {
                withContext(Dispatchers.Main.immediate) {
                    HarnessSettingCatalog.writeLocal(context, binding, old, value)
                }
            }
            is SettingBinding.Sandbox -> withContext(Dispatchers.IO) {
                require(value.isString && value.content in old.options)
                val next = HarnessSandboxMode.setDefaultSandboxMode(control(), value.content)
                val saved = next.saved && next.mode == value.content
                if (saved) HarnessSettings(context).permissionMode = next.mode
                saved
            }
            else -> error("Read-only setting")
        }
    }

    suspend fun call(name: String, args: JsonObject, turn: suspend () -> ExternalTurn?): ToolExecution = try {
        val result = when (name) {
            "search_settings" -> {
                val query = args.string("query").orEmpty()
                if (query.length > 200 || args.keys.any { it != "query" } || ("query" in args && args.string("query") == null)) errorResult("invalid_arguments")
                else buildJsonObject {
                    put("ok", true)
                    putJsonArray("settings") {
                        HarnessSettingCatalog.entries.filter { it.matches(context, query) }.forEach { add(describe(it)) }
                    }
                }
            }
            "get_setting", "set_setting" -> {
                val setting = HarnessSettingCatalog.entries.firstOrNull { it.id == args.string("id") }
                if (setting == null) errorResult("unknown_setting")
                else if (name == "get_setting" && args.keys == setOf("id")) values(setting, read(setting))
                else if (name == "set_setting" && args.keys == setOf("id", "value")) {
                    change(setting, args["value"] as? JsonPrimitive, turn)
                } else errorResult("invalid_arguments")
            }
            else -> errorResult("unknown_tool")
        }
        ToolExecution(result)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        ToolExecution(errorResult("setting_unavailable"))
    }

    private suspend fun change(
        setting: HarnessSetting, value: JsonPrimitive?, resolveTurn: suspend () -> ExternalTurn?,
    ): JsonObject {
        val binding = setting.binding
        if (!setting.writable) return errorResult("read_only")
        if (value == null || !value.isString) return errorResult("invalid_value")
        if (binding is SettingBinding.Preference && !binding.accepts(value)) return errorResult("invalid_value")
        return withTimeoutOrNull(45_000) {
            var old = read(setting)
            if (binding is SettingBinding.Sandbox && value.content !in old.options) {
                return@withTimeoutOrNull errorResult("mode_not_allowed")
            }
            if (old.value == value) return@withTimeoutOrNull values(setting, old)
            val turn = resolveTurn() ?: return@withTimeoutOrNull errorResult("conversation_unavailable")
            while (old.value != value) {
                val detail = listOf(
                    context.getString(R.string.hsettings_current) + " → " + old.value?.content.orEmpty(),
                    context.getString(R.string.hsettings_change) + " → " + value.content,
                    context.getString(R.string.hsettings_scope) + " → " + context.getString(setting.group.title),
                    context.getString(R.string.hsettings_when) + " → " + context.getString(setting.binding.effect.title),
                ).joinToString("\n")
                val confirmation = ConfirmationRequest(IrrevAction.other, context.getString(setting.title), detail, null, "Deck")
                currentCoroutineContext().ensureActive()
                if (!turn.approve(confirmation)) return@withTimeoutOrNull errorResult("declined")
                currentCoroutineContext().ensureActive()
                if (write(setting, old, value)) return@withTimeoutOrNull values(setting, read(setting))
                if (binding is SettingBinding.Sandbox) return@withTimeoutOrNull errorResult("write_failed")
                old = read(setting)
            }
            values(setting, old)
        } ?: errorResult("confirmation_timeout")
    }

    private fun describe(setting: HarnessSetting, options: List<String> = setting.choices) = buildJsonObject {
        put("id", setting.id)
        put("name", context.getString(setting.title))
        put("description", context.getString(setting.description))
        put("group", context.getString(setting.group.title))
        put("applies", setting.binding.effect.wire)
        putJsonArray("operations") {
            add(JsonPrimitive("get"))
            if (setting.writable) add(JsonPrimitive("set_with_confirmation"))
        }
        if (options.isNotEmpty()) putJsonArray("choices") {
            options.forEach { add(JsonPrimitive(it)) }
        }
    }

    private fun values(setting: HarnessSetting, state: SettingState) = buildJsonObject {
        put("ok", true)
        put("setting", describe(setting, state.options.ifEmpty { setting.choices }))
        state.configured?.let { put("configured", it) }
        state.value?.let {
            put("value", it)
            put("effective_value", it)
            put("state", "effective")
        }
        state.selection?.let {
            put("provider", it.provider)
            it.reasoningEffort?.let { effort -> put("reasoningEffort", effort) }
        }
    }

    companion object {
        val tools = listOf(
            spec("search_settings", "Search readable Deck settings and their supported operations. Use get_setting for available choices.",
                mapOf("query" to "Search words or an empty string to list all settings.")),
            spec("get_setting", "Read a Deck setting by its stable ID. Private settings return configuration status only.",
                mapOf("id" to "Stable setting ID from search_settings."), "id"),
            spec("set_setting", "Request one Deck setting change. The user must confirm in this conversation each time.",
                mapOf("id" to "Stable setting ID from search_settings.", "value" to "One allowed value returned by get_setting."),
                "id", "value"),
        )

        private fun spec(name: String, description: String, properties: Map<String, String>, vararg required: String): ToolSpec =
            ToolSpec(name, description, buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                putJsonObject("properties") {
                    for ((key, help) in properties) putJsonObject(key) {
                        put("type", "string")
                        put("description", help)
                    }
                }
                putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            }.toString())
    }
}

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content

private fun errorResult(code: String): JsonObject = buildJsonObject {
    put("ok", false)
    put("error", code)
}
