package com.meixu6693.dshdeck.cap.phone

import android.content.Context
import android.os.Build
import com.meixu6693.dshdeck.assistant.AssistantWindow
import com.meixu6693.dshdeck.cap.phone.a11y.BasicScreen
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.cap.phone.setup.BuiltinShellManager
import com.meixu6693.dshdeck.cap.phone.setup.DarkScreenProbe
import com.meixu6693.dshdeck.cap.phone.setup.BuiltinShellRecovery
import com.meixu6693.dshdeck.cap.phone.setup.PairingCoordinator
import com.meixu6693.dshdeck.cap.phone.setup.PhoneSetupPrompt
import com.meixu6693.dshdeck.cap.phone.shell.BuiltinShellConnection
import com.meixu6693.dshdeck.cap.phone.shell.HelperHub
import com.meixu6693.dshdeck.cap.phone.shell.SharedShell
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellControl
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.settings.RecoverySettings

/**
 * 手机能力在 Deck 进程里的服务,由 App 建一份、经 [Owner] 给出:内置助手(交接落点、配对与看门狗、
 * 自动恢复与授权)、任务和启动恢复共用的那条 shell 连接、配对流程、「去设置」提示。
 * 助手进程(HelperMain、ShellService)跑在 shell 身份下,没有 App 对象,不经这里。
 */
class PhoneServices(context: Context) {
    private val app = context.applicationContext

    /** 助手交来 Binder 的落点:助手只认一个进程里的一个落点。 */
    val hub = HelperHub(app)

    internal fun helperConnected(): Boolean {
        val helper = hub.shell.value ?: return false
        return helper.asBinder().isBinderAlive && hub.sourceOf(helper)?.let(shellManager::sourceEnabled) == true
    }

    internal fun helperRecoverable() = with(shellManager) {
        sourceEnabled(HelperSource.Shizuku) && shizuku.state.value.ready ||
            sourceEnabled(HelperSource.WirelessDebugging) && wirelessPaired || root.state.value.enabled
    }

    internal fun displayAccessible() = Build.VERSION.SDK_INT >= Prerequisites.MIN_SDK &&
        ScreenAccessibility.instance.value != null

    internal fun sdkDisplayAvailable() = displayAccessible() &&
        (helperConnected() || helperRecoverable())

    internal fun basicAuthorized() = displayAccessible() || DeckPermissions.assistantHeld(app)

    // Pairing or a known grant counts even while the privileged helper is starting.
    internal fun basicOnly() = !helperConnected() && !helperRecoverable() &&
        PhoneControlSettings.get(app).basicEnabled && (basicAuthorized() || recoverySettings.accessibilitySeen)

    // An assistant role can still offer a subset of tools, but cannot replace input.
    internal fun needsAccessibility() = !displayAccessible() && recoverySettings.accessibilitySeen && basicOnly()

    /** Discovery never pairs, starts a helper or changes the selected display. */
    internal fun interactiveTools(mainScreen: Boolean): Set<String> {
        if (displayAccessible() && helperConnected()) {
            // Never replace a per-window capture with a whole-screen image.
            return if (mainScreen && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                PhoneCapabilities.withoutCapture else PhoneCapabilities.webTools
        }
        if (!PhoneControlSettings.get(app).basicEnabled) return emptySet()
        val accessible = displayAccessible() && AssistantWindow.primaryUnlocked(app)
        val control = mainScreen && accessible && BasicScreen.singleProfile(app)
        val assistant = !control && AssistantWindow.active(app)
        val canCaptureWindow = control && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            (ScreenAccessibility.instance.value?.serviceInfo?.capabilities ?: 0) and
                android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
        return PhoneCapabilities.primaryTools(mainScreen, accessible || assistant,
            assistant && AssistantWindow.contextAllowed, control, canCaptureWindow)
    }

    /** Opt-in incoming SMS login and process-wide single-attempt admission. */
    val smsLogin by lazy { com.meixu6693.dshdeck.cap.phone.sms.SmsLoginRuntime(app) }

    /** 配对、经 adbd 起助手、看门狗。 */
    val shellManager = BuiltinShellManager(app, hub) { recoverySettings.consent.value }

    /** 内置助手本身(状态、配对、重试、解除配对)。 */
    val shellControl: BuiltinShellControl get() = shellManager.engine

    /** 自动恢复与授权开关的设置。 */
    val recoverySettings: RecoverySettings by lazy { RecoverySettings(RecoverySettings.prefs(app)) }

    /** 自动恢复与那几项授权开关。 */
    val recovery: BuiltinShellRecovery by lazy { BuiltinShellRecovery(app, shellManager.commandRunner, recoverySettings, shellControl) }

    /** 任务与启动恢复共用的那条 shell 连接。 */
    val sharedShell = SharedShell { BuiltinShellConnection(hub) { shellManager.need() } }

    /** 音量键熄屏:本机有哪些授权、能走哪条通道(Shizuku > root > 无线调试 > USB > 最低亮度透明浮层)。 */
    val darkScreenAccess: DarkScreenProbe by lazy { DarkScreenProbe(app, hub, shellManager) }

    /** 一次配对的全过程。 */
    val pairing: PairingCoordinator by lazy { PairingCoordinator(app, shellControl) }

    /** 任务要用手机、助手却没在运行时的提示。 */
    val setupPrompt = PhoneSetupPrompt(app)

    /** 给出进程里那一份的 Application。 */
    interface Owner {
        val phone: PhoneServices
    }

    companion object {
        fun of(context: Context): PhoneServices = (context.applicationContext as? Owner)?.phone
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement PhoneServices.Owner to give the phone's shared services")
    }
}
