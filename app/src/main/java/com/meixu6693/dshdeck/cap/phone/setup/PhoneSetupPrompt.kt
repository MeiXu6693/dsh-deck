package com.meixu6693.dshdeck.cap.phone.setup

import android.content.Context
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.setup.ui.SetupPermissionsActivity
import com.meixu6693.dshdeck.task.TaskService
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.ui.notify.DeckNotify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 任务要用手机、内置助手却没在运行时举一下手:对话页在那轮问答下面放一行「去设置」。
 * 网页、文件类任务不会碰到这里。由 [com.meixu6693.dshdeck.cap.phone.PhoneServices] 建一份,任务与对话页共用。
 */
class PhoneSetupPrompt(context: Context) {
    /** 发现手机没就绪的那次运行:它所在的对话,和(运行记录开得出来时)它的编号;对话页据此把提示挂在那轮下面。 */
    data class Need(val conversationId: String?, val runId: String?)

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _needed = MutableStateFlow<Need?>(null)
    val needed: StateFlow<Need?> = _needed.asStateFlow()

    fun request(conversationId: String?, runId: String?) {
        _needed.value = Need(conversationId, runId)
        if (conversationId?.startsWith(WebPhoneTurns.CONVERSATION_PREFIX) == true) {
            val open = PendingIntent.getActivity(app, 0, SetupPermissionsActivity.intent(app, phoneSetup = true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notice = DeckNotify.base(
                app, TaskService.CHANNEL_ATTENTION,
                app.getString(R.string.phone_control_setup_required), app.getString(R.string.phone_control_enable),
            )
                .setContentIntent(open)
                .setAutoCancel(true)
                .addAction(Notification.Action.Builder(null, app.getString(R.string.phone_control_enable), open).build())
                .build()
            app.getSystemService(NotificationManager::class.java).notify(PREFS, 1, notice)
        }
    }

    fun clear() {
        _needed.value = null
        app.getSystemService(NotificationManager::class.java).cancel(PREFS, 1)
    }

    /** 首次打开时自动进引导;看过(完成或点了「稍后」)就不再自动进。 */
    fun guideSeen(): Boolean = prefs.getBoolean(SEEN, false)

    fun markGuideSeen() {
        prefs.edit().putBoolean(SEEN, true).apply()
    }

    private companion object {
        const val PREFS = "phone_setup"
        const val SEEN = "guide_seen"
    }
}
