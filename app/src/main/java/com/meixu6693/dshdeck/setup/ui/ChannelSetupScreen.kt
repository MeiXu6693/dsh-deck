package com.meixu6693.dshdeck.setup.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import android.text.format.Formatter
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.webshell.DeviceDirectories
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import com.meixu6693.dshdeck.cap.sandbox.GuestImage
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.RuntimeStage
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.harness.RuntimeInstallFailure
import com.meixu6693.dshdeck.harness.HarnessNpmInstaller
import com.meixu6693.dshdeck.harness.NpmInstallProgress
import com.meixu6693.dshdeck.harness.HarnessRuntime
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckLogo
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.Hairline
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckRadius
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class IntroPage { Phone, Assistant, Connection }

/** 本机和远程共用前两步。只有用户选了本机通道才下载安装。 */
@Composable
fun ChannelSetupScreen(onEnter: () -> Unit, onRemote: () -> Unit, returnToRemote: Boolean) {
    val context = LocalContext.current.applicationContext
    val setup = remember(context) { ChannelSetup(context) }
    val scope = rememberCoroutineScope()
    val runtime = remember(context) { HarnessRuntime(context) }
    val state = remember {
        val installedVersion = runCatching { runtime.reusableIdentity?.version }.getOrNull()
        MutableStateFlow(
            if (installedVersion == null) SetupState(setup.channel)
            else SetupState(setup.channel, SetupStage.Ready, version = installedVersion),
        )
    }
    val current by state.collectAsState()
    var local by rememberSaveable { mutableStateOf(current.stage == SetupStage.Ready) }
    var folders by rememberSaveable { mutableStateOf(current.stage == SetupStage.Ready) }
    val firstLocal = remember { !setup.localSetupDone }
    var job by remember { mutableStateOf<Job?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var writable by rememberSaveable { mutableStateOf(false) }
    var folderError by rememberSaveable { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val onboarding = rememberSaveable {
        !returnToRemote && !setup.deviceSetupDone && current.stage != SetupStage.Ready &&
            DeckPermission.PhoneHelper.supported(context)
    }
    // 固定本轮的页面顺序。从系统设置返回或已授权后按返回键，都能回到原来那一页。
    val offerAssistant = rememberSaveable {
        onboarding && DeckPermission.Assistant.supported(context) && !DeckPermissions.assistantHeld(context)
    }
    var page by rememberSaveable { mutableStateOf(if (onboarding) IntroPage.Phone else IntroPage.Connection) }
    fun showConnections() {
        setup.finishDeviceSetup()
        page = IntroPage.Connection
    }
    when (page) {
        IntroPage.Phone -> {
            SetupAccessScreen(onEnter = {
                if (offerAssistant) page = IntroPage.Assistant else showConnections()
            })
            return
        }
        IntroPage.Assistant -> {
            SetupAccessScreen(onEnter = ::showConnections, onBack = { page = IntroPage.Phone }, assistant = true)
            return
        }
        IntroPage.Connection -> Unit
    }
    val directories = remember(context) { DeviceDirectories(context) }
    var access by remember { mutableStateOf(directories.hasAccess) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = directories.hasAccess
        if (!access && selected != null && !saving) {
            selected = null
            writable = false
            folderError = null
        }
    }
    val ready = current.stage == SetupStage.Ready
    val showFolders = firstLocal && (folders || ready)
    val busy = current.stage.busy
    val showChoices = current.stage == SetupStage.Choosing || current.stage == SetupStage.Problem
    val setupView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(setupView, busy) {
        val previous = setupView.keepScreenOn
        if (busy) setupView.keepScreenOn = true
        onDispose { if (busy) setupView.keepScreenOn = previous }
    }
    val installer = remember(context) { HarnessNpmInstaller(context) }
    fun enter() {
        if (saving || !ready) return
        val path = selected.takeIf { showFolders }
        val write = writable
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    setup.markCompleted(path?.let { directories.useForWorkspace(it, write) })
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                DeckLog.event("workspace save failed")
                folderError = if (path == null) R.string.device_dirs_write_failed else R.string.setup_workspace_unavailable
                saving = false
                return@launch
            }
            onEnter()
        }
    }

    fun start(picked: HarnessChannel) {
        local = true
        if (state.value.stage.busy || state.value.stage == SetupStage.Ready) return
        DeckLog.event("install start")
        setup.choose(picked)
        job?.cancel()
        state.value = SetupState(picked, SetupStage.Checking)
        job = scope.launch {
            when (val plan = withContext(Dispatchers.IO) { setup.plan() }) {
                ChannelSetup.Plan.Ready -> state.value = SetupState(picked, SetupStage.Ready, version = runtime.activeVersion)

                // 运行环境只从 npm 装:解析通道版本、下载 Node、npm install。
                ChannelSetup.Plan.Unreachable -> state.value = SetupState(
                    picked, SetupStage.Problem, error = R.string.channel_setup_unreachable, retryable = true,
                )

                is ChannelSetup.Plan.Install -> {
                    state.value = SetupState(picked, SetupStage.Preparing)
                    try {
                        val version = installer.install(picked, plan.version) { phase, progress ->
                            val snapshot = state.value
                            state.value = when (phase) {
                                HarnessNpmInstaller.Phase.Preparing -> snapshot.copy(
                                    stage = if (snapshot.stage == SetupStage.Installing) SetupStage.Verifying else SetupStage.Preparing,
                                )
                                HarnessNpmInstaller.Phase.Installing ->
                                    snapshot.copy(stage = SetupStage.Installing, npmProgress = progress)
                                HarnessNpmInstaller.Phase.Done -> snapshot
                            }
                        }
                        DeckLog.event("install ready")
                        state.value = SetupState(picked, SetupStage.Ready, version = version)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        DeckLog.event("install failed " + failure.javaClass.simpleName)
                        android.util.Log.w("DeckNpmRuntime", "DSH installation failed: " + failure.javaClass.simpleName)
                        val broken = (SandboxState.get(context).status.value as? SandboxStatus.Broken)?.reason
                        state.value = SetupState(
                            picked, SetupStage.Problem,
                            error = if (broken != null) R.string.channel_setup_prepare_failed
                                else RuntimeInstallFailure.hintFor(failure) ?: R.string.channel_setup_install_failed,
                            errorDetail = broken,
                            retryable = true,
                        )
                    }
                }
            }
        }
    }

    // Picker launches can outlive a download. Keep the whole step in place until explicit confirmation.
    androidx.compose.runtime.LaunchedEffect(current.stage) {
        if (current.stage == SetupStage.Installing || current.stage == SetupStage.Ready) folders = true
        if (local && current.stage == SetupStage.Choosing) start(current.channel)
    }
    BackHandler(enabled = returnToRemote && !saving, onBack = onRemote)
    val canGoBack = onboarding
    fun previousPage() {
        if (!saving) page = if (offerAssistant) IntroPage.Assistant else IntroPage.Phone
    }
    BackHandler(enabled = canGoBack, onBack = ::previousPage)

    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)) {
            if (canGoBack) TopBar("", left = DeckIcons.Back, onLeft = ::previousPage, leftLabel = tr(R.string.back))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Column(
                    Modifier.fillMaxWidth().padding(top = if (canGoBack) 12.dp else 32.dp, start = 8.dp, end = 8.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DeckLogo(
                        68.dp, Modifier.shadow(14.dp, LogoShape, clip = false),
                        corner = DeckRadius.Bubble,
                    )
                    Text(
                        tr(R.string.channel_setup_title), Modifier.padding(top = 16.dp),
                        style = DeckType.LargeTitle, color = DeckTheme.colors.ink, textAlign = TextAlign.Center,
                    )
                    Text(
                        tr(if (BundledRuntime.image == GuestImage.AlpineNix) R.string.channel_setup_nix_lead
                            else R.string.channel_setup_lead), Modifier.padding(top = 8.dp),
                        style = DeckType.Value, color = DeckTheme.colors.ink2, textAlign = TextAlign.Center,
                    )
                }
                if (showChoices) {
                    GroupCard(Modifier.padding(top = 20.dp)) {
                        ChannelOption(
                            title = tr(R.string.channel_setup_latest),
                            subtitle = tr(R.string.channel_setup_latest_help),
                            badge = tr(R.string.channel_setup_recommended),
                            selected = current.channel == HarnessChannel.Latest,
                            enabled = !saving,
                            first = true,
                            tag = "channel-setup-latest",
                            onClick = { start(HarnessChannel.Latest) },
                        )
                        ChannelOption(
                            title = tr(R.string.channel_setup_alpha),
                            subtitle = tr(R.string.channel_setup_alpha_help),
                            badge = null,
                            selected = current.channel == HarnessChannel.Alpha,
                            enabled = !saving,
                            first = false,
                            tag = "channel-setup-alpha",
                            onClick = { start(HarnessChannel.Alpha) },
                        )
                    }
                }
                if (current.stage == SetupStage.Choosing) {
                    FooterNote(tr(R.string.channel_setup_pick_hint), Modifier.padding(top = 12.dp))
                } else {
                    ProgressCard(current, Modifier.padding(top = 16.dp))
                }
                if (showFolders) {
                    FirstRunWorkspace(directories, selected, writable, access, saving,
                        onSelection = { path, write ->
                            selected = path
                            writable = write
                            folderError = null
                        },
                        onError = { folderError = it })
                }
                if (showChoices && !saving) {
                    DeckButton(
                        tr(R.string.remote_title),
                        onRemote,
                        Modifier.padding(top = 16.dp, bottom = 12.dp).fillMaxWidth().testTag("mode-remote"),
                        kind = ButtonKind.Secondary,
                    )
                    com.meixu6693.dshdeck.ui.RuntimeSwitch(setup = true) { !state.value.stage.busy && state.value.stage != SetupStage.Ready && !saving }
                }
            }
            if (ready || current.retryable || folderError != null) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    folderError?.let { FooterNote(tr(it), Modifier.padding(bottom = 8.dp), color = DeckTheme.colors.warn) }
                    if (!ready && current.retryable) DeckButton(tr(R.string.channel_setup_retry), { start(current.channel) },
                        Modifier.fillMaxWidth().testTag("channel-setup-retry"))
                    if (ready) DeckButton(tr(R.string.setup_experience_dsh), ::enter,
                        Modifier.fillMaxWidth().testTag("setup-experience-dsh"),
                        enabled = !saving && (!showFolders || selected == null || access))
                }
            }
        }
    }
}

