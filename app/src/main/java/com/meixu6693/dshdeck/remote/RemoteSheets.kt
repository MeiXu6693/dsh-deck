package com.meixu6693.dshdeck.remote

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.meixu6693.dshdeck.DeckQuit
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject

internal class RemotePrompt(
    val title: String, val detail: String,
    val connect: Boolean,
) {
    val answer = CompletableDeferred<Boolean>()
    fun dismiss() { answer.complete(false) }
}

@Composable
internal fun PromptSheet(prompt: RemotePrompt) {
    DeckDialog(
        onDismissRequest = prompt::dismiss,
        title = { Text(prompt.title) },
        text = { Text(prompt.detail) },
        dismissButton = {
            TextButton(prompt::dismiss) { Text(stringResource(android.R.string.cancel)) }
        },
        confirmButton = {
            TextButton({ prompt.answer.complete(true) }) {
                Text(when {
                    prompt.connect -> stringResource(R.string.remote_connect_now)
                    else -> stringResource(android.R.string.ok)
                })
            }
        },
    )
}

internal data class HostRow(val id: String, val name: String, val paired: Boolean, val address: String?)
private val invalidName = Regex("[\\p{Cc}\\p{Cf}]")

internal fun hostRows(hosts: JSONArray): List<HostRow> = buildList {
    for (i in 0 until hosts.length()) {
        val item = hosts.optJSONObject(i) ?: continue
        val id = item.optString("deviceId")
        if (id.isBlank() || id == "local") continue
        val name = item.optString("name").replace(invalidName, "").take(128)
        val address = item.optString("root").takeIf { item.optBoolean("official") }
        add(HostRow(id, name.ifBlank { id.take(16) }, item.optBoolean("paired"), address))
    }
}

