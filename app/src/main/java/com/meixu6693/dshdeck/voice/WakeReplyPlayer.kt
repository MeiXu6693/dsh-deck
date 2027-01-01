package com.meixu6693.dshdeck.voice

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A short, cancellable prompt. No volume, route, ringer or Do Not Disturb changes. */
internal object WakeReplyPlayer {
    private const val SAMPLE_RATE = 24_000

    private fun audible(context: Context, audio: AudioManager): Boolean =
        audio.mode == AudioManager.MODE_NORMAL && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            !audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 &&
            context.getSystemService(NotificationManager::class.java).currentInterruptionFilter ==
                NotificationManager.INTERRUPTION_FILTER_ALL

    /** Main thread, owned by the capture or the visible settings page. A refusal skips the prompt. */
    suspend fun play(
        context: Context,
        clip: () -> Int,
        current: () -> Boolean,
        started: () -> Unit = {},
    ): Boolean {
        try {
            val audio = context.getSystemService(AudioManager::class.java)
            if (!current() || !audible(context, audio)) return false
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            var focused = true
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { if (it < 0) focused = false }
                .build()
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            try {
                val resource = clip()
                val bytes = withContext(Dispatchers.IO) {
                    context.resources.openRawResource(resource).use { it.readBytes() }
                }
                if (!focused || !current() || !audible(context, audio)) return false
                val track = AudioTrack.Builder().setAudioAttributes(attributes)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(bytes.size)
                    .build()
                try {
                    if (track.write(bytes, 0, bytes.size) != bytes.size || !focused || !current()) return false
                    track.play()
                    started()
                    val frames = bytes.size / 2
                    return withTimeoutOrNull(frames * 1000L / SAMPLE_RATE + 500) {
                        while (track.playbackHeadPosition < frames) {
                            if (!focused || !current() || !audible(context, audio)) return@withTimeoutOrNull false
                            delay(40)
                        }
                        // The mixer may still have a short tail queued when the last frame is consumed.
                        delay(100)
                        true
                    } ?: false
                } finally {
                    track.release()
                }
            } finally {
                audio.abandonAudioFocusRequest(request)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return false
        } catch (_: RuntimeException) {
            // Input is still usable when this output route or focus request is unavailable.
            return false
        }
    }
}
