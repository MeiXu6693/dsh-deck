package com.meixu6693.dshdeck.task

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Opens the live native permission card for the request attached to a notification. */
class PhoneApprovalActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val run = intent.getStringExtra(TaskService.EXTRA_RUN) ?: return finish()
        val key = intent.getIntExtra(ConfirmationNotifier.EXTRA_REQUEST, 0)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            val requests by pending.collectAsState()
            val request = requests[run]?.takeIf { ConfirmationNotifier.requestKey(it) == key }?.request
            if (request == null) {
                LaunchedEffect(Unit) { finish() }
            } else {
                DeckTheme(dark = appearanceDark()) {
                    PageScaffold(ConfirmationCopy.title(request), ::finish, scrollState = rememberScrollState()) {
                        FooterNote(ConfirmationCopy.detail(request, ConfirmationNotifier.appLabel(this@PhoneApprovalActivity, request.app)))
                        GroupCard {
                            ListRow(DeckIcons.Check, stringResource(ConfirmationCopy.onceLabel(request.phoneApproval)), first = true,
                                onClick = { TaskService.approveReviewed(this@PhoneApprovalActivity, key, run, remember = false); finish() })
                            ConfirmationCopy.rememberLabel(request.phoneApproval)?.let { label ->
                                ListRow(DeckIcons.Shield, stringResource(label),
                                    onClick = { TaskService.approveReviewed(this@PhoneApprovalActivity, key, run, remember = true); finish() })
                            }
                            ListRow(DeckIcons.Close, stringResource(R.string.chat_refuse),
                                onClick = { TaskService.decline(this@PhoneApprovalActivity, key, run); finish() })
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val pending = MutableStateFlow<Map<String, TaskState.WaitingConfirmation>>(emptyMap())

        internal fun update(run: String, state: TaskState?) {
            pending.update { requests ->
                if (state is TaskState.WaitingConfirmation) requests + (run to state)
                else requests - run
            }
        }

        internal fun waiting(run: String): TaskState? = pending.value[run]

        internal fun intent(context: Context, run: String, state: TaskState.WaitingConfirmation): PendingIntent {
            val key = ConfirmationNotifier.requestKey(state)
            return PendingIntent.getActivity(context, key,
                Intent(context, PhoneApprovalActivity::class.java)
                    .putExtra(TaskService.EXTRA_RUN, run)
                    .putExtra(ConfirmationNotifier.EXTRA_REQUEST, key),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
