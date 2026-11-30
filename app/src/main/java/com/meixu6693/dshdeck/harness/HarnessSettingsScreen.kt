package com.meixu6693.dshdeck.harness

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckSwitch
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.SegmentedControl
import com.meixu6693.dshdeck.ui.theme.DeckIcons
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
    onOpenAppUpdates: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val settings = remember(context) { HarnessSettings(context) }
    PageScaffold(stringResource(R.string.harness_settings_title), onBack) {
        GroupLabel(stringResource(R.string.harness_tab_runtime))
        RuntimePanel(settings, onOpenAppUpdates)
        ModelPanel(settings, store, onOpenModels)
        PermissionPanel(onOpenPhone)
        if (BuildConfig.HARNESS_PRODUCT) {
            var resident by remember { mutableStateOf(settings.keepResident) }
            GroupLabel(stringResource(R.string.harness_schedule_title))
            GroupCard {
                ListRow(DeckIcons.Clock, stringResource(R.string.harness_schedule_resident), first = true) {
                    DeckSwitch(resident, { enabled ->
                        settings.keepResident = enabled
                        resident = enabled
                        HarnessWakeService.start(context)
                    })
                }
            }
            FooterNote(stringResource(R.string.harness_schedule_resident_summary))
        }
    }
}

@Composable
internal fun RuntimePanel(settings: HarnessSettings, onOpenAppUpdates: () -> Unit, standalone: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val runtime = remember(context) { HarnessRuntime(context) }
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(runtime.activeIdentity) }
    val version = installed?.version
    var previous by remember { mutableStateOf(runtime.previousVersion) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    var latest by remember { mutableStateOf<String?>(null) }
    val catalog = remember(context) { HarnessReleaseCatalog(context) }
    var channel by remember(settings) { mutableStateOf(settings.updateChannel) }
    var statuses by remember { mutableStateOf<Map<HarnessChannel, HarnessReleaseCatalog.ChannelStatus>?>(null) }
    val product = BuildConfig.HARNESS_PRODUCT
    val selected = statuses?.get(channel)
    val upgrade = selected?.upgradeNeedsApk
    var pending by remember(settings) { mutableStateOf(settings.pendingRuntimeUpdate(BuildConfig.VERSION_CODE)) }

    suspend fun refresh() {
        statuses = catalog.channels(runtime.activeIdentity)
    }

    fun download(release: ApprovedHarnessRelease) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                catalog.install(release)
                settings.clearPendingRuntimeUpdate()
                pending = null
                installed = runtime.activeIdentity
                message = R.string.harness_runtime_installed
            } catch (e: CancellationException) {
                throw e
            } catch (_: HarnessRuntime.UpgradeNotVerified) {
                message = R.string.harness_runtime_upgrade_not_verified
            } catch (_: Exception) {
                message = R.string.harness_runtime_import_failed
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(product, installed) {
        if (product) {
            try {
                refresh()
                pending?.let { original ->
                    channel = original.channel
                    val release = statuses?.get(original.channel)?.compatibleReleases
                        ?.firstOrNull { it.runtime == original.runtime }
                    if (release != null) {
                        if (release.runtime == installed) {
                            settings.clearPendingRuntimeUpdate()
                            pending = null
                        } else download(release)
                    }
                }
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = R.string.harness_runtime_check_failed }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                runtime.install(uri)
                installed = runtime.activeIdentity
                previous = runtime.previousVersion
                message = R.string.harness_runtime_installed
            } catch (e: CancellationException) {
                throw e
            } catch (_: HarnessRuntime.UpgradeNotVerified) {
                message = R.string.harness_runtime_upgrade_not_verified
            } catch (_: Exception) {
                message = R.string.harness_runtime_import_failed
            } finally {
                busy = false
            }
        }
    }
    GroupCard {
        ListRow(DeckIcons.Spark, stringResource(R.string.harness_runtime_version), first = true) {
            RowValue(version ?: stringResource(R.string.harness_runtime_not_installed))
        }
        if (product) {
            if (!standalone) ListRow(DeckIcons.Refresh, stringResource(R.string.harness_app_updates), onClick = onOpenAppUpdates) { RowChevron() }
            ListRow(DeckIcons.Clock, stringResource(R.string.harness_runtime_updates),
                onClick = if (busy) null else ({
                    scope.launch {
                        busy = true
                        message = null
                        try { refresh() }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { message = R.string.harness_runtime_check_failed }
                        finally { busy = false }
                    }
                })) { RowChevron() }
        }
        if (!product) ListRow(
            DeckIcons.Clock, stringResource(R.string.harness_runtime_check),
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
            DeckIcons.Paperclip, stringResource(R.string.harness_runtime_import),
            onClick = if (busy) null else ({ importer.launch(arrayOf("application/zip", "application/octet-stream")) }),
            modifier = Modifier.testTag("harness-runtime-import"),
        ) { RowChevron() }
        if (previous != null) ListRow(
            DeckIcons.Clock, stringResource(R.string.harness_runtime_rollback),
            onClick = if (busy) null else ({
                scope.launch {
                    if (runtime.rollback()) {
                        installed = runtime.activeIdentity
                        previous = runtime.previousVersion
                        message = R.string.harness_runtime_installed
                    }
                }
            }),
            modifier = Modifier.testTag("harness-runtime-rollback"),
        ) { RowValue(previous.orEmpty()); RowChevron() }
    }
    if (product) {
        if (!standalone) SegmentedControl(
            HarnessChannel.entries.map { it.tag }, channel.ordinal,
            { if (!busy) { channel = HarnessChannel.entries[it]; settings.updateChannel = channel } },
            Modifier.padding(vertical = 8.dp),
        )
        val release = selected?.compatible
        when {
            release != null || upgrade != null -> GroupCard {
                if (release != null) {
                    val size = android.text.format.Formatter.formatShortFileSize(context, release.bundleBytes)
                    val updatable = release.runtime != installed
                    ListRow(DeckIcons.Spark, stringResource(R.string.harness_runtime_release_details, release.runtimeVersion, size),
                        first = true, onClick = if (busy || !updatable) null else ({ download(release) })) {
                        if (updatable) RowChevron()
                    }
                }
                if (upgrade != null) {
                    val size = android.text.format.Formatter.formatShortFileSize(context, upgrade.bundleBytes)
                    ListRow(DeckIcons.Refresh, stringResource(R.string.harness_runtime_apk_needed),
                        subtitle = stringResource(R.string.harness_runtime_release_details, upgrade.runtimeVersion, size),
                        first = release == null,
                        onClick = if (busy) null else ({
                            settings.continueUpdateAfterAppUpgrade(channel, upgrade)
                            onOpenAppUpdates()
                        })) { RowChevron() }
                }
            }
            selected?.unverifiedTransition == true -> FooterNote(stringResource(R.string.harness_runtime_upgrade_not_verified))
            statuses != null -> FooterNote(stringResource(R.string.harness_runtime_no_verified_release))
        }
    }
    val status = if (busy) R.string.harness_runtime_busy else message
    status?.let { FooterNote(stringResource(it)) }
    if (version == null && status == null) FooterNote(stringResource(R.string.harness_runtime_footer))
}

