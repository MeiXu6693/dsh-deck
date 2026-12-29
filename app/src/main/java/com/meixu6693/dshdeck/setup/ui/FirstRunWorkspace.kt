package com.meixu6693.dshdeck.setup.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.components.DeckSwitch
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RadioRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.webshell.DeviceDirectories

/** The folder choices stay inside the DSH connection page while installation runs. */
@Composable
internal fun FirstRunWorkspace(
    directories: DeviceDirectories,
    selected: String?,
    writable: Boolean,
    access: Boolean,
    saving: Boolean,
    onSelection: (String?, Boolean) -> Unit,
    onError: (Int) -> Unit,
) {
    val context = LocalContext.current
    val choices = remember(directories) { runCatching { directories.choices() }.getOrDefault(emptyList()) }
    val native = NativeDirectoryMounts.enabled
    val canPick = !saving && access
    fun choose(path: String?) {
        if (saving || path == selected || (path != null && !access)) return
        // New workspaces start writable. Never promote a previously read-only grant.
        val existing = choices.firstOrNull { it.path == path && it.allowed }
        onSelection(path, path != null && (existing?.writable ?: true))
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && directories.hasAccess) {
            try {
                choose(directories.pickedDirectory(uri).path)
            } catch (_: Exception) {
                onError(R.string.setup_workspace_unavailable)
            }
        }
    }
    fun requestAccess() {
        try {
            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.packageName, null)))
        } catch (_: ActivityNotFoundException) {
            try { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            catch (_: ActivityNotFoundException) { onError(R.string.device_dirs_denied) }
        }
    }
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
                subtitle = item.path, enabled = canPick)
        }
        selected?.takeIf { path -> choices.none { it.path == path } }?.let { path ->
            RadioRow(path.substringAfterLast('/'), true, {}, subtitle = path, enabled = canPick)
        }
        ListRow(DeckIcons.Plus, tr(R.string.device_dirs_add),
            onClick = if (!canPick) null else ({
                try { picker.launch(null) }
                catch (_: ActivityNotFoundException) { onError(R.string.setup_workspace_unavailable) }
            }),
            modifier = Modifier.testTag("workspace-pick")
                .then(if (canPick) Modifier else Modifier.alpha(0.4f).semantics { disabled() }),
        ) { RowChevron() }
    }
    if (selected != null && access) {
        GroupCard(Modifier.padding(top = 12.dp)) {
            ListRow(null, tr(R.string.device_dirs_write), first = true,
                onClick = { if (!saving) onSelection(selected, !writable) }) {
                DeckSwitch(writable, { onSelection(selected, it) }, enabled = !saving)
            }
        }
        FooterNote(tr(if (native) R.string.setup_workspace_grant else R.string.setup_workspace_helper),
            Modifier.padding(vertical = 10.dp))
    }
}
