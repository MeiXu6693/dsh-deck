package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.voice.WakeReplyBank
import com.meixu6693.dshdeck.voice.WakeReplyPlayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A capture owns its reply. An explicit preview only lives while settings has focus. */
internal object WakeReplies {
    private val bank = WakeReplyBank()
    private var preview: Job? = null

    suspend fun play(app: Context, current: () -> Boolean, started: () -> Unit): Boolean {
        val flags = FeatureFlags.get(app)
        if (!flags.wakeReply()) return false
        return WakeReplyPlayer.play(app, { bank.next(flags.wakeReplyVoice()) },
            { current() && flags.wakeReply() }, started)
    }

    fun stopPreview() {
        preview?.cancel()
        preview = null
    }

    fun preview(activity: ComponentActivity, current: () -> Boolean) {
        val flags = FeatureFlags.get(activity)
        val voice = flags.wakeReplyVoice()
        fun visible() = current() && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            activity.hasWindowFocus() && !PreviewVoice.busy && flags.wakeReplyVoice() == voice
        if (!visible()) return
        val previous = preview
        previous?.cancel()
        preview = activity.lifecycleScope.launch {
            previous?.join()
            if (!WakeReplyPlayer.play(activity, { bank.preview(voice) }, ::visible) && visible()) {
                Toast.makeText(activity, R.string.wake_reply_quiet, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
