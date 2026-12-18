package com.meixu6693.dshdeck.settings.ui

import com.meixu6693.dshdeck.R
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.ui.components.keepsKeyboard
import com.meixu6693.dshdeck.about.Diagnostics
import com.meixu6693.dshdeck.about.DiagnosticsCollector
import com.meixu6693.dshdeck.about.setupInputs
import com.meixu6693.dshdeck.cap.phone.setup.forWirelessPairing
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import com.meixu6693.dshdeck.ui.components.DeckDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.meixu6693.dshdeck.ui.components.DeckTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellFailure
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellFix
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.core.device.shell.HelperRestart
import com.meixu6693.dshdeck.core.device.shell.PairingCode
import com.meixu6693.dshdeck.core.device.shell.PairingNotifyIssue
import com.meixu6693.dshdeck.core.device.shell.PhoneSetupFlow
import com.meixu6693.dshdeck.core.device.shell.SetupPhase
import com.meixu6693.dshdeck.core.device.shell.SetupStep
import com.meixu6693.dshdeck.core.device.shell.SetupView
import com.meixu6693.dshdeck.core.device.shell.ShellTransport
import com.meixu6693.dshdeck.core.device.shell.StepMark
import com.meixu6693.dshdeck.settings.AccessibilityState
import com.meixu6693.dshdeck.settings.SystemStatus
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.IconTile
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.ValueTone
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.components.TileTone
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.ButtonSize
import com.meixu6693.dshdeck.ui.components.cardSurface
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.ProgressDots
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckRadius
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.meixu6693.dshdeck.chat.ui.StepRow
import com.meixu6693.dshdeck.memory.ui.Link
import com.meixu6693.dshdeck.settings.ui.models.refresh
import com.meixu6693.dshdeck.setup.ui.Onboarding
import com.meixu6693.dshdeck.setup.ui.OnboardingStep
import com.meixu6693.dshdeck.ui.DiagnosticsSheet
import com.meixu6693.dshdeck.ui.openInBrowser

/** 用户确认做好的几步,转屏、进后台后还在。 */
private val StepSetSaver = Saver<Set<SetupStep>, String>(
    save = { set -> set.joinToString(",") { it.name } },
    restore = { s -> s.split(',').mapNotNull { n -> SetupStep.entries.firstOrNull { it.name == n } }.toSet() },
)

/**
 * 「设置手机操作」引导页:接上实时状态。每一步按系统开关自动打勾,读不到或读不准时用户点「我已经打开了,下一步」;
 * 点清单里前面的某一步可以回去重做。停在配对一步时开始找配对窗口:无障碍开着就由 Deck 自己读配对码,否则发带输入框的通知。
 * [repair] 是从设置页「重新配对」进来的。
 */
