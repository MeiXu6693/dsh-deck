package com.meixu6693.dshdeck.voice

import androidx.annotation.RawRes
import com.meixu6693.dshdeck.R
import kotlin.random.Random

/** All state belongs to the main thread. A voice change must not repeat the last line. */
internal class WakeReplyBank(private val random: Random = Random.Default) {
    private enum class Line(@RawRes val stella: Int, @RawRes val tide: Int) {
        Hello(R.raw.wake_stella_hello, R.raw.wake_tide_hello),
        Listening(R.raw.wake_stella_listening, R.raw.wake_tide_listening),
        Here(R.raw.wake_stella_here, R.raw.wake_tide_here),
        Croak(R.raw.wake_frog, R.raw.wake_frog),
    }

    private val remaining = mutableListOf<Line>()
    private var last: Line? = null
    private var pendingTide: Boolean? = null
    private val previews = listOf(Line.Hello, Line.Croak, Line.Listening, Line.Here)
    private val bothVoices = previews.flatMap { listOf(it.stella, it.tide) }.distinct()
    private var previewVoice: String? = null
    private var previewIndex = 0

    @RawRes fun next(voice: String): Int {
        if (remaining.isEmpty()) remaining.addAll(Line.entries)
        val line = remaining.filter { it != last }.random(random)
        remaining.remove(line)
        last = line
        if (line == Line.Croak) return line.stella // Shared sound, no voice draw.
        val tide = when (voice) {
            "stella" -> false
            "tide" -> true
            // Draw one random voice, then use its counterpart on the next spoken reply.
            else -> pendingTide?.also { pendingTide = null } ?: random.nextBoolean().also { pendingTide = !it }
        }
        return if (tide) line.tide else line.stella
    }

    /** Compare the same greeting after switching voices. Preview never consumes a wake. */
    @RawRes fun preview(voice: String): Int {
        if (previewVoice != voice) {
            previewVoice = voice
            previewIndex = 0
        }
        val index = previewIndex
        if (voice == "random") {
            previewIndex = (index + 1) % bothVoices.size
            return bothVoices[index]
        }
        previewIndex = (index + 1) % previews.size
        return if (voice == "tide") previews[index].tide else previews[index].stella
    }
}
