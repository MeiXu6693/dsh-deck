package com.meixu6693.dshdeck.core.prompt

import kotlinx.serialization.json.JsonPrimitive

/** Fixed APK text only. DSH resolves the live session policy when it builds the Web context. */
class GuestPrompts(private val backend: String) {
    private val os = parts.getValue("$backend.os")
    private val names = parts.getValue("$backend.names")
    private val environment = parts.getValue("$backend.environment")

    internal fun command(template: String) = template.replace("{{os}}", os)

    internal fun sandbox(template: String): String {
        val common = command(template).replace("{{guest_names}}", names)
        // Preserve the default core prompt. Web, ACP and SDK always get the environment.
        return if (backend == "appine") common else "$common\n- $environment"
    }

    /** JSON strings are valid quoted scalars in both the JS and YAML overlays. */
    fun renderHarness(asset: String): String = slot.replace(asset) { match ->
        val template = parts.getValue(match.groupValues[1])
        val text = Prompts.fill(template, mapOf(
            "assistant" to parts.getValue("assistant"), "environment" to environment,
            "workspace" to "{{workspace}}", "policy" to "{{policy}}",
        ))
        JsonPrimitive(text).toString()
    }

    companion object {
        private val slot = Regex("'__DECK_PROMPT_([a-z]+)__'")
        private val parts by lazy {
            val entries = Feedback.parse(Prompts.read("runtime/guest.md"))
            entries.toMap().also { check(it.size == entries.size) { "Duplicate guest prompt" } }
        }

        // One backend per APK. JVM tools and snapshots use the default Appine distribution.
        @Volatile private var installed: GuestPrompts? = null
        private val default by lazy { GuestPrompts("appine") }
        val current get() = installed ?: default

        @Synchronized fun initialize(backend: String) {
            check(installed == null || installed?.backend == backend)
            if (installed == null) installed = GuestPrompts(backend)
        }
    }
}