@Composable
fun PhoneSetupScreen(
    status: SystemStatus, repair: Boolean, onFix: (Fix) -> Unit, onboarding: Boolean = false,
    wirelessOnly: Boolean = false, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val phone = remember { PhoneServices.of(context) }
    var wirelessDetails by rememberSaveable { mutableStateOf(repair || wirelessOnly) }
    if (com.meixu6693.dshdeck.BuildConfig.HARNESS_PRODUCT && !wirelessDetails) {
        com.meixu6693.dshdeck.harness.HarnessPhoneControlScreen(
            status, onAccessibility = { onFix(Fix.OpenAccessibility) },
            onPair = { wirelessDetails = true }, onBack = onClose,
        )
        return
    }
    var target by rememberSaveable { mutableStateOf(com.meixu6693.dshdeck.settings.PhoneTarget.current(context)) }
    val selectTarget: (com.meixu6693.dshdeck.settings.PhoneTarget) -> Unit = {
        target = it
        com.meixu6693.dshdeck.settings.PhoneTarget.select(context, it)
    }
    if (!wirelessOnly && target != com.meixu6693.dshdeck.settings.PhoneTarget.Android) {
        BackHandler(onBack = onClose)
        com.meixu6693.dshdeck.ui.components.PageScaffold(PhoneSetupCopy.BAR_TITLE, onClose) {
            PhoneTargetPicker(target, selectTarget)
            GuestPhoneSettings(target)
            DeckButton(PhoneSetupCopy.LATER, onClose, Modifier.fillMaxWidth())
        }
        return
    }
    if (!wirelessOnly && status.shellTransport == ShellTransport.Shizuku) {
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { phone.shellManager.shizuku.refresh() }
        val openGuide = { openInBrowser(context, "https://shizuku.rikka.app/guide/setup/") }
        ShizukuSetupContent(
            status,
            onSelectTransport = phone.shellControl::selectTransport,
            onOpenShizuku = {
                if (!phone.shellManager.shizuku.openGrantPermissionOrApp(context)) openGuide()
            },
            onOpenGuide = openGuide,
            onOpenAccessibility = { onFix(Fix.OpenAccessibility) },
            onClose = onClose,
            targetControl = { PhoneTargetPicker(target, selectTarget) },
        )
        return
    }
    val pairing = phone.pairing
    val discovery by phone.shellControl.pairingDiscovery.collectAsState()
    val scanning by phone.shellManager.scanningPorts.collectAsState()
    val shell = if (wirelessOnly) status.builtinShell.forWirelessPairing(phone.shellControl.paired) else status.builtinShell
    var repairStarted by rememberSaveable { mutableStateOf(false) }
    if (repair && !repairStarted) { repairStarted = true; pairing.startRepair() }
    val repairing by pairing.repairing.collectAsState()
    var confirmed by rememberSaveable(stateSaver = StepSetSaver) { mutableStateOf(emptySet<SetupStep>()) }
    var revisit by rememberSaveable { mutableStateOf<SetupStep?>(null) }
    var accessibilitySkipped by rememberSaveable { mutableStateOf(false) }

    var diagnosticsOpen by rememberSaveable { mutableStateOf(false) }
    var usbAsked by rememberSaveable { mutableStateOf(false) }
    var stalledMs by remember { mutableLongStateOf(0L) }

    val inputs = status.setupInputs(discovery, repairing, wirelessOnly || accessibilitySkipped, confirmed, revisit, stalledMs, usbAsked)
        .copy(status = shell)
    val view = PhoneSetupFlow.view(inputs)
    // 停在同一处没有进展时计时,换了地方从头算;到了时限就不用再数
    val stallPoint = PhoneSetupFlow.stallPoint(view)
    LaunchedEffect(stallPoint) {
        stalledMs = 0L
        if (stallPoint == null) return@LaunchedEffect
        val start = SystemClock.elapsedRealtime()
        while (stalledMs < PhoneSetupFlow.STALL_MS) {
            delay(1_000L)
            stalledMs = SystemClock.elapsedRealtime() - start
        }
    }
    // 「改用电脑启动」出现过就留着,不因为又开始连接而收回
    LaunchedEffect(view.usbFallback) { if (view.usbFallback) usbAsked = true }
    // 回去重做的那一步:读到它从关着变成开着,就自动回到原来的步骤,不用再点
    val revisitDetected = revisit?.let { PhoneSetupFlow.detected(it, inputs) }
    var revisitSawOff by rememberSaveable(revisit) { mutableStateOf(false) }
    LaunchedEffect(revisit, revisitDetected) {
        if (revisitDetected == false) revisitSawOff = true
        else if (revisitDetected == true && revisitSawOff) revisit = null
    }
    // 开始连接或已经成功:以助手为准,不再停在回头的那一步
    LaunchedEffect(view.phase) { if (view.phase == SetupPhase.Working || view.phase == SetupPhase.Success) revisit = null }
    // 到了配对一步就找配对窗口；需要通知权限时在页内提供按钮。
    val canPair = view.current == SetupStep.PairingCode && (!view.needsNotifications || view.autoRead)
    LaunchedEffect(canPair) {
        if (canPair) pairing.beginWireless()
    }
    // 停在配对一步时离开引导页,多半是自己切去系统设置打开配对窗口(不一定点「去无线调试」):从这时起再看 10 分钟,
    // 免得引导页放久了,读配对码、弹填码通知都已经停了
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (canPair) pairing.beginWireless()
    }
    // 走到配对一步后无障碍被系统断开:不退回无障碍一步,
    // 和跳过一样留在配对一步、改说在通知里填;又连上了照样自己读
    LaunchedEffect(view.current) {
        if (view.current == SetupStep.PairingCode) accessibilitySkipped = true
    }
    LaunchedEffect(view.phase) { if (view.phase == SetupPhase.Success) phone.setupPrompt.clear() }
    // 打开引导页时把「用电脑启动」的脚本备好(助手不在时带新口令)
    LaunchedEffect(Unit) { phone.shellManager.usbScript.refresh() }
    val usbCommand = remember { phone.shellManager.usbScript.command() }

    val copyUsbCommand = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(PhoneSetupCopy.USB_TITLE, usbCommand))
        Toast.makeText(context, PhoneSetupCopy.USB_COPIED, Toast.LENGTH_SHORT).show()
    }
    // 没配好就不设置了:撤掉配对通知、不再找配对窗口(填码通知一到配对一步就放进通知栏,不撤会挂着;end 也结束重新配对)。
    // 正在配对、连接时让它做完,配好了留着「配对成功」
    val close = {
        if (view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed) pairing.end() else pairing.cancelRepair()
        onClose()
    }
    BackHandler(onBack = close)
    fun openPairing() {
        when {
            view.needsNotifications && !view.autoRead -> onFix(
                if (view.notifyIssue == PairingNotifyIssue.ChannelOff) Fix.OpenPairingChannel else Fix.AllowNotifications,
            )
            else -> {
                pairing.beginWireless()
                onFix(Fix.OpenWirelessDebugging)
            }
        }
    }
    PhoneSetupContent(
        view = view,
        wirelessOnly = wirelessOnly,
        onStepAction = { step ->
            when (step) {
                SetupStep.DeveloperOptions -> onFix(Fix.OpenAboutPhone)
                SetupStep.UsbDebugging -> onFix(Fix.OpenUsbDebugging)
                SetupStep.Accessibility -> onFix(Fix.OpenAccessibility)
                SetupStep.WirelessDebugging -> onFix(Fix.OpenDeveloperOptions)
                SetupStep.PairingCode -> openPairing()
                SetupStep.Connect -> Unit
            }
        },
        onFailureFix = { fix ->
            when (fix) {
                BuiltinShellFix.Retry -> onFix(Fix.RetryPhoneHelper)
                BuiltinShellFix.RePair -> openPairing()
                BuiltinShellFix.OpenWifi -> onFix(Fix.OpenWifi)
                BuiltinShellFix.OpenWirelessDebugging -> onFix(Fix.OpenWirelessDebugging)
                BuiltinShellFix.RunUsbCommand -> copyUsbCommand()
            }
        },
        onAllowNotifications = { onFix(Fix.AllowNotifications) },
        onOpenPairingChannel = { onFix(Fix.OpenPairingChannel) },
        headsUpLowered = !wirelessOnly && status.notificationsAllowed && (status.attentionLowered || status.resultLowered),
        onOpenHeadsUp = { onFix(if (status.attentionLowered) Fix.OpenAttentionChannel else Fix.OpenResultChannel) },
        onConfirmStep = { step -> confirmed = confirmed + step; revisit = null },
        onSubmit = { code, port -> pairing.submit(code, port) },
        onClose = close,
        onAppInfo = { onFix(Fix.OpenAppInfo) },
        onSkipAccessibility = { accessibilitySkipped = true; revisit = null },
        onRevisit = { step -> revisit = step },
        onboarding = onboarding,
        onDiagnostics = { diagnosticsOpen = true },
        scanning = scanning,
        onConnectPort = { port ->
            phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellManager.connectWithPort(port)
            }
        },
        usbCommand = usbCommand,
        onAskUsb = { usbAsked = true },
        onCopyUsbCommand = copyUsbCommand,
        targetControls = {
            if (!wirelessOnly) {
                PhoneTargetPicker(target, selectTarget)
                AndroidTransportPicker(status.shellTransport, phone.shellControl::selectTransport)
            }
        },
    )
    // 卡在哪一步都能把诊断信息发给作者:用的是引导页此刻的输入,用户确认过的步骤也在里面
    if (diagnosticsOpen) {
        DiagnosticsSheet(load = { Diagnostics.render(DiagnosticsCollector.collect(context, status, inputs)) }, onDismiss = { diagnosticsOpen = false })
    }
}

