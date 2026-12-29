package com.meixu6693.dshdeck.core.agent

/** 提速开关的显式全关值；App 的首次默认值由 FeatureFlags 决定。 */
data class SpeedFlags(
    val inlineScreen: Boolean = false,
    val parallelTasks: Boolean = false,
    val adaptiveVision: Boolean = false,
) {
    private fun on(): Map<String, Boolean> = mapOf(
        "inlineScreen" to inlineScreen,
        "parallelTasks" to parallelTasks,
        "adaptiveVision" to adaptiveVision,
    )

    /** 打开的开关名按字母序用逗号连接;全关为 "none"。[parse] 可读回。 */
    fun describe(): String = on().filterValues { it }.keys.sorted().joinToString(",").ifEmpty { NONE }

    companion object {
        private const val NONE = "none"
        val OFF = SpeedFlags()
        private val KEYS = OFF.on().keys

        /** "none"(或空)= 全关;否则逗号分隔的 `键=on|off` 或只写键名(= on)。未知键或值抛 [IllegalArgumentException]。 */
        fun parse(spec: String): SpeedFlags {
            val s = spec.trim()
            if (s.isEmpty() || s == NONE) return OFF
            val set = mutableMapOf<String, Boolean>()
            for (item in s.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val key = item.substringBefore('=').trim()
                val value = if ('=' in item) item.substringAfter('=').trim() else "on"
                require(key in KEYS) { "unknown speed flag: $key" }
                set[key] = when (value) {
                    "on" -> true
                    "off" -> false
                    else -> throw IllegalArgumentException("speed flag $key must be on or off, got $value")
                }
            }
            fun f(k: String) = set[k] ?: false
            return SpeedFlags(f("inlineScreen"), f("parallelTasks"), f("adaptiveVision"))
        }
    }
}
