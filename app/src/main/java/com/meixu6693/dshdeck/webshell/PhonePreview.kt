package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.task.WebPhoneTurns
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import com.meixu6693.dshdeck.DeckApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 任务画面出现时自动拉起悬浮窗，agent 和 DSH 都不需要知道小窗。 */
object PhonePreview {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun observe(app: DeckApp) {
        val flags = FeatureFlags.get(app)
        val visibility = combine(
            flags.floatingWindowsChanges(), flags.previewVisibleChanges(), flags.previewOutsideChanges(),
            app.foreground.visible, flags.quitChanges(),
        ) { windows, enabled, outside, inside, quit ->
            windows && enabled && !quit && (inside || outside)
        }.combine(app.foreground.entered) { visible, open -> visible && open }.distinctUntilChanged()
        scope.launch {
            combine(visibility, flags.previewAutoHideChanges(), app.taskState.phonePreview, WebPhoneTurns.previewOwner) {
                visible, autoHide, preview, owner ->
                val wire = preview?.run?.webPhoneWire
                val live = preview?.takeUnless { it.done || (wire != null && wire != owner) }
                Triple(visible, autoHide, live)
            }.collect { (visible, autoHide, preview) ->
                PhonePreviewPopup.setPreviewVisible(visible)
                if (preview == null) {
                    PhonePreviewPopup.clearEndedControl()
                    PhonePreviewPopup.finishPreview(autoHide)
                } else {
                    PhonePreviewPopup.show(app, preview.bitmap, preview.needsYou, false, preview.run)
                }
            }
        }
    }
}
