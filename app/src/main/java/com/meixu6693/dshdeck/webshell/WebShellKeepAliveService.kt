package com.meixu6693.dshdeck.webshell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.NotificationPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * DSH Web host 的前台服务：宿主在跑，通知栏就常驻一条「服务运行中」。
 *
 * 只观察 [WebShellHostKeeper] 的状态，不自己起宿主；被系统按 START_STICKY 重建时，
 * 没有活着的宿主就立刻停（绝不偷偷拉起），有宿主才继续挂通知。
 */
class WebShellKeepAliveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observer: Job? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val initial = WebShellHostKeeper.state.value
        startForeground(NOTIFICATION_ID, notification(initial))
        started = true
        if (initial is HostState.Stopped || initial is HostState.Exited) {
            stopSelf()
            return
        }
        observer = scope.launch {
            WebShellHostKeeper.state.collect { current ->
                when (current) {
                    is HostState.Stopped, is HostState.Exited -> stopSelf()
                    else -> {
                        val built = notification(current)
                        if (started) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, built)
                        else {
                            startForeground(NOTIFICATION_ID, built)
                            started = true
                        }
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!BuildConfig.HARNESS_PRODUCT || FeatureFlags.get(this).quitRequested()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val state = WebShellHostKeeper.state.value
        if (state is HostState.Stopped || state is HostState.Exited) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        observer?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val channel = NotificationChannel(
            CHANNEL,
            getString(R.string.webshell_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.webshell_service_running_detail)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(state: HostState): Notification {
        val title = if (state is HostState.Starting) {
            getString(R.string.webshell_service_starting)
        } else {
            getString(R.string.webshell_service_running)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            WebShellActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(getString(R.string.webshell_service_running_detail))
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "DeckWebShellService"

        /** 旧版本就在用这个频道与编号，保留以免用户已关掉的频道又被重新打开。 */
        private const val CHANNEL = "deck_webshell_host"
        private const val NOTIFICATION_ID = 43199

        fun start(context: Context) {
            if (!NotificationPermission.mayPostWithoutPrompt(context)) return
            val intent = Intent(context, WebShellKeepAliveService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { Log.w(TAG, "Android declined the WebShell foreground service", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, WebShellKeepAliveService::class.java)) }
        }
    }
}