@Composable
private fun ShizukuSetupContent(
    status: SystemStatus,
    onSelectTransport: (ShellTransport) -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenGuide: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onClose: () -> Unit,
    targetControl: @Composable () -> Unit,
) {
    val shizuku = status.shizuku
    val statusLabel = when {
        !shizuku.installed -> R.string.phone_shizuku_not_installed
        !shizuku.running -> R.string.phone_shizuku_not_running
        !shizuku.permissionGranted -> R.string.phone_shizuku_perm_needed
        else -> R.string.phone_shizuku_ready
    }
    val nextAction = when {
        !shizuku.installed -> R.string.phone_shizuku_setup_install
        !shizuku.running -> R.string.phone_shizuku_open_app
        !shizuku.permissionGranted -> R.string.phone_shizuku_setup_authorize
        else -> null
    }
    val c = DeckTheme.colors
    BackHandler(onBack = onClose)
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(PhoneSetupCopy.BAR_TITLE, DeckIcons.Back, onClose, stringResource(R.string.back))
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            ) {
                targetControl()
                AndroidTransportPicker(status.shellTransport, onSelectTransport)
                GroupCard(Modifier.padding(top = 8.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconTile(DeckIcons.Shield, if (shizuku.ready) TileTone.Ok else TileTone.Accent)
                            Column {
                                Text("Shizuku", style = DeckType.BodyStrong, color = c.ink)
                                Text(
                                    stringResource(statusLabel), Modifier.padding(top = 2.dp),
                                    style = DeckType.Caption, color = if (shizuku.ready) c.ok else c.ink2,
                                )
                            }
                        }
                        val hint = when {
                            !shizuku.installed -> R.string.phone_shizuku_setup_install_hint
                            !shizuku.running -> R.string.phone_shizuku_action_start_sub
                            shizuku.ready -> R.string.phone_shizuku_setup_ready_hint
                            else -> null
                        }
                        if (hint != null) Text(stringResource(hint), style = DeckType.Caption, color = c.ink2)
                        if (nextAction != null) {
                            DeckButton(
                                stringResource(nextAction),
                                if (shizuku.installed) onOpenShizuku else onOpenGuide,
                                Modifier.fillMaxWidth().testTag("shizuku-setup-action"),
                                size = ButtonSize.Medium,
                            )
                        }
                    }
                    if (shizuku.installed && !shizuku.running) {
                        ListRow(
                            DeckIcons.Book, stringResource(R.string.phone_shizuku_guide),
                            onClick = onOpenGuide,
                        ) { RowChevron() }
                    }
                }
                GroupLabel(stringResource(R.string.setup_permission_phone_group), Modifier.padding(top = 16.dp))
                val accessibilityOn = status.accessibility == AccessibilityState.On
                GroupCard {
                    ListRow(
                        DeckIcons.Eye, stringResource(R.string.settings_a11y),
                        stringResource(
                            if (status.accessibility == AccessibilityState.EnabledNotRunning)
                                R.string.setup_permission_accessibility_restart
                            else R.string.channel_setup_permission_accessibility_help,
                        ),
                        first = true,
                        onClick = if (accessibilityOn) null else onOpenAccessibility,
                    ) {
                        RowValue(
                            stringResource(
                                if (accessibilityOn) R.string.channel_setup_permission_granted
                                else R.string.channel_setup_permission_grant,
                            ),
                            if (accessibilityOn) ValueTone.Ok else ValueTone.Link,
                        )
                        if (!accessibilityOn) RowChevron()
                    }
                }
            }
            DeckButton(
                if (shizuku.ready) PhoneSetupCopy.SUCCESS_DONE else PhoneSetupCopy.LATER,
                onClose,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                kind = if (shizuku.ready) ButtonKind.Primary else ButtonKind.Text,
            )
        }
    }
}

