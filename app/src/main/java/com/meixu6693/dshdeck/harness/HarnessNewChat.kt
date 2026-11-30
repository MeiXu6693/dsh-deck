package com.meixu6693.dshdeck.harness

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun HarnessNewChat(onDismiss: () -> Unit, onDeck: (() -> Unit)?, onHarness: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val runtime = remember(context) { HarnessRuntime(context) }
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(runtime.installed) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    val catalog = remember(context) { HarnessReleaseCatalog(context) }
    var stable by remember { mutableStateOf<ApprovedHarnessRelease?>(null) }
    LaunchedEffect(onDeck == null, ready) {
        if (onDeck == null && !ready) {
            try {
                stable = catalog.channels(null)[HarnessChannel.Latest]?.compatible
                if (stable == null && status == null) status = R.string.harness_runtime_no_verified_release
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (status == null) status = R.string.harness_runtime_check_failed
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                runtime.install(uri)
                ready = true
                status = R.string.harness_runtime_installed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = R.string.harness_runtime_import_failed
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (onDeck == null) "DeepSeek Harness" else stringResource(R.string.harness_choose_engine)) },
        text = {
            Column {
                stable?.takeUnless { ready }?.let { release ->
                    val size = android.text.format.Formatter.formatShortFileSize(context, release.bundleBytes)
                    Text(stringResource(R.string.harness_runtime_release_details, release.runtimeVersion, size))
                }
                TextButton(onClick = { importer.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = !busy) {
                    Text(stringResource(R.string.harness_runtime_import))
                }
                if (ready && onDeck != null) TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        status = if (runtime.rollback()) R.string.harness_runtime_installed else R.string.harness_runtime_no_previous
                    }
                }) { Text(stringResource(R.string.harness_runtime_rollback)) }
                status?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            val release = stable
            if (!ready && release != null) {
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        status = null
                        try {
                            catalog.install(release)
                            onHarness()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status = R.string.harness_runtime_import_failed
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.harness_runtime_download_start)) }
            } else TextButton(onClick = onHarness, enabled = ready && !busy) { Text("DeepSeek Harness") }
        },
        dismissButton = {
            if (onDeck != null) TextButton(onClick = onDeck, enabled = !busy) { Text("Deck") }
        },
    )
}