private enum class SetupStage {
    Choosing, Checking, Preparing, Installing, Verifying, Ready, Problem;

    val busy: Boolean get() = this == Checking || this == Preparing || this == Installing || this == Verifying
}

private data class SetupState(
    val channel: HarnessChannel,
    val stage: SetupStage = SetupStage.Choosing,
    val version: String? = null,
    val npmProgress: NpmInstallProgress = NpmInstallProgress(),
    val error: Int? = null,
    val errorDetail: String? = null,
    val retryable: Boolean = false,
)

@Composable
private fun ChannelOption(
    title: String,
    subtitle: String,
    badge: String?,
    selected: Boolean,
    enabled: Boolean,
    first: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val c = DeckTheme.colors
    Column {
        if (!first) Hairline(start = 0.dp)
        Row(
            Modifier.fillMaxWidth().testTag(tag)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(20.dp)
                    .border(1.5.dp, if (selected) c.accent else c.hair, CircleShape)
                    .padding(3.5.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Box(Modifier.fillMaxSize().clip(CircleShape).background(c.accent))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = DeckType.BodyStrong, color = c.ink)
                    if (badge != null) Text(
                        badge,
                        Modifier.clip(RoundedCornerShape(50)).background(c.accent.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        style = DeckType.Hint, color = c.accent,
                    )
                }
                Text(subtitle, Modifier.padding(top = 3.dp), style = DeckType.Caption, color = c.ink2)
            }
        }
    }
}

