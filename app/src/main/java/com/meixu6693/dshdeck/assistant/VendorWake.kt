package com.meixu6693.dshdeck.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.pm.ApplicationInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.webshell.WakeVoice
import com.meixu6693.dshdeck.webshell.voiceStage

/** Match an assistant surface, never screen text or the wake phrase itself. */
internal class VendorWake(private val service: ScreenAccessibility) {
    private val handler = Handler(Looper.getMainLooper())
    private val flags by lazy { FeatureFlags.get(service) }
    private var lastLaunch = -3000L
    // A voice board can be added alongside a status bar or IME window. Keep
    // the evidence for each id separate until the input focus has settled.
    private class Candidate {
        var activityPackage: String? = null
        var added = false
    }
    private val pending = mutableMapOf<Int, Candidate>()
    private val excluded = mutableSetOf<Int>()
    private var attempts = 0

    fun observe(event: AccessibilityEvent) {
        val state = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!state && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        if (!flags.vendorWake() || flags.quitRequested()) return
        val id = event.windowId
        val pkg = event.packageName?.toString()
        if (state) {
            if (pkg !in assistants) return
            val name = event.className?.toString()?.substringAfterLast('.')?.lowercase().orEmpty()
            if (ignored.any(name::contains)) {
                if (id >= 0) excluded.add(id)
                pending.remove(id)
                return
            }
            val matches = surfaces.any(name::contains)
            if (!matches && pkg != XIAOMI) return
            if (matches && id >= 0) excluded.remove(id)
            val candidate = pending.getOrPut(id, ::Candidate)
            if (matches && id >= 0) candidate.activityPackage = pkg
        } else {
            val changes = event.windowChanges
            if (changes and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) {
                excluded.remove(id)
                pending.remove(id)
                return
            }
            if (id in excluded || (changes != 0 && changes and WINDOW_SIGNALS == 0)) return
            // System window events may have no owner. Never infer it from the
            // event: verify the live root and installed package before Back.
            if (!pkg.isNullOrBlank() && pkg != "android" && pkg !in assistants) return
            val candidate = pending.getOrPut(id, ::Candidate)
            if (id >= 0 && changes and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0) candidate.added = true
        }
        if (!handler.hasCallbacks(resolve)) {
            attempts = 0
            handler.postDelayed(resolve, 90)
        }
    }

    private val resolve = Runnable {
        if (pending.isEmpty()) return@Runnable
        val retry = runCatching { resolveFocusedWindow() }.getOrElse {
            voiceStage("window-unavailable")
            false
        }
        if (retry && ++attempts < 4) scheduleRetry() else pending.clear()
    }

    private fun scheduleRetry() {
        handler.postDelayed(resolve, 110)
    }

    // Focus, the root and the HyperOS board title can settle in different frames.
    private fun resolveFocusedWindow(): Boolean {
        if (ScreenAccessibility.instance.value !== service || !flags.vendorWake() || flags.quitRequested()) return false
        val app = service.application as DeckApp
        if (app.getSystemService(PowerManager::class.java)?.isInteractive != true ||
            app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunch < 3000 || app.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL) return false
        val window = service.windowsOn(Display.DEFAULT_DISPLAY).firstOrNull { it.isFocused && it.isActive } ?: return true
        val id = window.id
        if (id in excluded) return false
        val candidate = pending[id] ?: pending[-1] ?: if (window.title?.toString() == XIAOMI_BOARD) {
            // A coalesced change can name the window that lost focus.
            Candidate()
        } else return true
        val root = window.root ?: service.rootInActiveWindow?.takeIf { it.windowId == id } ?: return true
        val pkg = root.packageName?.toString() ?: return true
        if (pkg !in assistants || app.appAccess.sensitiveUi || app.appAccess.current().denial(pkg) != null) return false
        if (candidate.activityPackage != null && candidate.activityPackage != pkg) return false

        // HyperOS presents XiaoAI as a full-display window, not an Activity.
        // The title and root class are exact platform identifiers, not user text.
        val xiaoAi = pkg == XIAOMI && (window.title?.toString() == XIAOMI_BOARD ||
            root.className?.toString() == "com.xiaomi.voiceassistant.mainui.board.FloatViewRootLayout" ||
            root.viewIdResourceName == "com.miui.voiceassist:id/voice_assist_root")
        if (!xiaoAi && candidate.activityPackage == null) {
            if (!candidate.added) return pkg == XIAOMI
            val bounds = android.graphics.Rect()
            window.getBoundsInScreen(bounds)
            if (bounds.isEmpty || bounds.height() >= service.resources.displayMetrics.heightPixels * .9f) {
                if (pkg != XIAOMI || attempts == 3) voiceStage("unrecognized-fullscreen")
                return pkg == XIAOMI
            }
        }
        voiceStage(if (xiaoAi) "xiaoai-board" else "assistant-window")
        launch(app, id, pkg, now)
        return false
    }

