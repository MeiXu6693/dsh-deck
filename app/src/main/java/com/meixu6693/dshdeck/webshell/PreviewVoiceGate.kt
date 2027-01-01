package com.meixu6693.dshdeck.webshell

/** One press owns one request. A delayed WebView reply must never start a released microphone. */
internal class PreviewVoiceGate {
    private enum class Phase { Awaiting, Replying, Recording, Transcribing, Reviewing, Sending, Closed }
    private var phase = Phase.Awaiting

    val acceptsResult get() = phase == Phase.Transcribing

    fun ready(reply: Boolean = false): Boolean {
        if (phase != Phase.Awaiting) return false
        phase = if (reply) Phase.Replying else Phase.Recording
        return true
    }

    fun replyFinished(): Boolean {
        if (phase != Phase.Replying) return false
        phase = Phase.Recording
        return true
    }

    fun release(): Boolean {
        if (phase == Phase.Awaiting || phase == Phase.Replying) cancel()
        if (phase != Phase.Recording) return false
        phase = Phase.Transcribing
        return true
    }

    private var choices = 0
    val sending get() = phase == Phase.Sending

    fun review(count: Int): Boolean {
        if (!acceptsResult || count !in 1..64) return false
        choices = count
        phase = Phase.Reviewing
        return true
    }

    fun confirm(index: Int): Boolean {
        if (phase != Phase.Reviewing || index !in 0 until choices) return false
        phase = Phase.Sending
        return true
    }

    fun cancel() { phase = Phase.Closed }

    companion object {
        const val HOLD_MS = 400L

        fun canStart(capsule: Boolean, target: String?) = capsule || !target.isNullOrBlank()

        /** Moving in any direction also works for a bubble docked at the top or bottom edge. */
        fun outside(dx: Float, dy: Float, density: Float): Boolean {
            val limit = 72f * density
            return dx * dx + dy * dy >= limit * limit
        }
    }
}

/** A background turn and its floating interactions use the same page as dictation. */
internal class VoicePageActivity {
    var foreground = false
    var dictating = false
    var running = false
    var pending = false
    val active get() = foreground || dictating || running || pending
}
