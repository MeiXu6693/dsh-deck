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

/** Match an assistant surface, never screen text or the wake phrase itself. */
internal class VendorWake(private val service: ScreenAccessibility) {
    private val handler = Handler(Looper.getMainLooper())
    private val flags by lazy { FeatureFlags.get(service) }
    private var lastLaunch = -3000L
    private var candidate = -1
    private var activityPackage: String? = null
    private var excluded = -1

    fun observe(event: AccessibilityEvent) {
        val state = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!state && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        if (!flags.vendorWake() || flags.quitRequested()) return
        val id = event.windowId
        if (id < 0) return
        val pkg = event.packageName?.toString()
        if (state) {
            if (pkg !in assistants) return
            val name = event.className?.toString()?.substringAfterLast('.')?.lowercase() ?: return
            if (ignored.any(name::contains)) {
                excluded = id
                if (candidate == id) resetCandidate()
                return
            }
            if (surfaces.none(name::contains)) return
            excluded = -1
            activityPackage = pkg
        } else {
            if (event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) {
                if (excluded == id) excluded = -1
                if (candidate == id) resetCandidate()
                return
            }
            if (id == excluded || event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_ADDED == 0) return
            if (pkg != null && pkg !in assistants) return
            if (candidate != -1) return
        }
        candidate = id
        handler.removeCallbacks(resolve)
        handler.postDelayed(resolve, 100)
    }

    private val resolve = Runnable {
        val id = candidate
        val expected = activityPackage
        resetCandidate()
        // Window ids are reused. Check ownership, focus and policy at dispatch time.
        runCatching { launch(id, expected) }
    }

    private fun launch(id: Int, expected: String?) {
        if (ScreenAccessibility.instance.value !== service || !flags.vendorWake() || flags.quitRequested()) return
        val app = service.application as DeckApp
        if (app.appAccess.sensitiveUi || app.phone.smsLogin.privateLoginActive ||
            app.getSystemService(PowerManager::class.java)?.isInteractive != true ||
            app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunch < 3000 || app.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL) return
        val window = service.windowsOn(Display.DEFAULT_DISPLAY).firstOrNull { it.id == id && it.isFocused && it.isActive } ?: return
        val pkg = window.root?.packageName?.toString() ?: return
        if (pkg !in assistants || app.appAccess.current().denial(pkg) != null) return
        val info = app.packageManager.getApplicationInfo(pkg, 0)
        if (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return
        // A window-only event has no Activity class. Accept only floating surfaces.
        if (expected != null) {
            if (pkg != expected) return
        } else {
            val bounds = android.graphics.Rect()
            window.getBoundsInScreen(bounds)
            if (bounds.isEmpty || bounds.height() >= service.resources.displayMetrics.heightPixels * .9f) return
        }
        if (!WakeVoice.available(app) || !service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) return
        lastLaunch = now
        // Send Back only once. Wait for slow vendor exit animations without
        // letting the new overlay intercept the Back meant for the assistant.
        awaitDismissal(id, pkg)
    }

    private fun awaitDismissal(id: Int, pkg: String) {
        handler.postDelayed({
            val app = service.application as DeckApp
            if (ScreenAccessibility.instance.value !== service || !flags.vendorWake() || flags.quitRequested() ||
                SystemClock.elapsedRealtime() - lastLaunch > 1200 || app.appAccess.current().denial(pkg) != null) {
                return@postDelayed
            }
            val windows = runCatching { service.windowsOn(Display.DEFAULT_DISPLAY) }.getOrNull() ?: return@postDelayed
            if (windows.any { it.id == id && (it.isActive || it.isFocused) }) awaitDismissal(id, pkg)
            else WakeVoice.open(app)
        }, 120)
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        excluded = -1
        resetCandidate()
    }

    private fun resetCandidate() {
        handler.removeCallbacks(resolve)
        candidate = -1
        activityPackage = null
    }

    private companion object {
        private val assistants = setOf(
            "com.miui.voiceassist", "com.miui.voicetrigger", "com.xiaomi.voiceassistant", "com.xiaomi.aiasst.service",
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
