package com.meixu6693.dshdeck.webshell

import android.util.Log
import com.meixu6693.dshdeck.DeckApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 任务画面出现时自动拉起悬浮窗，agent 和 DSH 都不需要知道小窗。 */
object PhonePreview {
    private const val TAG = "DeckPhonePreview"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun observe(app: DeckApp) {
        scope.launch {
            combine(
                app.taskState.previewFrames,
                app.taskState.previewNeedsYou,
                app.taskState.previewDone,
            ) { frame, needs, done -> Triple(frame, needs, done) }.collect { (frame, needs, done) ->
                if (frame == null) {
                    if (com.meixu6693.dshdeck.settings.FeatureFlags.get(app).previewAutoHide()) {
                        Log.i(TAG, "hide because previewAutoHide")
                        PhonePreviewOverlay.hide()
                    }
                    return@collect
                }
                Log.i(TAG, "phone frame ${frame.width}x${frame.height} needs=$needs done=$done")
                if (android.provider.Settings.canDrawOverlays(app)) {
                    PhonePreviewOverlay.show(app, frame, needs, done, app.taskState.previewPipInput.value)
                } else {
                    Log.w(TAG, "overlay permission missing")
                }
            }
        }
    }
}