@Composable
private fun ModelPanel(settings: HarnessSettings, store: ProviderStore, onOpenModels: () -> Unit) {
    val providers by store.providers.collectAsState()
    val roles by store.roles.collectAsState()
    val configs by store.configs.collectAsState()
    val configured = remember(settings.provider, providers) { settings.provider.configured(store) }
    val providerName = configured?.providerId(store)?.let { id -> providers.firstOrNull { it.id == id }?.name }
        ?: configured?.route?.takeIf { it.isNotEmpty() }
    val model = remember(configured, roles, configs) { configured?.selectedModel(store) }
    GroupLabel(stringResource(R.string.harness_provider))
    GroupCard {
        ListRow(DeckIcons.Link, stringResource(R.string.harness_provider), first = true) {
            RowValue(providerName ?: stringResource(R.string.phone_transport_auto))
        }
    }
    GroupCard {
        ListRow(DeckIcons.Spark, stringResource(R.string.harness_model), first = true) {
            RowValue(model ?: stringResource(R.string.settings_not_set))
        }
        ListRow(DeckIcons.Link, stringResource(R.string.harness_manage_provider), onClick = onOpenModels) {
            RowChevron()
        }
    }
    FooterNote(stringResource(R.string.harness_model_footer))
}

@Composable
private fun PermissionPanel(onOpenPhone: () -> Unit) {
    GroupCard {
        ListRow(
            DeckIcons.Phone, stringResource(R.string.settings_phone_ops), first = true,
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