    private fun launch(app: DeckApp, id: Int, pkg: String, now: Long) {
        val info = app.packageManager.getApplicationInfo(pkg, 0)
        if (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return
        if (!WakeVoice.available(app)) return voiceStage("voice-not-ready")
        if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) return voiceStage("back-refused")
        voiceStage("back-requested")
        lastLaunch = now
        // Send Back only once. Wait for slow vendor exit animations without
        // letting the new overlay intercept the Back meant for the assistant.
        awaitDismissal(id, pkg)
    }

    private fun awaitDismissal(id: Int, pkg: String) {
        handler.postDelayed({
            val app = service.application as DeckApp
            if (SystemClock.elapsedRealtime() - lastLaunch > 1200) {
                voiceStage("assistant-dismiss-timeout")
                return@postDelayed
            }
            if (ScreenAccessibility.instance.value !== service || !flags.vendorWake() || flags.quitRequested() ||
                app.appAccess.current().denial(pkg) != null) {
                return@postDelayed
            }
            val windows = runCatching { service.windowsOn(Display.DEFAULT_DISPLAY) }.getOrNull() ?: return@postDelayed
            if (windows.any { it.id == id && (it.isActive || it.isFocused) }) awaitDismissal(id, pkg)
            else {
                voiceStage("assistant-dismissed")
                WakeVoice.open(app)
            }
        }, 120)
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        excluded.clear()
        pending.clear()
    }

    private companion object {
        private const val XIAOMI = "com.miui.voiceassist"
        private const val XIAOMI_BOARD = "voice_assist_root"
        private const val WINDOW_SIGNALS = AccessibilityEvent.WINDOWS_CHANGE_ADDED or
            AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or AccessibilityEvent.WINDOWS_CHANGE_FOCUSED or
            AccessibilityEvent.WINDOWS_CHANGE_TITLE
        private val assistants = setOf(
            XIAOMI, "com.miui.voicetrigger", "com.xiaomi.voiceassistant", "com.xiaomi.aiasst.service",
            "com.vivo.agent", "com.vivo.ai.copilot", "com.vivo.assistant", "com.vivo.voicewakeup",
            "com.heytap.speechassist", "com.coloros.speechassist", "com.oplus.speechassist",
            "com.oppo.speechassist", "com.oplus.breeno",
            "com.huawei.vassistant", "com.huawei.hiassistant", "com.huawei.voicewakeup",
            "com.hihonor.magicvoice", "com.hihonor.voiceassistant", "com.hihonor.yoyo",
            "com.samsung.android.bixby.agent",
        )
        private val ignored = listOf("setting", "permission", "guide", "onboard", "training", "privacy", "login", "consent", "install", "notice", "notification",
            "enroll", "authorize", "tutorial", "agreement", "record", "feedback", "history")
        private val surfaces = listOf("voice", "assist", "wake", "speech", "float", "bixby", "conversation",
            "copilot", "agent", "breeno", "yoyo", "xiaoai")
    }
}
