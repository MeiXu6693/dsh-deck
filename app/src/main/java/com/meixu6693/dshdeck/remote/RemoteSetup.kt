package com.meixu6693.dshdeck.remote

import android.graphics.BitmapFactory
import android.util.Base64
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.TextButton
import com.meixu6693.dshdeck.ui.components.DeckDialog
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.setup.ui.SetupAccessScreen
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckLogo
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject

/** Only the current page can return a choice to the packaged client. Never save login fields. */
internal class RemoteSetup(val data: JSONObject = JSONObject()) {
    val kind = data.optString("kind", "loading")
    val result = CompletableDeferred<JSONObject?>()

    fun choose(action: String, index: Int = -1) {
        result.complete(JSONObject().put("action", action).put("index", index))
    }
}

@Composable
internal fun RemoteSetupScreen(
    page: RemoteSetup, window: Window, openBrowser: (String) -> Unit, retryAction: (String) -> Unit, leave: () -> Unit,
) {
    var scanning by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(page)
    // Keep codes, password entry and camera frames private only while visible.
    // Dialogs inherit the activity flag, including the system location sheet.
    val compact = page.data.optBoolean("compact")
    val sensitive = typing || scanning || (page.kind == "login" && !compact) || page.kind in setOf(
        "oauth", "scanner", "origin", "verifyHost", "pairCode", "pairWait",
    )
    if (sensitive) DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = window.attributes.flags and flag == 0
        if (added) window.addFlags(flag)
        onDispose { if (added) window.clearFlags(flag) }
    }
    if (typing) AddressEntry({ typing = false }) { value ->
        typing = false
        scanning = false
        current.result.complete(JSONObject().put("action", "scan").put("manual", true).put("code", value))
    }
    if (page.kind == "scanner") {
        RemoteCamera(typing, { typing = true }, onBack = { page.choose("cancel") }) { code ->
            page.result.complete(JSONObject().put("action", "scan").put("code", code))
        }
        return
    }
    if (scanning) {
        RemoteCamera(typing, { typing = true }, onBack = { scanning = false }) { code ->
            scanning = false
            current.result.complete(JSONObject().put("action", "scan").put("code", code))
        }
        return
    }
    val data = page.data
    val verification = data.optBoolean("verification")
    val hosts = data.optJSONArray("hosts")
    val count = hosts?.length() ?: 0
    var editing by remember(page) { mutableStateOf<HostRow?>(null) }
    editing?.let { row ->
        EditHost(row, { editing = null }) {
            editing = null
            page.result.complete(it)
        }
    }
    val offline = (0 until count).none {
        val row = hosts?.optJSONObject(it)
        row?.optBoolean("online") == true || row?.optBoolean("official") == true
    }
    val error = when (data.optString("problem")) {
        "https" -> R.string.remote_https_required
        "certificate" -> R.string.remote_certificate
        "address" -> R.string.remote_not_dsh
        "directNetwork" -> R.string.remote_site_network
        "siteDenied" -> R.string.remote_site_denied
        "invalid" -> R.string.remote_scan_invalid
        "used" -> R.string.remote_scan_expired
        "conflict" -> R.string.remote_scan_conflict
        "pair" -> R.string.remote_scan_failed
        "required" -> R.string.remote_pair_required
        "login" -> R.string.remote_login_error
        "providers" -> R.string.remote_methods_error
        "qr" -> R.string.remote_qr_error
        "network" -> R.string.remote_hosts_error
        "expired" -> R.string.remote_expired
        "storage" -> R.string.remote_storage_error
        "identity" -> R.string.remote_host_changed
        "unsupported" -> R.string.remote_web_unsupported
        "service" -> R.string.remote_web_service
        "limit" -> R.string.remote_web_limit
        "web" -> R.string.remote_web_failure
        "profile" -> R.string.remote_web_profile
        "connect" -> R.string.remote_host_error
        "rollback" -> R.string.remote_rollback
        "denied" -> R.string.remote_access_changed
        "offline" -> R.string.remote_offline
        "lost" -> R.string.remote_lost
        else -> null
    }
    if (page.kind == "phone") {
        BackHandler(onBack = leave)
        SetupAccessScreen(onEnter = { page.choose("continue") }, remote = true)
        return
    }
    val pairing = page.kind in setOf("origin", "verifyHost", "pairCode", "pairWait")
    val context = LocalContext.current
    val localReady = remember(context) { ChannelSetup(context).completed }
    val title = when (page.kind) {
        "origin" -> R.string.remote_pair_origin
        "verifyHost" -> R.string.remote_pair_confirm
        "pairCode" -> R.string.remote_pair_code
        "pairWait" -> if (data.optBoolean("approved")) R.string.remote_pair_approved else R.string.remote_pair_busy
        "login" -> when {
            compact -> R.string.remote_connect_title
            verification -> R.string.remote_otp
            else -> R.string.remote_sign_in
        }
        "oauth" -> R.string.remote_sign_in
        "hosts" -> when {
            count == 0 && error == null -> R.string.remote_empty
            count > 0 && offline -> R.string.remote_asleep
            else -> R.string.remote_hosts
        }
        "retry" -> R.string.remote_retry_title
        "openingWeb" -> R.string.remote_web_open
        "auth" -> R.string.remote_auth_wait
        "refresh" -> R.string.remote_loading_hosts
        else -> R.string.remote_loading
    }
    val intro = when (page.kind) {
        "retry" -> R.string.remote_retry_help
        "origin" -> R.string.remote_pair_origin_help
        "verifyHost" -> R.string.remote_pair_confirm_help
        "pairCode" -> R.string.remote_pair_code_help
        "login" -> null
        "oauth" -> R.string.remote_qr_return
        "hosts" -> when {
            count == 0 && error == null -> R.string.remote_empty_intro
            count > 0 && offline -> R.string.remote_asleep_intro
            else -> null
        }
        else -> null
    }
    fun back() {
        when {
            page.kind == "retry" -> retryAction("manage")
            pairing -> page.choose("cancel")
            page.kind == "oauth" || verification ||
                (page.kind == "login" && (!compact || data.optBoolean("saved"))) -> page.choose("back")
            else -> leave()
        }
    }
    BackHandler(onBack = ::back)
    val colors = DeckTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            TopBar("", left = DeckIcons.Back, onLeft = ::back, leftLabel = tr(R.string.back))
            Column(Modifier.weight(1f).windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DeckLogo(60.dp, Modifier.padding(top = 8.dp))
                    Text(when (page.kind) {
                        "oauth" -> data.getString("provider")
                        "retry" -> tr(title, data.optString("name"))
                        else -> tr(title)
                    },
                        Modifier.padding(top = 16.dp), style = DeckType.LargeTitle, color = colors.ink,
                        textAlign = TextAlign.Center)
                    if (intro != null) Text(tr(intro), Modifier.padding(top = 8.dp, start = 8.dp, end = 8.dp),
                        style = DeckType.Value, color = colors.ink2, textAlign = TextAlign.Center)
                    if (error != null) FooterNote(tr(error), Modifier.padding(top = 16.dp), colors.bad)
                    when (page.kind) {
                        "origin", "verifyHost", "pairCode", "pairWait" -> PairingDetails(page)
                        "retry" -> {
                            DeckButton(tr(R.string.remote_retry_now), { retryAction("again") },
                                Modifier.padding(top = 18.dp).fillMaxWidth())
                            DeckButton(tr(R.string.remote_locations), { retryAction("manage") },
                                Modifier.fillMaxWidth(), ButtonKind.Secondary)
                            DeckButton(tr(R.string.remote_disconnect), { retryAction("disconnect") },
                                Modifier.fillMaxWidth(), ButtonKind.Text)
                        }
                        "login" -> if (compact) {
                            GroupLabel(tr(R.string.remote_official_title), Modifier.padding(top = 18.dp))
                            GroupCard {
                                ListRow(DeckIcons.Screens, tr(R.string.remote_official_scan), first = true,
                                    onClick = { scanning = true }) { RowChevron() }
                                ListRow(DeckIcons.Link, tr(R.string.remote_address),
                                    onClick = { typing = true }) { RowChevron() }
                            }
                            GroupLabel(tr(R.string.remote_plugin_title), Modifier.padding(top = 16.dp))
                            GroupCard {
                                ListRow(DeckIcons.Screens, tr(R.string.remote_plugin_scan), first = true,
                                    onClick = { scanning = true }) { RowChevron() }
                                val signedIn = data.optBoolean("account")
                                ListRow(DeckIcons.Person, tr(if (signedIn) R.string.remote_logout else R.string.remote_sign_in),
                                    onClick = { page.choose(if (signedIn) "logout" else "account") }) { RowChevron() }
                            }
                            if (hosts != null && count > 0) {
                                val rows = remember(page) { hostRows(hosts) }
                                GroupLabel(tr(R.string.remote_saved), Modifier.padding(top = 16.dp))
                                GroupCard {
                                    rows.forEachIndexed { i, row ->
                                        ListRow(DeckIcons.Screens, row.name, first = i == 0, titleMaxLines = 2,
                                            subtitle = row.address ?: tr(if (row.paired) R.string.remote_paired
                                                else R.string.remote_plugin_title),
                                            onClick = { page.choose("host", i) }) {
                                            IconButton({ editing = row }) {
                                                Icon(DeckIcons.Edit, tr(R.string.remote_edit_host), tint = colors.ink2)
                                            }
                                        }
                                    }
                                }
                            }
                        } else SignIn(page, verification)
                        "oauth" -> {
                            val image = remember(page) {
                                val bytes = Base64.decode(data.getString("image"), Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
                            }
                            DeckButton(tr(R.string.remote_browser), { openBrowser(data.getString("url")) },
                                Modifier.padding(top = 20.dp).fillMaxWidth())
                            GroupCard(Modifier.padding(top = 16.dp)) {
                                Image(image, tr(R.string.remote_qr_hint),
                                    Modifier.align(Alignment.CenterHorizontally).padding(16.dp).size(208.dp),
                                    filterQuality = FilterQuality.None)
                                FooterNote(tr(R.string.remote_qr_hint))
                            }
                            DeckButton(tr(R.string.remote_back_login), { page.choose("back") },
                                Modifier.fillMaxWidth(), ButtonKind.Text)
                        }
                        "hosts" -> {
                            if (count > 0 && hosts != null) GroupCard(Modifier.padding(top = 20.dp)) {
                                for (i in 0 until count) {
                                    val host = hosts.getJSONObject(i)
                                    ListRow(DeckIcons.Screens, host.getString("name"),
                                        subtitle = tr(when {
                                            host.optBoolean("official") -> R.string.remote_official
                                            !host.has("online") -> R.string.remote_unknown_host
                                            host.optBoolean("online") -> R.string.remote_online
                                            else -> R.string.remote_offline
                                        }),
                                        first = i == 0, titleMaxLines = 2,
                                        onClick = { page.choose("host", i) },
                                    ) { RowChevron() }
                                }
                            }
                            DeckButton(tr(if (count > 0) R.string.remote_manage else R.string.remote_connect_title),
                                { page.choose("manage") }, Modifier.padding(top = 18.dp).fillMaxWidth(), ButtonKind.Secondary)
                        }
                    }
                }
                val allowSkip = page.kind == "hosts" && offline
                if ((compact && !data.optBoolean("saved")) || allowSkip) {
                    if (allowSkip && !localReady) FooterNote(tr(R.string.remote_skip_help))
                    val label = when {
                        allowSkip -> R.string.remote_skip
                        localReady -> R.string.remote_local_ready
                        else -> R.string.remote_return_local
                    }
                    DeckButton(tr(label), { if (allowSkip) page.choose("skip") else leave() },
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), ButtonKind.Secondary)
                }
            }
        }
    }
}

