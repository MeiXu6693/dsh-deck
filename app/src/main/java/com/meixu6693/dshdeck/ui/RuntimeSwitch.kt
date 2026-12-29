package com.meixu6693.dshdeck.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.GuestBackend
import com.meixu6693.dshdeck.cap.sandbox.LegacyAppine
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator
import com.meixu6693.dshdeck.harness.HarnessAlarm
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.webshell.CloseReason
import com.meixu6693.dshdeck.webshell.PhonePreviewPopup
import com.meixu6693.dshdeck.webshell.WebShellHostKeeper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun DeckApp.busyForSwitch() =
    taskState.busy.value || taskState.activeConversations.value.isNotEmpty() ||
        RuntimePreparer.current != null || HarnessAlarm.workingNow ||
        PhonePreviewPopup.hasRunningSessions || DeckUpdateCoordinator.active()

/** The local chooser and the pre-download recovery link use the same native confirmation. */
@Composable
internal fun RuntimeSwitch(setup: Boolean = false, active: () -> Boolean) {
    val activity = LocalContext.current.findComponentActivity() ?: return
    val app = activity.application as DeckApp
    val target = remember(app) { GuestBackend.switchTarget(app) } ?: return
    var removed by remember { mutableStateOf(false) }
    if (removed) return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var restarting by remember { mutableStateOf(false) }
    var confirmRemoval by remember { mutableStateOf(false) }

    TextButton(
        onClick = { if (active()) { error = null; open = true } },
        modifier = if (setup) Modifier.fillMaxWidth() else Modifier,
    ) {
        Text(if (setup) stringResource(R.string.runtime_target, target.name)
            else stringResource(R.string.runtime_current, GuestBackend.selected.name))
    }
    if (!open) return

    if (confirmRemoval) {
        fun dismiss() {
            if (job == null) { confirmRemoval = false; error = null }
        }
        DeckDialog(
            onDismissRequest = ::dismiss,
            title = { Text(stringResource(R.string.runtime_remove)) },
            text = { Text(stringResource(error ?: R.string.runtime_remove_detail)) },
            dismissButton = { TextButton(::dismiss, enabled = job == null) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                TextButton({
                    if (job == null && active() && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        job = scope.launch {
                            try {
                                withContext(Dispatchers.IO) { LegacyAppine.remove(app) }
                                removed = true
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                error = R.string.runtime_remove_failed
                            } finally { job = null }
                        }
                    }
                }, enabled = job == null) { Text(stringResource(R.string.runtime_remove_confirm)) }
            },
        )
        return
    }

    fun cancel() {
        if (restarting) return
        job?.cancel()
        open = false
    }

    fun change() {
        if (job != null || restarting || !active()) return
        if (app.busyForSwitch()) {
            error = R.string.runtime_busy
            return
        }
        error = null
        job = scope.launch {
            try {
                if (target == GuestBackend.Appine) {
                    withContext(Dispatchers.IO) { LegacyAppine.prepare(app) { progress = it } }
                }
                if (!active() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    error = R.string.runtime_failed
                    return@launch
                }
                if (app.busyForSwitch()) {
                    error = R.string.runtime_busy
                    return@launch
                }
                // Stopping the Web host can remove this composition. Finish the handoff even then.
                restarting = true
                withContext(NonCancellable) {
                    val wasRunning = WebShellHostKeeper.isActive()
                    try {
                        if (wasRunning) WebShellHostKeeper.stopAndWait(app, CloseReason.Quit)
                        check(!activity.isFinishing && !activity.isDestroyed &&
                            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                        check(GuestBackend.selectForRestart(app, target))
                        try {
                            RuntimeRestartActivity.start(activity)
                        } catch (failure: Exception) {
                            GuestBackend.undoSelection(app)
                            throw failure
                        }
                    } catch (failure: Exception) {
                        if (wasRunning) WebShellHostKeeper.startForEntry(app)
                        restarting = false
                        throw failure
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = R.string.runtime_failed
            } finally {
                progress = null
                job = null
            }
        }
    }

    DeckDialog(
        onDismissRequest = ::cancel,
        title = { Text(stringResource(R.string.runtime_target, target.name)) },
        text = {
            Column {
                Text(stringResource(R.string.runtime_explanation))
                if (target == GuestBackend.Appine) Text(stringResource(R.string.runtime_legacy_download))
                if (!setup && target == GuestBackend.Appine && job == null && !restarting) {
                    TextButton({ error = null; confirmRemoval = true }) { Text(stringResource(R.string.runtime_remove)) }
                }
                if (restarting) Text(stringResource(R.string.runtime_restarting))
                else progress?.let { percent ->
                    Text(stringResource(R.string.runtime_progress, percent))
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
                error?.let { Text(stringResource(it)) }
            }
        },
        dismissButton = {
            TextButton(::cancel, enabled = !restarting) { Text(stringResource(android.R.string.cancel)) }
        },
        confirmButton = {
            TextButton(::change, enabled = job == null && !restarting) { Text(stringResource(R.string.runtime_confirm)) }
        },
    )
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