/** 版本检查、本地运行环境准备，以及 DSH 下载和安装。 */
@Composable
private fun ProgressCard(state: SetupState, modifier: Modifier = Modifier) {
    val c = DeckTheme.colors
    val context = LocalContext.current
    val runtimeProgress by RuntimePreparer.progress.collectAsState()
    val runtime = runtimeProgress
    val switchingTitle = runtime?.takeIf {
        it.stage == RuntimeStage.FETCH && (it.attempt ?: 1) > 1 && it.retryReason != null
    }?.let {
        tr(R.string.channel_setup_switching, retryReasonLabel(it.retryReason).orEmpty())
    }
    val title = when (state.stage) {
        SetupStage.Checking -> tr(R.string.channel_setup_checking, state.channel.tag)
        SetupStage.Preparing -> when {
            switchingTitle != null -> switchingTitle
            runtime != null && BundledRuntime.image == GuestImage.AlpineNix -> when (runtime.stage) {
                RuntimeStage.FETCH -> tr(R.string.channel_setup_nix_fetch)
                RuntimeStage.UNPACK -> tr(R.string.channel_setup_alpine_install)
                null -> tr(R.string.channel_setup_nix)
                else -> runtimeStageTitle(runtime.stage!!)
            }
            runtime?.stage != null -> runtimeStageTitle(runtime.stage!!)
            runtime != null -> tr(R.string.channel_setup_debian)
            else -> tr(R.string.channel_setup_preparing_local)
        }
        SetupStage.Installing -> tr(R.string.channel_setup_installing)
        SetupStage.Verifying -> tr(R.string.setup_verifying_dsh)
        SetupStage.Ready -> tr(R.string.channel_setup_ready)
        SetupStage.Problem -> tr(R.string.channel_setup_failed)
        SetupStage.Choosing -> ""
    }
    var elapsed by remember(state.stage) { mutableStateOf(0L) }
    if (state.stage == SetupStage.Preparing && BundledRuntime.image == GuestImage.AlpineNix) {
        androidx.compose.runtime.LaunchedEffect(state.stage) {
            val start = android.os.SystemClock.elapsedRealtime()
            while (true) {
                kotlinx.coroutines.delay(1000)
                elapsed = (android.os.SystemClock.elapsedRealtime() - start) / 1000
            }
        }
    }
    val runtimeDetail = runtime?.let { p ->
        buildList {
            if (p.packagesDone != null && p.packagesTotal != null) {
                add(tr(R.string.channel_setup_packages, p.packagesDone, p.packagesTotal))
            }
            p.currentPackage?.let { add(it) }
            if (elapsed > 0) add(android.text.format.DateUtils.formatElapsedTime(elapsed))
            p.mirror?.let {
                add(tr(if (p.stage == null) R.string.channel_setup_mirror else R.string.channel_setup_preferred, it))
            }
            p.receivedBytes?.let { add(tr(R.string.channel_setup_received, Formatter.formatShortFileSize(context, it))) }
            p.bytesPerSecond?.let { add(tr(R.string.channel_setup_rate, Formatter.formatShortFileSize(context, it))) }
            p.percent?.let {
                add(tr(if (p.stage == RuntimeStage.FETCH && p.currentPackage == null) R.string.channel_setup_download_percent else R.string.channel_setup_percent, it))
            }
            p.attempt?.takeIf { it > 1 }?.let { add(tr(R.string.channel_setup_attempt, it)) }
        }.joinToString(" · ").ifBlank { null }
    }
    val detail = when (state.stage) {
        SetupStage.Ready -> state.version?.let { tr(R.string.channel_setup_ready_help, it) }
        SetupStage.Preparing -> runtimeDetail
        SetupStage.Installing -> state.npmProgress.let { progress ->
            if (progress.hasActivity) tr(
                R.string.channel_setup_npm_counts, progress.metadata, progress.archives, progress.unpacked,
            ) else tr(R.string.channel_setup_npm_progress_unknown)
        }
        SetupStage.Problem -> listOfNotNull(state.error?.let { tr(it) }, state.errorDetail)
            .joinToString("\n").ifBlank { null }
        else -> null
    }
    val fraction = when (state.stage) {
        SetupStage.Preparing -> runtimeProgress?.fraction
        SetupStage.Installing -> state.npmProgress.expected.takeIf { it > 0 }
            ?.let { (state.npmProgress.unpacked.toFloat() / it).coerceIn(0f, 1f) }
        else -> null
    }
    GroupCard(modifier) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, style = DeckType.Value.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
            if (state.stage.busy) {
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        color = c.accent, trackColor = c.fill,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        color = c.accent, trackColor = c.fill,
                    )
                }
            }
            detail?.let { Text(it, Modifier.padding(top = 8.dp), style = DeckType.Caption, color = c.ink2) }
            if (state.npmProgress.registry.isNotEmpty()) {
                Text(
                    tr(R.string.channel_setup_npm_source, state.npmProgress.registry),
                    Modifier.padding(top = 6.dp), style = DeckType.Caption, color = c.ink3,
                )
            }
        }
    }
}

