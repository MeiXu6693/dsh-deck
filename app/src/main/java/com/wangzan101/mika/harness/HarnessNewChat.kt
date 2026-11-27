package com.wangzan101.mika.harness

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun HarnessNewChat(onDismiss: () -> Unit, onMika: () -> Unit, onHarness: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val runtime = remember(context) { HarnessRuntime(context) }
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(runtime.installed) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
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
        title = { Text(stringResource(R.string.harness_choose_engine)) },
        text = {
            Column {
                TextButton(onClick = { importer.launch(arrayOf("application/zip", "application/octet-stream")) }, enabled = !busy) {
                    Text(stringResource(R.string.harness_runtime_import))
                }
                if (ready) TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        status = if (runtime.rollback()) R.string.harness_runtime_installed else R.string.harness_runtime_no_previous
                    }
                }) { Text(stringResource(R.string.harness_runtime_rollback)) }
                status?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            TextButton(onClick = onHarness, enabled = ready && !busy) { Text("DeepSeek Harness") }
        },
        dismissButton = {
            TextButton(onClick = onMika, enabled = !busy) { Text("Mika") }
        },
    )
}
