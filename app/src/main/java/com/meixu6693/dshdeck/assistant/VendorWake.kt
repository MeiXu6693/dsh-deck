package com.meixu6693.dshdeck.assistant

import android.content.pm.ApplicationInfo
import com.gvoice.air.service.VoiceInterceptor
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.webshell.WakeVoice
import com.meixu6693.dshdeck.webshell.voiceStage

/** Deck owns consent and the destination. GVoice Air owns assistant recognition. */
internal class VendorWake(private val owner: ScreenAccessibility) : VoiceInterceptor(owner) {
    private val flags by lazy { FeatureFlags.get(owner) }
    private val app get() = owner.application as DeckApp

    override fun enabled(): Boolean = ScreenAccessibility.instance.value === owner &&
        flags.vendorWake() && !flags.quitRequested()

    override fun allowLocked(): Boolean = flags.lockedWake()

    override fun canForward(pkg: String, locked: Boolean): Boolean {
        if (!enabled() || app.appAccess.current().denial(pkg) != null || !WakeVoice.available(app, locked)) return false
        val info = try {
            owner.packageManager.getApplicationInfo(pkg, 0)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            return false
        }
        return info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }

    override fun forward(pkg: String, locked: Boolean) {
        if (!canForward(pkg, locked)) return
        if (locked) LockedAssistantActivity.launch(owner) else WakeVoice.open(app)
    }

    override fun trace(stage: String) = voiceStage(stage)
}