private fun runtimeStageTitle(stage: RuntimeStage): String = when (stage) {
    RuntimeStage.INDEX -> tr(R.string.channel_setup_runtime_index)
    RuntimeStage.PROBE -> tr(R.string.channel_setup_runtime_probe)
    RuntimeStage.FETCH -> tr(R.string.channel_setup_runtime_fetch)
    RuntimeStage.UNPACK -> tr(R.string.channel_setup_runtime_unpack)
    RuntimeStage.VERIFY -> tr(R.string.channel_setup_runtime_verify)
}

private fun retryReasonLabel(reason: String?): String? = when (reason) {
    "slow" -> tr(R.string.channel_setup_reason_slow)
    "stalled" -> tr(R.string.channel_setup_reason_stalled)
    "network" -> tr(R.string.channel_setup_reason_network)
    "integrity" -> tr(R.string.channel_setup_reason_integrity)
    "signature" -> tr(R.string.channel_setup_reason_signature)
    "index" -> tr(R.string.channel_setup_reason_index)
    "config" -> tr(R.string.channel_setup_reason_config)
    "install" -> tr(R.string.channel_setup_reason_install)
    "disk" -> tr(R.string.channel_setup_reason_disk)
    else -> reason
}

private val LogoShape = RoundedCornerShape(DeckRadius.Bubble)
