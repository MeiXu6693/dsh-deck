package com.meixu6693.dshdeck.remote

import android.view.ViewGroup
import android.view.WindowManager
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
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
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
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

internal class RemotePrompt(
    val title: String, val detail: String, val owner: String?, val id: String?,
    val automatic: Boolean, val connect: Boolean,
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
            var seconds by remember(prompt) { mutableIntStateOf(5) }
            val view = LocalView.current
            if (prompt.automatic) LaunchedEffect(prompt) {
                while (seconds > 0) {
                    delay(1000)
                    if (!view.hasWindowFocus()) {
                        prompt.dismiss()
                        return@LaunchedEffect
                    }
                    seconds--
                }
                prompt.answer.complete(true)
            }
            TextButton({ prompt.answer.complete(true) }) {
                Text(when {
                    prompt.automatic -> stringResource(R.string.remote_reconnect, seconds)
                    prompt.connect -> stringResource(R.string.remote_connect_now)
                    else -> stringResource(android.R.string.ok)
                })
            }
        },
    )
}

private data class HostRow(val id: String, val name: String, val online: Boolean)
private val invalidName = Regex("[\\p{Cc}\\p{Cf}]")

/** Both native shells host the same modal. Display names never identify a connection. */
internal suspend fun chooseLocation(
    activity: ComponentActivity, hosts: JSONArray, current: String, signedIn: Boolean = true,
): JSONObject? {
    if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
    val rows = buildList {
        for (i in 0 until hosts.length()) {
            val item = hosts.optJSONObject(i) ?: continue
            val id = item.optString("deviceId")
            if (id.isBlank() || id == "local") continue
            val name = item.optString("name").replace(invalidName, "").take(128)
            add(HostRow(id, name.ifBlank { id.take(16) }, current == id || item.optBoolean("online")))
        }
    }
    val result = CompletableDeferred<JSONObject?>()
    val installed = ChannelSetup(activity).completed
    val view = ComposeView(activity)
    view.setContent {
        DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(activity)) {
            LocationSheet(rows, current, installed, signedIn) { result.complete(it) }
        }
    }
    val secure = WindowManager.LayoutParams.FLAG_SECURE
    val restore = activity.window.attributes.flags and secure == 0
    if (restore) activity.window.addFlags(secure)
    return try {
        activity.addContentView(view, ViewGroup.LayoutParams(0, 0))
        result.await()
    } finally {
        view.disposeComposition()
        (view.parent as? ViewGroup)?.removeView(view)
        if (restore) activity.window.clearFlags(secure)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocationSheet(
    hosts: List<HostRow>, current: String, installed: Boolean, signedIn: Boolean, finish: (JSONObject?) -> Unit,
) {
    var editing by remember { mutableStateOf<HostRow?>(null) }
    val scroll = rememberScrollState()
    val host = editing
    val c = DeckTheme.colors
    if (host != null) {
        var forgetting by remember(host) { mutableStateOf(false) }
        if (forgetting) {
            DeckDialog(
                onDismissRequest = { forgetting = false },
                title = { Text(stringResource(R.string.remote_forget_host)) },
                text = { Text(stringResource(R.string.remote_forget_host_help)) },
                dismissButton = { TextButton({ forgetting = false }) { Text(stringResource(android.R.string.cancel)) } },
                confirmButton = { TextButton({
                    finish(JSONObject().put("action", "forgetHost").put("id", host.id))
                }) { Text(stringResource(android.R.string.ok)) } },
            )
            return
        }
        var name by remember(host) { mutableStateOf(host.name) }
        fun cancel() { editing = null }
        DeckDialog(
            onDismissRequest = ::cancel,
            title = { Text(stringResource(R.string.remote_edit_host)) },
            text = {
                Column {
                    DeckTextField(name, { if (it.length <= 128 && !invalidName.containsMatchIn(it)) name = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.remote_host_name)) },
                        supportingText = { Text(stringResource(R.string.remote_name_info)) })
                    if (current != host.id) TextButton({ forgetting = true }) {
                        Text(stringResource(R.string.remote_forget_host), color = c.bad)
                    }
                }
            },
            dismissButton = { TextButton(::cancel) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                TextButton({
                    finish(JSONObject().put("action", "rename").put("id", host.id).put("name", name.trim()))
                }, enabled = name.isNotBlank() && name.trim() != host.name) {
                    Text(stringResource(R.string.remote_save_name))
                }
            },
        )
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
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(scroll).padding(bottom = 8.dp)) {
            Text(stringResource(R.string.remote_locations), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = DeckType.Caption, color = c.ink3)
            ListRow(DeckIcons.Phone, stringResource(R.string.remote_local), first = true,
                detail = when {
                    current == "local" -> stringResource(R.string.remote_current_host)
                    !installed -> stringResource(R.string.remote_required)
                    else -> null
                }, onClick = { choose("local", "local") })
            val duplicates = hosts.groupingBy { it.name }.eachCount()
            hosts.forEach { row ->
                val display = if (duplicates[row.name] == 1) row.name else "·${row.id.takeLast(6)}  ${row.name}"
                ListRow(DeckIcons.Screens, display, titleMaxLines = 1,
                    titleColor = if (row.online) c.ink else c.ink3,
                    detail = when {
                        current == row.id -> stringResource(R.string.remote_current_host)
                        !row.online -> stringResource(R.string.remote_offline)
                        else -> null
                    },
                    onClick = { choose("host", row.id) },
                ) {
                    IconButton({ editing = row }) {
                        Icon(DeckIcons.Edit, stringResource(R.string.remote_edit_host), tint = c.ink2)
                    }
                }
            }
            ListRow(DeckIcons.Plus, stringResource(R.string.remote_add_host), onClick = { choose("add") })
            ListRow(if (signedIn) DeckIcons.Refresh else DeckIcons.Person,
                stringResource(if (signedIn) R.string.remote_refresh else R.string.remote_sign_in),
                onClick = { choose("refresh") })
        }
    }
}

@Composable
internal fun PluginGuide(step: String, later: () -> Unit, proceed: (String) -> Unit) {
    val title = when (step) {
        "upgrade" -> R.string.remote_guide_upgrade
        "helper" -> R.string.remote_permissions
        "noStream" -> R.string.remote_guide_stream
        "grant" -> R.string.remote_guide_grant
        else -> R.string.remote_guide_install
    }
    val detail = when (step) {
        "upgrade" -> R.string.remote_bridge_required
        "helper" -> R.string.remote_helper_required
        "noStream" -> R.string.remote_no_stream
        "disabled" -> R.string.remote_plugin_enable
        "grant" -> R.string.remote_plugin_grant
        else -> R.string.remote_plugin_install
    }
    val (label, command) = when (step) {
        "upgrade" -> R.string.remote_update to "update"
        "helper" -> R.string.remote_permissions to "permissions"
        "noStream" -> R.string.remote_guide_reconnect to "reconnect"
        "grant" -> R.string.remote_guide_retry_phone to "phone"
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
