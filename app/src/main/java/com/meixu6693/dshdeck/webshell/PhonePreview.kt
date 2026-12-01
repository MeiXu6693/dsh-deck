package com.meixu6693.dshdeck.webshell

import android.util.Log
import com.meixu6693.dshdeck.DeckApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 任务画面出现时自动拉起悬浮窗，agent 和 DSH 都不需要知道小窗。 */
object PhonePreview {
    private const val TAG = "DeckPhonePreview"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun observe(app: DeckApp) {
        scope.launch {
            app.taskState.preview.collect { (frame, needs, done, input) ->
                if (frame == null) {
                    PhonePreviewPopup.releaseFinishedInput()
                    if (com.meixu6693.dshdeck.settings.FeatureFlags.get(app).previewAutoHide()) {
                        Log.i(TAG, "hide because previewAutoHide")
                        PhonePreviewOverlay.hide()
                    }
                    return@collect
                }
                Log.i(TAG, "phone frame ${frame.width}x${frame.height} needs=$needs done=$done")
                // 无障碍浮层不需要「显示在其他应用上层」权限;无障碍没连上时由浮层自己记一句。
                PhonePreviewOverlay.show(app, frame, needs, done, input)
            }
        }
    }
}
