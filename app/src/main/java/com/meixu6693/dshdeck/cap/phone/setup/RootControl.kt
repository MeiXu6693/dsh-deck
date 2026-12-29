package com.meixu6693.dshdeck.cap.phone.setup

import android.content.Context
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.device.shell.RootGrant
import com.meixu6693.dshdeck.core.device.shell.RootStart
import com.meixu6693.dshdeck.core.device.shell.SuAnswer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** Root 启动只由用户主动授权。定时任务的命令许可独立保存。 */
class RootControl(context: Context, private val scope: CoroutineScope, private val changed: () -> Unit) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** [startRequested] 只记录用户是否点过助手授权;真正自动启动还要求 [startGrant] 为 [RootGrant.Granted]。 */
    data class State(
        val suPresent: Boolean = false,
        val missing: Boolean = false,
        val startRequested: Boolean = false,
        val startGrant: RootGrant = RootGrant.Unknown,
    ) {
        val enabled get() = startRequested && startGrant == RootGrant.Granted
        internal val startHint get() = when (startGrant) {
            RootGrant.Pending -> R.string.phone_root_pending
            RootGrant.Granted -> R.string.phone_root_authorized
            RootGrant.Denied -> R.string.phone_root_denied_sub
            RootGrant.NoAnswer -> R.string.phone_root_no_answer_sub
            RootGrant.NoShellUid -> R.string.phone_root_no_shell_sub
            RootGrant.Unknown -> if (missing) R.string.fail_root_gone_body else R.string.phone_root_authorize
        }
    }

    private val _state = MutableStateFlow(
        State(
            suPresent = prefs.getBoolean(KEY_START, false) && answer(KEY_START_ANSWER) == SuAnswer.Granted,
            startRequested = prefs.getBoolean(KEY_START, false),
            startGrant = RootGrant.of(answer(KEY_START_ANSWER)),
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    private val startRequest = AtomicInteger(0)

    fun rootStart(): RootStart = if (state.value.enabled) RootStart.Ready else RootStart.Off

    @Synchronized fun setStartAnswer(a: SuAnswer?) {
        if (!_state.value.startRequested) return
        val granted = a == SuAnswer.Granted
        prefs.edit().putBoolean(KEY_START, granted).putString(KEY_START_ANSWER, a?.name).apply()
        _state.update { it.copy(startRequested = granted, suPresent = a != null,
            missing = a == null, startGrant = RootGrant.of(a)) }
    }

    fun suGone() = setStartAnswer(null)

    @Synchronized fun requestStart() {
        if (state.value.enabled || state.value.startGrant == RootGrant.Pending) return
        val request = startRequest.incrementAndGet()
        _state.update { it.copy(startRequested = true, startGrant = RootGrant.Pending, missing = false) }
        scope.launch {
            val answer = withContext(Dispatchers.IO) { RootShell.ask(0, ASK_TIMEOUT_MS) }
            synchronized(this@RootControl) {
                if (request != startRequest.get()) return@launch
                setStartAnswer(answer)
            }
            changed()
        }
    }

    /** 解除配对会停止手机操作:清掉自动启动请求,避免看门狗再把助手起回来。 */
    @Synchronized fun turnOffStart() {
        startRequest.incrementAndGet()
        prefs.edit().putBoolean(KEY_START, false).remove(KEY_START_ANSWER).apply()
        _state.update { it.copy(startRequested = false, startGrant = RootGrant.Unknown, missing = false, suPresent = false) }
    }

    private fun answer(key: String): SuAnswer? = prefs.getString(key, null)?.let { n -> SuAnswer.entries.firstOrNull { it.name == n } }

    private companion object {
        const val PREFS = "root"
        const val KEY_START = "start"
        const val KEY_START_ANSWER = "startAnswer"
        /** 用户明确请求授权时等待系统授权框,给看清并点一下的时间。 */
        const val ASK_TIMEOUT_MS = 60_000L
    }
}
