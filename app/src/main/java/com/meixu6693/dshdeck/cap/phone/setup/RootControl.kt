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
        val commands: Boolean = false,
        val commandsGrant: RootGrant = RootGrant.Unknown,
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
            commands = prefs.getBoolean(KEY_COMMANDS, false),
            commandsGrant = RootGrant.of(answer(KEY_COMMANDS_ANSWER)),
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    private val startRequest = AtomicInteger(0)
    private val commandsRequest = AtomicInteger(0)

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

    /** Agent 能用 root 工具:用户打开了、su 答应过、su 还在。 */
    fun commandsAllowed(): Boolean = _state.value.commands && answer(KEY_COMMANDS_ANSWER) == SuAnswer.Granted && RootShell.su() != null

    /** 打开或关掉「允许 Deck 执行 root 命令」。打开时以 root 问 su 一次,答应了才打开。 */
    fun setCommands(on: Boolean) {
        if (!on) {
            commandsRequest.incrementAndGet()
            prefs.edit().putBoolean(KEY_COMMANDS, false).apply()
            _state.update { it.copy(commands = false, commandsGrant = RootGrant.Unknown) }
            return
        }
        if (_state.value.commandsGrant == RootGrant.Pending) return
        val request = commandsRequest.incrementAndGet()
        _state.update { it.copy(commandsGrant = RootGrant.Pending) }
        scope.launch {
            val a = withContext(Dispatchers.IO) { RootShell.ask(0, ASK_TIMEOUT_MS) }
            if (request != commandsRequest.get()) return@launch
            if (a == null) suGone()
            val ok = a == SuAnswer.Granted
            prefs.edit().putBoolean(KEY_COMMANDS, ok).putString(KEY_COMMANDS_ANSWER, a?.name).apply()
            _state.update { it.copy(commands = ok, commandsGrant = RootGrant.of(a)) }
        }
    }

    /** 执行 root 命令时 su 拒绝了:关掉这一项并记下(下次打开时再问)。 */
    fun commandsDenied(a: SuAnswer) {
        commandsRequest.incrementAndGet()
        prefs.edit().putBoolean(KEY_COMMANDS, false).putString(KEY_COMMANDS_ANSWER, a.name).apply()
        _state.update { it.copy(commands = false, commandsGrant = RootGrant.of(a)) }
    }

    private fun answer(key: String): SuAnswer? = prefs.getString(key, null)?.let { n -> SuAnswer.entries.firstOrNull { it.name == n } }

    private companion object {
        const val PREFS = "root"
        const val KEY_START = "start"
        const val KEY_START_ANSWER = "startAnswer"
        const val KEY_COMMANDS = "commands"
        const val KEY_COMMANDS_ANSWER = "commandsAnswer"
        /** 用户明确请求授权时等待系统授权框,给看清并点一下的时间。 */
        const val ASK_TIMEOUT_MS = 60_000L
    }
}
