package com.wangzan101.mika.harness

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SegmentedControl
import com.wangzan101.mika.ui.theme.MikaIcons
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

@Composable
internal fun HarnessSettingsScreen(
    store: ProviderStore,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenPhone: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val settings = remember(context) { HarnessSettings(context) }
    PageScaffold(stringResource(R.string.harness_settings_title), onBack) {
        GroupLabel(stringResource(R.string.harness_tab_runtime))
        RuntimePanel()
        ModelPanel(settings, store, onOpenModels)
        PermissionPanel(settings, onOpenPhone)
    }
}

@Composable
private fun RuntimePanel() {
    val context = LocalContext.current.applicationContext
    val runtime = remember(context) { HarnessRuntime(context) }
    val scope = rememberCoroutineScope()
    var version by remember { mutableStateOf(runtime.activeVersion) }
    var previous by remember { mutableStateOf(runtime.previousVersion) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    var latest by remember { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                runtime.install(uri)
                version = runtime.activeVersion
                previous = runtime.previousVersion
                message = R.string.harness_runtime_installed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = R.string.harness_runtime_import_failed
            } finally {
                busy = false
            }
        }
    }
    GroupCard {
        ListRow(MikaIcons.Spark, stringResource(R.string.harness_runtime_version), first = true) {
            RowValue(version ?: stringResource(R.string.harness_runtime_not_installed))
        }
        ListRow(
            MikaIcons.Clock, stringResource(R.string.harness_runtime_check),
            onClick = if (busy) null else ({
                scope.launch {
                    busy = true
                    message = null
                    try { latest = latestVersion() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = R.string.harness_runtime_check_failed }
                    finally { busy = false }
                }
            }),
            modifier = Modifier.testTag("harness-runtime-check"),
        ) {
            latest?.let { RowValue(it) }
            RowChevron()
        }
        ListRow(
            MikaIcons.Paperclip, stringResource(R.string.harness_runtime_import),
            onClick = if (busy) null else ({ importer.launch(arrayOf("application/zip", "application/octet-stream")) }),
            modifier = Modifier.testTag("harness-runtime-import"),
        ) { RowChevron() }
        if (previous != null) ListRow(
            MikaIcons.Clock, stringResource(R.string.harness_runtime_rollback),
            onClick = if (busy) null else ({
                scope.launch {
                    if (runtime.rollback()) {
                        version = runtime.activeVersion
                        previous = runtime.previousVersion
                        message = R.string.harness_runtime_installed
                    }
                }
            }),
            modifier = Modifier.testTag("harness-runtime-rollback"),
        ) { RowValue(previous.orEmpty()); RowChevron() }
    }
    val status = if (busy) R.string.harness_runtime_busy else message
    status?.let { FooterNote(stringResource(it)) }
    if (version == null && status == null) FooterNote(stringResource(R.string.harness_runtime_footer))
}

@Composable
private fun ModelPanel(settings: HarnessSettings, store: ProviderStore, onOpenModels: () -> Unit) {
    val providers by store.providers.collectAsState()
    var provider by remember { mutableStateOf(settings.provider) }
    val configured = remember(provider, providers) { provider.configured(store) }
    GroupLabel(stringResource(R.string.harness_provider))
    GroupCard {
        SegmentedControl(
            listOf(stringResource(R.string.phone_transport_auto), "OpenCode Go", "DeepSeek"),
            provider.ordinal, { provider = HarnessProvider.entries[it]; settings.provider = provider },
            Modifier.padding(12.dp),
            tags = HarnessProvider.entries.map { "harness-provider-${it.name.lowercase()}" },
        )
    }
    GroupCard {
        ListRow(MikaIcons.Spark, stringResource(R.string.harness_model), first = true) {
            RowValue(configured?.model ?: stringResource(R.string.settings_not_set))
        }
        ListRow(MikaIcons.Link, stringResource(R.string.harness_manage_provider), onClick = onOpenModels) {
            RowChevron()
        }
    }
    FooterNote(stringResource(R.string.harness_model_footer))
}

@Composable
private fun PermissionPanel(settings: HarnessSettings, onOpenPhone: () -> Unit) {
    var permission by remember { mutableStateOf(settings.filePermission) }
    GroupLabel(stringResource(R.string.harness_file_permission))
    GroupCard {
        SegmentedControl(
            listOf(stringResource(R.string.harness_permission_workspace), stringResource(R.string.harness_permission_readonly)),
            permission.ordinal, { permission = HarnessFilePermission.entries[it]; settings.filePermission = permission },
            Modifier.padding(12.dp),
            tags = listOf("harness-permission-workspace", "harness-permission-readonly"),
        )
    }
    FooterNote(stringResource(R.string.harness_permission_footer))
    GroupCard {
        ListRow(
            MikaIcons.Phone, stringResource(R.string.settings_phone_ops), first = true,
            onClick = onOpenPhone, modifier = Modifier.testTag("harness-phone-setup"),
        ) { RowChevron() }
    }
    FooterNote(stringResource(R.string.harness_phone_footer))
}

private val registry = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()

private suspend fun latestVersion(): String = withContext(Dispatchers.IO) {
    val request = Request.Builder().url("https://registry.npmjs.org/-/package/@deepseek-ai/dsh/dist-tags").build()
    registry.newCall(request).execute().use { response ->
        check(response.isSuccessful)
        val body = requireNotNull(response.body).string()
        val latest = requireNotNull(Json.parseToJsonElement(body).jsonObject["latest"]).jsonPrimitive.content
        require(latest.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")))
        latest
    }
}
