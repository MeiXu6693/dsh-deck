package com.meixu6693.dshdeck.harness

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.NotificationPermission
import com.meixu6693.dshdeck.ui.notify.DeckNotify
import com.meixu6693.dshdeck.webshell.WebShellActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 更新期间的前台服务：DSH 运行时、Android Use 插件和 APK 更新都在 Deck 进程里跑，
 * 用户关掉更新弹窗甚至切到后台时，靠这条常驻通知既说明在做什么，也降低进程被回收的概率。
 *
 * 只读 [DeckUpdateCoordinator] 的快照，不发起、不取消任何更新；没有在跑就停自己。
 */
class DeckUpdateService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observer: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIFICATION_ID, notification(DeckUpdateCoordinator.summary()))
        observer = scope.launch {
            while (isActive) {
                val summary = DeckUpdateCoordinator.summary()
                if (summary == null) {
                    stopSelf()
                    break
                }
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(summary))
                delay(1_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        observer?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        DeckNotify.channel(this, CHANNEL, R.string.deck_update_channel_name, NotificationManager.IMPORTANCE_LOW) {
            description = getString(R.string.deck_update_channel_detail)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
    }

    private fun notification(summary: DeckUpdateCoordinator.UpdateSummary?): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            WebShellActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = DeckNotify.service(
            this, CHANNEL,
            summary?.title ?: getString(R.string.deck_update_running),
            summary?.detail ?: getString(R.string.deck_update_preparing),
        ).setContentIntent(open).setShowWhen(false)
        val percent = summary?.percent ?: -1
        if (percent >= 0) builder.setProgress(100, percent, false) else builder.setProgress(0, 0, true)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    companion object {
        private const val TAG = "DeckUpdateService"

        /** 与 WebShell 服务用不同频道和编号：用户关掉其中一个，不影响另一个。 */
        private const val CHANNEL = "deck_updates"
        private const val NOTIFICATION_ID = 43197

        fun start(context: Context) {
            if (!NotificationPermission.mayPostWithoutPrompt(context)) return
            val intent = Intent(context, DeckUpdateService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "Android declined the update foreground service", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, DeckUpdateService::class.java)) }
        }
    }
}
