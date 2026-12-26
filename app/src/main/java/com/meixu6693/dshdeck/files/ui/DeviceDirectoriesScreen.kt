package com.meixu6693.dshdeck.files.ui

import android.content.ActivityNotFoundException
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import com.meixu6693.dshdeck.ui.components.DeckTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.shell.HelperHub
import com.meixu6693.dshdeck.settings.DeviceDirectory
import com.meixu6693.dshdeck.settings.DeviceDirectoryStore
import com.meixu6693.dshdeck.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class DeviceDirectoriesActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val store = DeviceDirectoryStore.get(this)
        val hub = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(this).hub
        setContent {
            DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this)) {
                DeviceDirectoriesScreen(store, hub, ::finish)
            }
        }
    }
}

@Composable
fun DeviceDirectoriesScreen(store: DeviceDirectoryStore, hub: HelperHub, onBack: () -> Unit) {
    val initialDirectories = remember(store) { try { store.directories() } catch (_: IllegalStateException) { null } }
    var writeError by remember(store) { mutableStateOf(initialDirectories == null) }
    var pickerError by remember(store) { mutableStateOf(false) }
    var syncAttempt by remember(store) { mutableIntStateOf(0) }
    val directories by remember(store) {
        store.changes().catch { error ->
            if (error is IllegalStateException) writeError = true else throw error
        }
    }.collectAsState(initialDirectories.orEmpty())
    val syncedRevision by remember(store) { store.syncedRevision() }.collectAsState()
    val shell by hub.shell.collectAsState()
    val grants = try { store.authorizationSnapshot() } catch (_: IllegalStateException) { null }
    val currentRevision = grants?.revision
    val synced = syncedRevision != null && syncedRevision == currentRevision
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    fun persist(onSaved: () -> Unit = {}, write: () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { write() }
                writeError = false
                pickerError = false
                onSaved()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: IllegalStateException) { writeError = true }
            catch (_: IllegalArgumentException) { pickerError = true }
            finally { saving = false }
        }
    }
    fun updateAuthorization(directory: DeviceDirectory, allowed: Boolean, writable: Boolean = false) {
        persist { store.setAuthorization(directory.path, allowed, writable) }
    }
    var editing by remember { mutableStateOf<DeviceDirectory?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            // Only the primary external-storage provider has a path in the helper's shared root.
            require(uri.scheme == "content" && uri.authority == "com.android.externalstorage.documents")
            val id = DocumentsContract.getTreeDocumentId(uri)
            require(id.startsWith("primary:"))
            val relative = id.removePrefix("primary:")
            require(relative.isNotBlank() && !relative.endsWith('/'))
            val name = relative.substringAfterLast('/').trim().take(100)
            persist { store.save(DeviceDirectory("/sdcard/$relative", name, "", "user")) }
        } catch (_: IllegalArgumentException) { pickerError = true }
        catch (_: IllegalStateException) { writeError = true }
    }
    var statuses by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(hub, shell, currentRevision, syncAttempt) {
        if (currentRevision != null) withContext(Dispatchers.IO) {
            try { hub.syncDeviceFiles() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { /* The status remains unsynced. */ }
        }
    }
    LaunchedEffect(hub, shell, currentRevision, synced) {
        statuses = emptyMap()
        if (!synced) return@LaunchedEffect
        statuses = withContext(Dispatchers.IO) {
            grants?.directories.orEmpty().associate { d -> d.path to try {
                hub.listFiles(d.path, null, 1).getString("status").orEmpty()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { "helper_unavailable" } }
        }
    }
    PageScaffold(stringResource(R.string.device_dirs_title), onBack) {
        FooterNote(stringResource(R.string.device_dirs_explanation))
        if (!synced && directories.any { it.allowed }) {
            GroupCard {
                ListRow(null, stringResource(R.string.device_dirs_retry_sync),
                    stringResource(R.string.device_dirs_not_synced), first = true,
                    onClick = { syncAttempt++ }) { RowChevron() }
            }
        }
        for (directory in directories) key(directory.path) {
            GroupCard {
                ListRow(null, directory.name, directory.path, first = true,
                    onClick = { if (!saving) editing = directory }) { RowChevron() }
                val status = when {
                    !directory.allowed -> null
                    !synced -> R.string.device_dirs_not_synced
                    else -> when (statuses[directory.path]) {
                        "ok" -> null
                        "not_found" -> R.string.device_dirs_missing
                        "denied" -> R.string.device_dirs_denied
                        else -> R.string.device_dirs_unknown
                    }
                }
                ListRow(null, stringResource(R.string.device_dirs_authorize), status?.let { stringResource(it) }) {
                    DeckSwitch(directory.allowed, { allowed -> updateAuthorization(directory, allowed) }, enabled = !saving)
                }
                if (directory.allowed) {
                    ListRow(null, stringResource(R.string.device_dirs_write)) {
                        DeckSwitch(directory.writable, { write -> updateAuthorization(directory, true, write) }, enabled = !saving)
                    }
                }
            }
        }
        if (writeError) FooterNote(stringResource(R.string.device_dirs_write_failed))
        if (pickerError) FooterNote(stringResource(R.string.device_dirs_invalid))
        DeckButton(stringResource(R.string.device_dirs_add), onClick = {
            pickerError = false
            try { picker.launch(null) }
            catch (_: ActivityNotFoundException) { pickerError = true }
        }, modifier = Modifier.fillMaxWidth(), enabled = !saving)
    }
    editing?.let { original ->
        var name by remember(original) { mutableStateOf(original.name) }
        var description by remember(original) { mutableStateOf(original.description) }
        fun close() { editing = null }
        DeckDialog(onDismissRequest = ::close, title = { Text(stringResource(R.string.device_dirs_edit)) }, text = {
            Column {
                Text(original.path)
                DeckTextField(name, { name = it.take(100) }, label = { Text(stringResource(R.string.device_dirs_name)) }, modifier = Modifier.fillMaxWidth())
                DeckTextField(description, { description = it.take(1000) }, label = { Text(stringResource(R.string.device_dirs_description)) }, modifier = Modifier.fillMaxWidth())
                if (writeError) Text(stringResource(R.string.device_dirs_write_failed))
                TextButton(enabled = !saving, onClick = {
                    persist(::close) { store.remove(original.path) }
                }) { Text(stringResource(R.string.device_dirs_delete)) }
            }
        }, confirmButton = {
            TextButton(enabled = !saving && name.isNotBlank(), onClick = {
                val edited = original.copy(name = name, description = description)
                persist(::close) { store.save(edited, original.path) }
            }) { Text(stringResource(R.string.device_dirs_save)) }
        }, dismissButton = { TextButton(onClick = ::close) { Text(stringResource(R.string.device_dirs_cancel)) } })
    }
}