/**
 * 不带状态的引导页,便于测试。步骤是一张编号清单:做完的打勾,当前一步亮起并带按钮,后面的变灰。
 * 读开关的几步都有 [onConfirmStep](「我已经打开了,下一步」);做完的步骤可以点,[onRevisit] 回去重做,传 null 是回到原来的步骤。
 * [onboarding] 为真时是首次上手的最后一步,底部多一排分页点。[onSubmit] 收到的码已经校验过是 6 位数字。
 * 配对一步通知发不出来时([SetupView.needsNotifications]),先修通知是主按钮:[onAllowNotifications] 或 [onOpenPairingChannel]。
 * [onDiagnostics] 不为空时底部总有「复制诊断信息」,失败时出错的那一步里也有一个。
 * 除了成功,哪个阶段底部都有「稍后再说」,返回也总能离开:不把用户困在这一页。
 * [scanning] 为真时连接一步说明正在本机找端口;连不上时 [onConnectPort] 收用户填的无线调试端口(已校验 1–65535)。
 * [usbCommand] 不为空时才有「改用电脑启动」:平时不出现,只在无线调试一步有一行「找不到无线调试?」([onAskUsb]);
 * [SetupView.usbFallback] 为真时,在当前这一步里给一张卡片,是一句说明、命令和复制按钮([onCopyUsbCommand])。
 * [SetupPhase.Unavailable] 时这个环境设置不了手机操作:只有一张说明卡片和「知道了」,不列步骤。
 */
@Composable
fun PhoneSetupContent(
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (code: String, port: Int?) -> Unit,
    onClose: () -> Unit,
    headsUpLowered: Boolean = false,
    onOpenHeadsUp: () -> Unit = {},
    onAppInfo: () -> Unit = {},
    onSkipAccessibility: () -> Unit = {},
    onRevisit: (SetupStep?) -> Unit = {},
    onboarding: Boolean = false,
    onOpenPairingChannel: () -> Unit = {},
    onDiagnostics: (() -> Unit)? = null,
    scanning: Boolean = false,
    onConnectPort: ((Int) -> Unit)? = null,
    usbCommand: String? = null,
    onAskUsb: () -> Unit = {},
    onCopyUsbCommand: () -> Unit = {},
    wirelessOnly: Boolean = false,
    targetControls: @Composable () -> Unit = {},
) {
    val canRevisit = view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed
    fun revisitable(step: SetupStep) = canRevisit && step != view.current && step in PhoneSetupFlow.REVISITABLE &&
        view.marks.getValue(step) in setOf(StepMark.Done, StepMark.Skipped, StepMark.Failed)
    val c = DeckTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(PhoneSetupCopy.BAR_TITLE, DeckIcons.Back, onClose, stringResource(R.string.back))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                targetControls()
                if (view.phase == SetupPhase.Unavailable) {
                    // 这个环境没有能起助手的路:只说明,不列走不通的步骤
                    GroupCard {
                        Column(Modifier.padding(16.dp).testTag("setup-unavailable")) {
                            Text(PhoneSetupCopy.UNAVAILABLE, style = DeckType.Body, fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(
                                PhoneSetupCopy.UNAVAILABLE_REASON, Modifier.padding(top = 8.dp),
                                style = DeckType.Body, color = c.ink2,
                            )
                        }
                    }
                } else {
                    if (view.phase == SetupPhase.Success) {
                        Text(
                            PhoneSetupCopy.SUCCESS_LINE, Modifier.padding(top = 4.dp, bottom = 16.dp).testTag("setup-success"),
                            style = DeckType.Body, fontWeight = FontWeight.SemiBold, color = c.ok,
                        )
                    } else {
                        Text(
                            PhoneSetupCopy.INTRO, Modifier.padding(top = 4.dp, bottom = 16.dp),
                            style = DeckType.Body, color = c.ink2,
                        )
                    }
                    val steps = SetupStep.entries.filterNot { wirelessOnly && it == SetupStep.Accessibility }
                    GroupCard {
                        steps.forEachIndexed { index, step ->
                            StepRow(
                                step, view.marks.getValue(step), current = step == view.current, number = index + 1,
                                onClick = if (revisitable(step)) ({ onRevisit(step) }) else null,
                            ) {
                                if (step == view.current) CurrentStepBody(
                                    step, view, onStepAction, onFailureFix, onAllowNotifications, onOpenPairingChannel, headsUpLowered, onOpenHeadsUp,
                                    onConfirmStep, onSubmit, onAppInfo, onSkipAccessibility, onRevisit, onDiagnostics, onConnectPort,
                                )
                                val working = step == SetupStep.Connect && view.phase == SetupPhase.Working
                                if (working) WorkingLine(scanning)
                                if (usbCommand != null && (step == view.current || working)) {
                                    if (view.usbFallback) UsbStartCard(view.restart, usbCommand, onCopyUsbCommand)
                                    else if (step == SetupStep.WirelessDebugging) LinkText(PhoneSetupCopy.USB_ASK, "setup-usb-ask", onAskUsb)
                                }
                            }
                        }
                    }
                    if (steps.any(::revisitable)) FooterNote(PhoneSetupCopy.REVISIT_NOTE)
                    if (view.phase != SetupPhase.Success) FooterNote(PhoneSetupCopy.SKIP_NOTE)
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                if (view.phase == SetupPhase.Success) {
                    Text(
                        PhoneSetupCopy.successNote(view.restart), Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        style = DeckType.Caption, color = c.ink3, textAlign = TextAlign.Center,
                    )
                }
                if (onboarding) ProgressDots(Onboarding.DOTS, Onboarding.dot(OnboardingStep.Phone), Modifier.padding(bottom = 8.dp))
                when (view.phase) {
                    SetupPhase.Success -> DeckButton(
                        if (onboarding) PhoneSetupCopy.START_USING else PhoneSetupCopy.SUCCESS_DONE, onClose,
                        Modifier.fillMaxWidth().testTag("setup-done"),
                    )
                    SetupPhase.Unavailable -> DeckButton(stringResource(R.string.ok_got_it), onClose, Modifier.fillMaxWidth().testTag("setup-got-it"))
                    // 正在连接、连不上时也能先离开,之后在设置里接着弄
                    SetupPhase.Guide, SetupPhase.Working, SetupPhase.Failed -> DeckButton(
                        PhoneSetupCopy.LATER, onClose, Modifier.fillMaxWidth().testTag("setup-later"),
                        kind = ButtonKind.Text, size = ButtonSize.Medium,
                    )
                }
                onDiagnostics?.let {
                    DeckButton(
                        PhoneSetupCopy.DIAGNOSTICS, it, Modifier.fillMaxWidth().testTag("setup-diagnostics"),
                        kind = ButtonKind.Text, size = ButtonSize.Small,
                    )
                }
            }
        }
    }
}

