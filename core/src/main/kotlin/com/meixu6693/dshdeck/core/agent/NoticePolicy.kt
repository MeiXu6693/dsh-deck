package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.safety.guard.DIAGNOSTIC_VERBS
import com.meixu6693.dshdeck.core.screen.observation.Place
import com.meixu6693.dshdeck.core.screen.observation.PlaceKind
import com.meixu6693.dshdeck.core.prompt.Feedback
import com.meixu6693.dshdeck.core.tool.Verb

internal object NoticePolicy {
    /** 结果附的图配的说明;[offScreen] 为 true 表示是不动屏幕的工具读到的图片文件,不是屏幕画面。 */
    fun imageNote(verb: Verb?, offScreen: Boolean): String = when {
        // 回看补发的图放在这里,对裁剪来说就是新图
        verb == Verb.ViewPastScreens -> Feedback["recalled_note"]
        offScreen -> Feedback["file_image_note"]
        verb in DIAGNOSTIC_VERBS -> Feedback["screenshot_note"]
        // 动作成功后自动附的画面;只有它是最新的,更早的画面会被换成可回看的占位
        else -> Feedback["action_frame_note"]
    }

    fun screenMapPackage(verb: Verb?, place: Place?): String? =
        place?.takeIf {
            it.kind == PlaceKind.App && (verb == Verb.Observe || verb == Verb.ListElements || verb == Verb.LaunchApp)
        }?.name
}