@Composable
private fun AddressEntry(cancel: () -> Unit, submit: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    DeckDialog(
        onDismissRequest = cancel,
        title = { Text(tr(R.string.remote_address)) },
        text = {
            DeckTextField(value, { if (it.length <= 2400) value = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("https://") }, supportingText = { Text(tr(R.string.remote_address_help)) },
                visualTransformation = if ('?' in value || '#' in value) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        },
        dismissButton = { TextButton(cancel) { Text(tr(android.R.string.cancel)) } },
        confirmButton = {
            TextButton({ submit(value.trim()) }, enabled = value.isNotBlank()) { Text(tr(R.string.remote_connect_now)) }
        },
    )
}

@Composable
private fun PairingDetails(page: RemoteSetup) {
    val data = page.data
    val colors = DeckTheme.colors
    if (page.kind != "pairWait") {
        GroupCard(Modifier.padding(top = 20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (page.kind == "pairCode") {
                    Text(data.getString("digits"), style = DeckType.Display, color = colors.accent)
                    Text(tr(R.string.remote_pair_wait), Modifier.padding(top = 8.dp),
                        style = DeckType.Caption, color = colors.ink2)
                } else {
                    Text(RemoteNetwork.HOST, style = DeckType.BodyStrong, color = colors.ink)
                    if (page.kind == "verifyHost") {
                        Text(data.getString("name"), Modifier.padding(top = 8.dp),
                            style = DeckType.Title, color = colors.ink)
                        Text(data.getString("deviceId"), Modifier.padding(top = 8.dp),
                            style = DeckType.Caption, color = colors.ink2)
                        Text(data.getString("fingerprint").chunked(8).joinToString(" "),
                            Modifier.padding(top = 8.dp), style = DeckType.Caption, color = colors.ink,
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
    if (page.kind == "origin" || page.kind == "verifyHost") {
        DeckButton(tr(if (page.kind == "origin") R.string.remote_pair_read else R.string.remote_pair_start),
            { page.choose("accept") }, Modifier.padding(top = 20.dp).fillMaxWidth())
    }
    DeckButton(tr(R.string.remote_pair_cancel), { page.choose("cancel") },
        Modifier.padding(top = 12.dp).fillMaxWidth(), ButtonKind.Secondary)
}

@Composable
private fun SignIn(page: RemoteSetup, verification: Boolean) {
    val providers = page.data.optJSONArray("providers")
    var email by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    if (!verification) {
        if (providers != null && providers.length() > 0) {
            GroupLabel(tr(R.string.remote_login_method), Modifier.padding(top = 12.dp))
            GroupCard {
                for (i in 0 until providers.length()) {
                    ListRow(DeckIcons.Link, providers.getString(i), first = i == 0,
                        onClick = { page.choose("provider", i) }) { RowChevron() }
                }
            }
        } else if (!page.data.optBoolean("loading")) {
            DeckButton(tr(R.string.remote_retry_methods), { page.choose("back") },
                Modifier.fillMaxWidth(), ButtonKind.Text)
        }
        GroupLabel(tr(R.string.remote_login_account), Modifier.padding(top = 12.dp))
    }
    GroupCard(Modifier.padding(top = if (verification) 20.dp else 0.dp)) {
        Column(Modifier.padding(16.dp)) {
            if (!verification) DeckTextField(email, { email = it }, singleLine = true,
                placeholder = { Text(tr(R.string.remote_email)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            DeckTextField(secret, { secret = it }, singleLine = true,
                modifier = Modifier.padding(top = if (verification) 0.dp else 10.dp),
                placeholder = { Text(tr(if (verification) R.string.remote_otp else R.string.remote_password)) },
                keyboardOptions = KeyboardOptions(keyboardType = if (verification) KeyboardType.NumberPassword else KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation())
            DeckButton(tr(if (verification) R.string.remote_verify else R.string.remote_login_button), {
                page.result.complete(JSONObject().put("action", "submit").put("email", email.trim()).put("secret", secret))
                secret = ""
            }, Modifier.padding(top = 12.dp).fillMaxWidth(), enabled = secret.isNotEmpty() && (verification || email.isNotBlank()))
        }
    }
    if (verification) DeckButton(tr(R.string.remote_back_login), { page.choose("back") },
        Modifier.fillMaxWidth(), ButtonKind.Text)
}