/**
 * 另一条路:用电脑经 USB 数据线起助手。放在当前这一步里,和这一步的其他提示一样是一块浅色底:标题、一句说明、命令和复制按钮。
 * 助手本来就是这样起的([HelperRestart.UsbCommand])时,标题说「再运行一次」。
 */
@Composable
private fun UsbStartCard(restart: HelperRestart, command: String, onCopy: () -> Unit) {
    val c = DeckTheme.colors
    val (title, body) = PhoneSetupCopy.usbCard(restart)
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, DeckShapes.Chip).padding(12.dp).testTag("setup-usb")) {
        Text(title, style = DeckType.Body.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
        Text(body, Modifier.padding(top = 2.dp), style = DeckType.Caption, color = c.ink2)
        Text(
            command, Modifier.padding(top = 8.dp).fillMaxWidth().background(c.fill, DeckShapes.Tile).padding(10.dp).testTag("setup-usb-command"),
            fontFamily = FontFamily.Monospace, style = DeckType.Hint, color = c.ink,
        )
        PillButton(PhoneSetupCopy.USB_COPY, primary = false, tag = "setup-usb-copy", onClick = onCopy)
    }
}

@Composable
private fun StepRow(step: SetupStep, mark: StepMark, current: Boolean, number: Int, onClick: (() -> Unit)?, body: @Composable () -> Unit) {
    val copy = PhoneSetupCopy.step(step)
    val c = DeckTheme.colors
    Box(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).testTag("setup-step-${step.name}")) {
        if (number > 1) Box(Modifier.padding(start = 58.dp).fillMaxWidth().height(0.5.dp).background(c.hair))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StepBadge(number, mark)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        copy.title, Modifier.weight(1f), style = DeckType.Body,
                        fontWeight = if (mark == StepMark.Current || mark == StepMark.Failed) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.ink3 else c.ink,
                    )
                    if (mark == StepMark.Done) RowValue(copy.done, ValueTone.Ok)
                    if (mark == StepMark.Skipped) RowValue(PhoneSetupCopy.ACCESSIBILITY_SKIPPED)
                }
                if (!current) Text(copy.brief, Modifier.padding(top = 2.dp), style = DeckType.Caption, color = if (mark == StepMark.Todo) c.ink3 else c.ink2)
                body()
            }
        }
    }
}

