package com.meixu6693.dshdeck.core.prompt

import kotlinx.serialization.json.JsonPrimitive

/** Fixed APK text only. DSH resolves the live session policy when it builds the Web context. */
object GuestPrompts {
    /** JSON strings are valid quoted scalars in both the JS and YAML overlays. */
    fun renderHarness(asset: String): String = slot.replace(asset) { match ->
        val template = parts.getValue(match.groupValues[1])
        val text = Prompts.fill(template, mapOf(
            "assistant" to parts.getValue("assistant"), "environment" to parts.getValue("environment"),
            "workspace" to "{{workspace}}", "policy" to "{{policy}}",
        ))
        JsonPrimitive(text).toString()
    }

    private val slot = Regex("'__DECK_PROMPT_([a-z]+)__'")
    private val parts by lazy {
        val entries = Feedback.parse(Prompts.read("runtime/guest.md"))
        entries.toMap().also { check(it.size == entries.size) { "Duplicate guest prompt" } }
    }
}
