package com.meixu6693.dshdeck.cap.sandbox

/** One invocation. Only trusted phase markers can advance installation. */
class AptProgress(private val phase: String) {
    private val milestones = when (phase) {
        "index" -> listOf("DECK_APT_INDEXED")
        "fetch" -> listOf("DECK_APT_FETCH", "DECK_APT_DOWNLOADED")
        "finish" -> listOf("DECK_APT_UNPACK", "DECK_APT_INSTALLED", "DECK_BWRAP_OK", "DECK_DEBIAN_OK")
        else -> error("Unknown APT phase")
    }
    private var step = 0
    private val downloading get() = phase == "fetch" && step == 1
    val verifying get() = phase == "finish" && step >= 2
    var failure: String? = null
        private set
    private var rotation: String? = null
    val retry get() = rotation.takeIf { downloading && failure == null }
    val complete get() = step == milestones.size && failure == null && rotation == null
    var percent: Int? = null
        private set
    var rate: Long? = null
        private set

    fun accept(line: String) {
        if (line.length > 1024 || failure != null) return
        when {
            line == milestones.getOrNull(step) -> step++
            line.startsWith("DECK_APT_FAIL ") -> failure = line.substringAfter(' ').takeIf {
                it in setOf("network", "disk", "config", "index", "signature", "integrity", "install")
            } ?: "config"
            !downloading -> return
            line == "DECK_APT_RETRY slow" || line == "DECK_APT_RETRY stalled" ->
                rotation = line.substringAfter(' ')
            line.startsWith("DECK_APT_RATE ") -> line.substringAfter(' ').toLongOrNull()
                ?.takeIf { it >= 0 }?.let { rate = it }
            else -> status.matchEntire(line)?.groupValues?.get(1)?.toDoubleOrNull()
                ?.takeIf { it in 0.0..100.0 }?.let { percent = maxOf(percent ?: 0, it.toInt()) }
        }
    }

    private companion object {
        val status = Regex("""dlstatus:[0-9]+:([0-9]{1,3}(?:\.[0-9]+)?):.*""")
    }
}
