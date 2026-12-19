package com.meixu6693.dshdeck.webshell

/** One press owns one request. A delayed WebView reply must never start a released microphone. */
internal class PreviewVoiceGate {
    private enum class Phase { Awaiting, Recording, Transcribing, Closed }
    private var phase = Phase.Awaiting

    val acceptsResult get() = phase == Phase.Transcribing

    fun ready(): Boolean {
        if (phase != Phase.Awaiting) return false
        phase = Phase.Recording
        return true
    }

    fun release(): Boolean {
        if (phase == Phase.Awaiting) cancel()
        if (phase != Phase.Recording) return false
        phase = Phase.Transcribing
        return true
    }

    fun cancel() { phase = Phase.Closed }

    companion object {
        fun matches(open: String?, target: String?) = !open.isNullOrBlank() && open == target

        /** Moving in any direction also works for a bubble docked at the top or bottom edge. */
        fun outside(dx: Float, dy: Float, density: Float): Boolean {
            val limit = 72f * density
            return dx * dx + dy * dy >= limit * limit
        }
    }
}