/** Both native shells host the same modal. Display names never identify a connection. */
internal suspend fun chooseLocation(
    activity: ComponentActivity, hosts: JSONArray, current: String, probe: RemoteHosts,
    localPageActive: (() -> Boolean)? = null, saved: JSONObject? = null,
    fromNotification: Boolean = false,
): JSONObject? {
    if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
    val rows = hostRows(hosts)
    val result = CompletableDeferred<JSONObject?>()
    // Keep the confirmation and shutdown entirely native. The controller sees a dismissed picker.
    fun quit() {
        if (!activity.isFinishing && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            result.complete(null)) {
            DeckQuit.quit(activity, showPausedNotification = true)
        }
    }
    val installed = ChannelSetup(activity).completed
    val view = ComposeView(activity)
    view.setContent {
        DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(activity)) {
            LaunchedEffect(probe) { probe.check(activity, rows, saved) }
            LocationSheet(rows, current, installed, probe, localPageActive,
                quit = if (fromNotification) ::quit else null) { result.complete(it) }
        }
    }
    return try {
        activity.addContentView(view, ViewGroup.LayoutParams(0, 0))
        result.await()
    } finally {
        view.disposeComposition()
        (view.parent as? ViewGroup)?.removeView(view)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocationSheet(
    hosts: List<HostRow>, current: String, installed: Boolean, probe: RemoteHosts,
    localPageActive: (() -> Boolean)?, quit: (() -> Unit)?, finish: (JSONObject?) -> Unit,
) {
    var editing by remember { mutableStateOf<HostRow?>(null) }
    var confirmingQuit by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val host = editing
    val c = DeckTheme.colors
    if (confirmingQuit && quit != null) {
        DeckDialog(
            onDismissRequest = { confirmingQuit = false },
            title = { Text(stringResource(R.string.remote_quit)) },
            text = { Text(stringResource(R.string.remote_quit_warning)) },
            dismissButton = { TextButton({ confirmingQuit = false }) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = { TextButton(quit) { Text(stringResource(R.string.quit_confirm_action), color = c.bad) } },
        )
        return
    }
    if (host != null) {
        EditHost(host, { editing = null }, finish)
        return
    }
    fun choose(action: String, id: String = "") {
        finish(if (id.isNotEmpty() && current == id) null else JSONObject().put("action", action).put("id", id))
    }
    ModalBottomSheet(
        onDismissRequest = { finish(null) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = DeckShapes.SheetTop,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(scroll).padding(bottom = 8.dp)) {
            if (quit != null) {
                ListRow(DeckIcons.Power, stringResource(R.string.remote_quit), first = true,
                    onClick = { confirmingQuit = true })
            }
            Text(stringResource(R.string.remote_locations), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = DeckType.Caption, color = c.ink3)
            ListRow(DeckIcons.Phone, stringResource(R.string.remote_this_phone), first = true,
                detail = when {
                    current == "local" -> stringResource(R.string.remote_current_host)
                    !installed -> stringResource(R.string.remote_required)
                    else -> null
                }, onClick = { choose("local", "local") }) {
                if (localPageActive != null) {
                    com.meixu6693.dshdeck.ui.RuntimeSwitch(active = localPageActive)
                }
            }
            val duplicates = hosts.groupingBy { it.name }.eachCount()
            hosts.forEach { row ->
                val display = if (duplicates[row.name] == 1) row.name else "·${row.id.takeLast(6)}  ${row.name}"
                val state = probe.state(row.id)
                ListRow(DeckIcons.Screens, display, titleMaxLines = 1,
                    titleColor = if (state == RemoteHosts.Status.Offline && current != row.id) c.ink3 else c.ink,
                    detail = stringResource(when {
                        current == row.id -> R.string.remote_current_host
                        state == RemoteHosts.Status.Online -> R.string.remote_online
                        state == RemoteHosts.Status.Offline -> R.string.remote_offline
                        state == RemoteHosts.Status.Gateway -> R.string.remote_site_reachable
                        state == RemoteHosts.Status.Checking -> R.string.remote_probing
                        else -> R.string.remote_unknown_host
                    }),
                    onClick = { choose("host", row.id) },
                ) {
                    IconButton({ editing = row }) {
                        Icon(DeckIcons.Edit, stringResource(R.string.remote_edit_host), tint = c.ink2)
                    }
                }
            }
            ListRow(if (hosts.isEmpty()) DeckIcons.Link else DeckIcons.Screens,
                stringResource(if (hosts.isEmpty()) R.string.remote_connect_title else R.string.remote_manage),
                onClick = { choose("manage") })
        }
    }
}

@Composable
internal fun EditHost(host: HostRow, close: () -> Unit, finish: (JSONObject) -> Unit) {
    val c = DeckTheme.colors
    val local = host.paired || host.address != null
    var confirmation by remember(host) { mutableStateOf<String?>(null) }
    var name by remember(host) { mutableStateOf(host.name) }
    val action = confirmation
    if (action != null) {
        val remove = action == "removeHost"
        DeckDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(stringResource(if (remove) R.string.remote_remove_site else R.string.remote_forget_host)) },
            text = { Text(stringResource(when {
                remove -> R.string.remote_remove_site_help
                host.address != null -> R.string.remote_reset_site_help
                else -> R.string.remote_forget_host_help
            })) },
            dismissButton = { TextButton({ confirmation = null }) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = { TextButton({ finish(JSONObject().put("action", action).put("id", host.id)) }) {
                Text(stringResource(android.R.string.ok))
            } },
        )
        return
    }
    DeckDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.remote_edit_host)) },
        text = {
            Column {
                DeckTextField(name, { if (it.length <= 128 && !invalidName.containsMatchIn(it)) name = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.remote_host_name)) },
                    supportingText = { Text(host.address ?: stringResource(if (local) R.string.remote_local_name_info
                        else R.string.remote_name_info), maxLines = 3) })
                TextButton({ confirmation = "forgetHost" }) { Text(stringResource(R.string.remote_forget_host)) }
                if (local) {
                    TextButton({ confirmation = "removeHost" }) {
                        Text(stringResource(R.string.remote_remove_site), color = c.bad)
                    }
                } else {
                    Text(stringResource(R.string.remote_account_host_info),
                        style = DeckType.Caption, color = c.ink3)
                }
            }
        },
        dismissButton = { TextButton(close) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton({
                finish(JSONObject().put("action", "rename").put("id", host.id).put("name", name.trim()))
            }, enabled = name.isNotBlank() && name.trim() != host.name) {
                Text(stringResource(R.string.remote_save_name))
            }
        },
    )
}

@Composable
internal fun PluginGuide(step: String, later: () -> Unit, proceed: (String) -> Unit) {
    val title = when (step) {
        "load" -> R.string.remote_guide_load_error
        "disabled", "enable" -> R.string.remote_enable_android_use
        "upgrade", "officialUpgrade" -> R.string.remote_guide_upgrade
        "noStream" -> R.string.remote_guide_stream
        "grant" -> R.string.remote_guide_grant
        else -> R.string.remote_guide_install
    }
    val detail = when (step) {
        "load" -> R.string.remote_plugin_load
        "install" -> R.string.remote_site_install
        "enable" -> R.string.remote_site_enable
        "officialUpgrade" -> R.string.remote_site_upgrade
        "upgrade" -> R.string.remote_bridge_required
        "noStream" -> R.string.remote_no_stream
        "disabled" -> R.string.remote_plugin_enable
        "grant" -> R.string.remote_plugin_grant
        else -> R.string.remote_plugin_install
    }
    val (label, command) = when (step) {
        "install" -> R.string.remote_install_action to "install"
        "enable" -> R.string.remote_enable_action to "enable"
        "noStream" -> R.string.remote_guide_reconnect to "reconnect"
        "grant" -> R.string.remote_guide_retry to "phoneReady"
        else -> R.string.remote_guide_retry to "guide"
    }
    DeckDialog(
        onDismissRequest = later,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(detail)) },
        dismissButton = { TextButton(later) { Text(stringResource(R.string.remote_guide_later)) } },
        confirmButton = { TextButton({ proceed(command) }) { Text(stringResource(label)) } },
    )
}
