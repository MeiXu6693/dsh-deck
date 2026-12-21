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
    private val effectivePreference: (HarnessSetting) -> JsonPrimitive? = { null },
    private val preferenceChanged: suspend (HarnessSetting) -> Unit = {},
) {
    suspend fun read(setting: HarnessSetting): SettingState = withContext(Dispatchers.IO) {
        val binding = setting.binding
        if (binding is SettingBinding.Sandbox) {
            val sandbox = HarnessProviderCatalog.defaultSandboxMode(control())
            val mode = JsonPrimitive(sandbox.mode)
            return@withContext SettingState(mode, effective = mode)
        }
        if (binding is SettingBinding.Harness) {
            val result = control().readSetting(binding.namespace, binding.field)
            val value = result["value"] as? JsonPrimitive
            val current = value?.takeIf { it.isString && it.content in binding.choices }
                ?: JsonPrimitive(binding.fallback(context))
            return@withContext SettingState(current, revision = (result["revision"] as? JsonPrimitive)?.intOrNull)
        }
        val local = HarnessSettingCatalog.readLocal(context, binding)
        if (binding.effect == SettingEffect.AfterExecution) local.copy(effective = effectivePreference(setting) ?: local.value)
        else local
    }

    suspend fun write(setting: HarnessSetting, old: SettingState, value: JsonPrimitive): Boolean {
        val binding = setting.binding
        if (binding !is SettingBinding.Sandbox) require(value.isString && value.content in setting.choices)
        return when (binding) {
            is SettingBinding.Preference -> {
                val written = withContext(Dispatchers.Main.immediate) {
                    HarnessSettingCatalog.writeLocal(context, binding, old.copy(effective = old.value), value)
                }
                if (written) preferenceChanged(setting)
                written
            }
            is SettingBinding.Harness -> control().writeSetting(binding.namespace, binding.field, value,
                checkNotNull(old.revision))
            is SettingBinding.Sandbox -> withContext(Dispatchers.IO) {
                require(value.isString)
                val next = HarnessProviderCatalog.setDefaultSandboxMode(control(), value.content)
                if (next.saved && next.mode.isNotEmpty()) HarnessSettings(context).permissionMode = next.mode
                next.saved
            }
            else -> error("Setting is managed in the native UI")
        }
    }

    suspend fun call(name: String, args: JsonObject, turn: suspend () -> ExternalTurn?): ToolExecution = try {
        val result = when (name) {
            "search_settings" -> {
                val query = args.string("query").orEmpty()
                if (query.length > 200 || args.keys.any { it != "query" }) errorResult("invalid_arguments")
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
        val hostBacked = binding is SettingBinding.Harness || binding is SettingBinding.Sandbox
        if (!hostBacked && binding !is SettingBinding.Preference) return buildJsonObject {
            put("ok", false)
            put("error", "native_entry_required")
            put("setting", describe(setting))
            nativeEntry(setting)?.let { put("native", it) }
        }
        if (value == null || !value.isString) return errorResult("invalid_value")
        if (binding is SettingBinding.Sandbox) {
            val catalog = runCatching { withContext(Dispatchers.IO) { HarnessProviderCatalog.defaultSandboxMode(control()) } }.getOrNull()
                ?: return errorResult("setting_unavailable")
            val option = catalog.modes.firstOrNull { it.id == value.content }
            if (option == null || !option.available) return errorResult("mode_not_allowed")
        } else if (value.content !in setting.choices) {
            return errorResult("invalid_value")
        }
        return withTimeoutOrNull(45_000) {
            var old = read(setting)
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

    private fun describe(setting: HarnessSetting) = buildJsonObject {
        put("id", setting.id)
        put("name", context.getString(setting.title))
        put("description", context.getString(setting.description))
        put("group", context.getString(setting.group.title))
        put("advanced", setting.advanced)
        put("applies", setting.binding.effect.wire)
        putJsonArray("operations") {
            add(JsonPrimitive("get"))
            if (setting.choices.isNotEmpty() || setting.binding is SettingBinding.Sandbox) add(JsonPrimitive("set_with_confirmation"))
            if (setting.binding !is SettingBinding.Preference && setting.binding !is SettingBinding.Harness && setting.binding !is SettingBinding.Sandbox) {
                add(JsonPrimitive("open_native"))
            }
            if (setting.editor != null) add(JsonPrimitive("open_editor"))
            if (setting.action != null) add(JsonPrimitive("perform_action"))
        }
        if (setting.choices.isNotEmpty()) putJsonArray("choices") {
            setting.choices.forEach { add(JsonPrimitive(it)) }
        }
        nativeEntry(setting)?.let { put("native", it) }
    }

    /**
     * Machine-readable native destination for settings whose value is owned by
     * a system permission, credential, installer or host-managed policy.
     */
    private fun nativeEntry(setting: HarnessSetting): JsonObject? {
        val binding = setting.binding
        val id = when {
            binding is SettingBinding.Native -> binding.destination.wire
            setting.action != null -> setting.action.wire
            setting.editor != null -> setting.editor.wire
            else -> return null
        }
        return buildJsonObject {
            put("id", id)
            put("setting", setting.id)
            put("group", context.getString(setting.group.title))
            put("sensitive", (binding as? SettingBinding.Native)?.sensitive == true)
            put("action", when {
                setting.editor != null -> "open_editor"
                setting.action != null -> "perform_action"
                else -> "open_native"
            })
        }
    }

    private fun values(setting: HarnessSetting, state: SettingState) = buildJsonObject {
        put("ok", true)
        put("setting", describe(setting))
        state.configured?.let { put("configured", it) }
        state.value?.let { put("value", it) }
        state.effective?.let { put("effective_value", it) }
        if (state.value != null) put("state", if (state.effective == state.value) "effective" else "pending")
    }

    companion object {
        val tools = listOf(
            spec("search_settings", "Search Deck's settings, including their native location and supported operations.",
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