@Composable
private fun StepBadge(n: Int, mark: StepMark) {
    val c = DeckTheme.colors
    val bg = when (mark) {
        StepMark.Done -> c.ok
        StepMark.Current -> c.accent
        StepMark.Failed -> c.bad
        StepMark.Todo, StepMark.Skipped -> c.greySoft
    }
    Box(Modifier.size(28.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
        when (mark) {
            StepMark.Done -> Icon(DeckIcons.Check, null, Modifier.size(15.dp), tint = c.onAccent)
            StepMark.Failed -> Icon(DeckIcons.Exclaim, null, Modifier.size(15.dp), tint = c.onAccent)
            else -> Text("$n", style = DeckType.Caption.copy(fontWeight = FontWeight.Bold), color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.ink3 else c.onAccent)
        }
    }
}

@Composable
private fun CurrentStepBody(
    step: SetupStep,
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onOpenPairingChannel: () -> Unit,
    headsUpLowered: Boolean,
    onOpenHeadsUp: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (String, Int?) -> Unit,
    onAppInfo: () -> Unit,
    onSkipAccessibility: () -> Unit,
    onRevisit: (SetupStep?) -> Unit,
    onDiagnostics: (() -> Unit)?,
    onConnectPort: ((Int) -> Unit)?,
) {
    val copy = PhoneSetupCopy.step(step)
    Text(copy.body, Modifier.padding(top = 2.dp), style = DeckType.Caption, color = DeckTheme.colors.ink2)
    view.failure?.let { f ->
        val fc = PhoneSetupCopy.failure(f.reason)
        Column(
            Modifier.padding(top = 10.dp).fillMaxWidth().background(DeckTheme.colors.badSoft, DeckShapes.Chip).padding(12.dp),
        ) {
            Text(fc.title, style = DeckType.Body.copy(fontWeight = FontWeight.SemiBold), color = DeckTheme.colors.bad)
            Text(fc.body, Modifier.padding(top = 2.dp), style = DeckType.Caption, color = DeckTheme.colors.ink2)
        }
        // 要再运行 USB 命令时,下面的卡片里就有命令和复制按钮,不再重复一个
        if (f.fix != BuiltinShellFix.RunUsbCommand || !view.usbFallback) {
            PillButton(PhoneSetupCopy.fixLabel(f.fix), primary = true, tag = "setup-fix") { onFailureFix(f.fix) }
        }
        // 自动找不到端口:让用户照着「无线调试」页面填
        if (step == SetupStep.Connect && f.reason == BuiltinShellFailure.ConnectFailed) onConnectPort?.let { ConnectPort(it) }
        if (view.phase == SetupPhase.Failed) onDiagnostics?.let { LinkText(PhoneSetupCopy.DIAGNOSTICS, "setup-diagnostics-failed", it) }
    }
    // 没成功时最可能的原因在前面哪一步:说清楚,给回去的按钮
    view.suspect?.let { s ->
        Text(
            PhoneSetupCopy.suspect(s),
            Modifier.padding(top = 10.dp).fillMaxWidth().background(DeckTheme.colors.warnSoft, DeckShapes.Chip).padding(12.dp)
                .testTag("setup-suspect"),
            style = DeckType.Caption, color = DeckTheme.colors.ink,
        )
        PillButton(PhoneSetupCopy.goBackTo(s.step), primary = view.failure == null, tag = "setup-suspect-back") { onRevisit(s.step) }
    }
    // 没有无障碍时配对码只能填在通知里:通知发不出来就先修它,这是这一步的主按钮
    val fixNotificationsFirst = step == SetupStep.PairingCode && view.needsNotifications && !view.autoRead
    if (step == SetupStep.PairingCode) {
        when (view.notifyIssue) {
            PairingNotifyIssue.NotificationsOff -> {
                Text(PhoneSetupCopy.NEED_NOTIFICATIONS, Modifier.padding(top = 8.dp), style = DeckType.Caption, color = DeckTheme.colors.warn)
                PillButton(PhoneSetupCopy.ALLOW_NOTIFICATIONS, primary = fixNotificationsFirst, tag = "setup-notify-fix") { onAllowNotifications() }
            }
            PairingNotifyIssue.ChannelOff -> {
                Text(PhoneSetupCopy.PAIRING_CHANNEL_OFF, Modifier.padding(top = 8.dp), style = DeckType.Caption, color = DeckTheme.colors.warn)
                PillButton(PhoneSetupCopy.OPEN_PAIRING_CHANNEL, primary = fixNotificationsFirst, tag = "setup-notify-fix") { onOpenPairingChannel() }
            }
            // 不弹出也能下拉去填:只提醒,不抢主按钮;无障碍开着时用不上通知,不提
            PairingNotifyIssue.NotHeadsUp -> if (!view.autoRead) {
                Text(
                    PhoneSetupCopy.PAIRING_LOWERED,
                    Modifier.padding(top = 10.dp).fillMaxWidth().background(DeckTheme.colors.warnSoft, DeckShapes.Chip).padding(12.dp)
                        .testTag("setup-pairing-lowered"),
                    style = DeckType.Caption, color = DeckTheme.colors.ink,
                )
                PillButton(PhoneSetupCopy.OPEN_HEADS_UP, primary = false, tag = "setup-pairing-lowered-open") { onOpenPairingChannel() }
            }
            null -> Unit
        }
        if (headsUpLowered && !view.needsNotifications) {
            Column(
                Modifier.padding(top = 10.dp).fillMaxWidth().background(DeckTheme.colors.warnSoft, DeckShapes.Chip).padding(12.dp)
                    .testTag("setup-heads-up"),
            ) {
                Text(PhoneSetupCopy.HEADS_UP_LOWERED, style = DeckType.Body.copy(fontWeight = FontWeight.SemiBold), color = DeckTheme.colors.warn)
            }
            PillButton(PhoneSetupCopy.OPEN_HEADS_UP, primary = false, tag = "setup-heads-up-open") { onOpenHeadsUp() }
        }
        if (view.autoRead) AutoReadHint() else NotifyGuide()
        if (view.portFound && !view.autoRead) Text(PhoneSetupCopy.PORT_FOUND, Modifier.padding(top = 8.dp), style = DeckType.Caption, color = DeckTheme.colors.ok)
    }
    // 无障碍一步推荐跳过:配对后 Deck 自己打开,也不会被「受限制的设置」拦住
    val a11y = step == SetupStep.Accessibility
    if (a11y) PillButton(PhoneSetupCopy.ACCESSIBILITY_SKIP, primary = true, tag = "setup-skip-a11y", onClick = onSkipAccessibility)
    if (view.failure == null && copy.action != null && !fixNotificationsFirst) {
        PillButton(copy.action, primary = !a11y && !fixNotificationsFirst, tag = "setup-action") { onStepAction(step) }
    }
    if (a11y && view.showAppInfo) PillButton(PhoneSetupCopy.APP_INFO, primary = false, tag = "setup-app-info", onClick = onAppInfo)
    // 读到的开关只是参考:用户说打开了就往下走,哪一步都不会卡死
    if (step in PhoneSetupFlow.CONFIRMABLE) PillButton(PhoneSetupCopy.TURNED_ON_NEXT, primary = false, tag = "setup-confirm") { onConfirmStep(step) }
    if (step == SetupStep.PairingCode) ManualCode(askPort = !view.portFound, onSubmit = onSubmit)
    if (view.revisiting) LinkText(PhoneSetupCopy.REVISIT_BACK, "setup-revisit-back") { onRevisit(null) }
}

@Composable
private fun LinkText(text: String, tag: String?, onClick: () -> Unit) {
    Text(
        text, Modifier.padding(top = 6.dp).clickable(onClick = onClick).padding(vertical = 4.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        style = DeckType.Caption, color = DeckTheme.colors.accent,
    )
}

/** 无障碍开着:去系统设置前说一句,Deck 会自己读配对码。 */
@Composable
private fun AutoReadHint() {
    val c = DeckTheme.colors
    Row(
        Modifier.padding(top = 10.dp).fillMaxWidth().background(c.okSoft, DeckShapes.Chip)
            .padding(12.dp).testTag("setup-pairing-hint"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(DeckIcons.Check, null, Modifier.size(20.dp), tint = c.ok)
        Column {
            Text(PhoneSetupCopy.AUTO_READ_HINT, style = DeckType.Body.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
            // 有的系统一进设置就停掉 Deck 的无障碍、冻结后台:读不到时填码通知已经在通知栏里了
            Text(PhoneSetupCopy.AUTO_READ_FALLBACK, Modifier.padding(top = 4.dp), style = DeckType.Caption, color = c.ink2)
        }
    }
}

/** 无障碍没开:用三行编号小图示说清楚配对码怎么填进通知,不用离开配对窗口。 */
@Composable
private fun NotifyGuide() {
    val c = DeckTheme.colors
    val icons = listOf(DeckIcons.Phone, DeckIcons.Bell, DeckIcons.Key)
    Column(
        Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, DeckShapes.Chip)
            .padding(12.dp).testTag("setup-pairing-guide"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PhoneSetupCopy.NOTIFY_GUIDE.forEachIndexed { i, line ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(22.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = DeckType.Hint.copy(fontWeight = FontWeight.Bold), color = c.onAccent)
                }
                Icon(icons[i], null, Modifier.size(18.dp), tint = c.accent)
                Text(line, Modifier.weight(1f), style = DeckType.Body.copy(fontWeight = FontWeight.Medium), color = c.ink)
            }
        }
    }
}

/** 通知没弹出来时的兜底:在 App 里直接填码(找不到配对窗口时连带填端口)。 */
@Composable
private fun ManualCode(askPort: Boolean, onSubmit: (String, Int?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Text(
        PhoneSetupCopy.MANUAL_TOGGLE, Modifier.padding(top = 8.dp).clickable { open = !open }.padding(vertical = 4.dp).testTag("setup-manual"),
        style = DeckType.Caption, color = DeckTheme.colors.accent,
    )
    if (!open) return
    Text(PhoneSetupCopy.MANUAL_HINT, style = DeckType.Hint, color = DeckTheme.colors.ink3)
    DeckTextField(
        code, { code = it; error = null }, Modifier.fillMaxWidth().padding(top = 6.dp).keepsKeyboard().testTag("setup-code"),
        label = { Text(PhoneSetupCopy.CODE_LABEL) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
    if (askPort) {
        DeckTextField(
            port, { port = it; error = null }, Modifier.fillMaxWidth().padding(top = 6.dp).keepsKeyboard().testTag("setup-port"),
            label = { Text(PhoneSetupCopy.PORT_LABEL) }, supportingText = { Text(PhoneSetupCopy.PORT_HINT) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    error?.let { Text(it, Modifier.padding(top = 4.dp), style = DeckType.Hint, color = DeckTheme.colors.bad) }
    PillButton(PhoneSetupCopy.SUBMIT, primary = true, tag = "setup-submit") {
        val c = PairingCode.normalize(code)
        val p = if (askPort && port.isNotBlank()) PairingCode.port(port) else null
        error = when {
            c == null -> PhoneSetupCopy.CODE_INVALID
            askPort && port.isNotBlank() && p == null -> PhoneSetupCopy.PORT_INVALID
            else -> null
        }
        if (error == null && c != null) onSubmit(c, p)
    }
}

/** 用户填的无线调试端口:可能整段粘了「IP 地址和端口」(取最后一个冒号后面)、带空格或全角数字;不在 1–65535 为 null。 */
internal object ConnectPortInput {
    fun parse(text: String): Int? {
        val tail = text.substringAfterLast(':').substringAfterLast('：')
        val digits = tail.filterNot { it.isWhitespace() }.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }.joinToString("")
        return PairingCode.port(digits)
    }
}

/** 连不上时的兜底:填「无线调试」页面上的端口,点「连接」。 */
@Composable
private fun ConnectPort(onConnect: (Int) -> Unit) {
    var port by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    DeckTextField(
        port, { port = it; invalid = false }, Modifier.fillMaxWidth().padding(top = 10.dp).keepsKeyboard().testTag("setup-connect-port"),
        label = { Text(PhoneSetupCopy.CONNECT_PORT_LABEL) },
        supportingText = { Text(if (invalid) PhoneSetupCopy.PORT_INVALID else PhoneSetupCopy.CONNECT_PORT_HINT, color = if (invalid) DeckTheme.colors.bad else DeckTheme.colors.ink3) },
        singleLine = true, isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    PillButton(PhoneSetupCopy.CONNECT_PORT_SUBMIT, primary = false, tag = "setup-connect-port-submit") {
        val p = ConnectPortInput.parse(port)
        invalid = p == null
        if (p != null) onConnect(p)
    }
}

@Composable
private fun WorkingLine(scanning: Boolean) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), color = DeckTheme.colors.accent, strokeWidth = 2.dp)
        Text(
            if (scanning) PhoneSetupCopy.SCANNING_PORTS else PhoneSetupCopy.WORKING, Modifier.testTag("setup-working"),
            style = DeckType.Caption, color = DeckTheme.colors.ink2,
        )
    }
}

@Composable
private fun PillButton(text: String, primary: Boolean, tag: String? = null, onClick: () -> Unit) {
    DeckButton(
        text, onClick, Modifier.padding(top = 10.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        kind = if (primary) ButtonKind.Primary else ButtonKind.Tonal, size = ButtonSize.Small,
    )
}

// ---------- 设置页「高级」 ----------

/** 「高级」分组里内置助手的三行:状态、重新配对、解除配对(要确认)。没配对过时不能解除。 */
@Composable
fun PhoneHelperSection(status: BuiltinShellStatus, onRepair: () -> Unit, onUnpair: () -> Unit, usbDebugging: Boolean = true) {
    var confirming by remember { mutableStateOf(false) }
    GroupCard {
        val (value, tone) = PhoneSetupCopy.statusValue(status)
        ListRow(DeckIcons.Phone, PhoneSetupCopy.ROW_TITLE, PhoneSetupCopy.statusLine(status, usbDebugging), first = true) {
            RowValue(value, tone)
        }
        ListRow(DeckIcons.Link, PhoneSetupCopy.REPAIR, note = PhoneSetupCopy.REPAIR_SUBTITLE, onClick = onRepair) {
            RowChevron()
        }
        val paired = status != BuiltinShellStatus.NotPaired
        ListRow(
            DeckIcons.Close, PhoneSetupCopy.UNPAIR,
            titleColor = if (paired) DeckTheme.colors.bad else DeckTheme.colors.ink3, tone = if (paired) TileTone.Bad else TileTone.Neutral, onClick = if (paired) ({ confirming = true }) else null,
        )
    }
    if (confirming) {
        DeckDialog(
            onDismissRequest = { confirming = false },
            title = { Text(PhoneSetupCopy.UNPAIR_TITLE) },
            text = { Text(PhoneSetupCopy.UNPAIR_BODY) },
            confirmButton = { TextButton({ confirming = false; onUnpair() }) { Text(PhoneSetupCopy.UNPAIR_CONFIRM, color = DeckTheme.colors.bad) } },
            dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---------- 对话页 ----------

/** 任务要用手机而手机操作没准备好时,任务卡片下面的一行。 */
@Composable
fun PhoneSetupLine(onOpen: () -> Unit) {
    val shape = DeckShapes.Card
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).cardSurface(DeckTheme.colors, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(PhoneSetupCopy.DEGRADED_LINE, Modifier.weight(1f), style = DeckType.Caption, color = DeckTheme.colors.ink2)
        Text(
            if (com.meixu6693.dshdeck.BuildConfig.HARNESS_PRODUCT) stringResource(R.string.phone_control_enable)
            else PhoneSetupCopy.DEGRADED_ACTION, Modifier.clickable(onClick = onOpen).padding(4.dp).testTag("phone-setup-open"),
            style = DeckType.Body.copy(fontWeight = FontWeight.SemiBold), color = DeckTheme.colors.accent,
        )
    }
}
