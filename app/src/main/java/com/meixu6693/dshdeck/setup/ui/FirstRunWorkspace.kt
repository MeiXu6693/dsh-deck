package com.meixu6693.dshdeck.setup.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckSwitch
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.RadioRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.webshell.DeviceDirectories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep the picker mounted when installation changes from downloading to ready. */
@Composable
internal fun FirstRunWorkspace(
    setup: ChannelSetup,
    showFolders: Boolean,
    ready: Boolean,
    onRetry: (() -> Unit)?,
    onBack: () -> Unit,
    onEnter: () -> Unit,
    progress: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val directories = remember { DeviceDirectories(context.applicationContext) }
    val choices = remember { runCatching { directories.choices() }.getOrDefault(emptyList()) }
    val native = NativeDirectoryMounts.enabled
    var access by remember { mutableStateOf(!native || NativeDirectoryMounts.hasAccess()) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var writable by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = !native || NativeDirectoryMounts.hasAccess()
    }
    fun choose(path: String?) {
        if (saving || path == selected) return
        selected = path
        writable = choices.any { it.path == path && it.writable }
        error = null
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                choose(directories.pickedDirectory(uri).path)
            } catch (_: Exception) {
                error = R.string.setup_workspace_unavailable
            }
        }
    }
    fun requestAccess() {
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.packageName, null)))
        } catch (_: ActivityNotFoundException) {
            try { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            catch (_: ActivityNotFoundException) { error = R.string.device_dirs_denied }
        }
    }
    fun enter() {
        if (!ready || saving) return
        val path = selected.takeIf { showFolders }
        val write = writable
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val workspace = path?.let { directories.useForWorkspace(it, write) }
                    setup.markCompleted(workspace)
                }
                onEnter()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = if (path == null) R.string.device_dirs_write_failed else R.string.setup_workspace_unavailable
                saving = false
            }
        }
    }

    BackHandler { if (!saving) onBack() }
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            TopBar(tr(R.string.setup_local_dsh), left = DeckIcons.Back,
                onLeft = { if (!saving) onBack() }, leftLabel = tr(R.string.back))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                progress()
                if (showFolders) {
                    Text(tr(R.string.setup_workspace_title), Modifier.padding(top = 24.dp, bottom = 6.dp),
                        style = DeckType.BodyStrong, color = DeckTheme.colors.ink)
                    FooterNote(tr(R.string.setup_workspace_help), Modifier.padding(bottom = 12.dp))
                    GroupCard {
                        RadioRow(tr(R.string.setup_workspace_private), selected == null, { choose(null) },
                            subtitle = "/workspace", first = true, enabled = !saving)
                        if (native) ListRow(DeckIcons.Shield, tr(R.string.device_dirs_access),
                            subtitle = tr(if (access) R.string.device_dirs_access_on else R.string.device_dirs_access_off),
                            onClick = { if (!saving) requestAccess() }) { RowChevron() }
                        for (item in choices) {
                            RadioRow(item.name, selected == item.path, { choose(item.path) },
                                subtitle = item.path, enabled = !saving)
                        }
                        selected?.takeIf { path -> choices.none { it.path == path } }?.let { path ->
                            RadioRow(path.substringAfterLast('/'), true, {}, subtitle = path, enabled = !saving)
                        }
                        ListRow(DeckIcons.Plus, tr(R.string.device_dirs_add), onClick = {
                            if (!saving) try { picker.launch(null) }
                            catch (_: ActivityNotFoundException) { error = R.string.setup_workspace_unavailable }
                        }, modifier = Modifier.testTag("workspace-pick")) { RowChevron() }
                    }
                    if (selected != null) {
                        GroupCard(Modifier.padding(top = 12.dp)) {
                            ListRow(null, tr(R.string.device_dirs_write), first = true,
                                onClick = { if (!saving) writable = !writable }) {
                                DeckSwitch(writable, { writable = it }, enabled = !saving)
                            }
                        }
                        FooterNote(tr(if (native) R.string.setup_workspace_grant else R.string.setup_workspace_helper),
                            Modifier.padding(vertical = 10.dp))
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                error?.let { FooterNote(tr(it), Modifier.padding(bottom = 8.dp), color = DeckTheme.colors.warn) }
                if (onRetry != null) DeckButton(tr(R.string.channel_setup_retry), onRetry,
                    Modifier.fillMaxWidth().testTag("channel-setup-retry"))
                else if (ready) {
                    if (showFolders && selected != null && !access) {
                        DeckButton(tr(R.string.device_dirs_access), ::requestAccess, Modifier.fillMaxWidth())
                    }
                    DeckButton(tr(R.string.setup_experience_dsh), ::enter,
                        Modifier.fillMaxWidth().testTag("setup-experience-dsh"),
                        enabled = !saving && (!showFolders || selected == null || access))
                }
            }
        }
    }
}
