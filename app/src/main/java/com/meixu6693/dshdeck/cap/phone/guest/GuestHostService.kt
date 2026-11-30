package com.meixu6693.dshdeck.cap.phone.guest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.PhoneTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the chosen pairing reachable while the user switches into the container on this phone. */
internal class GuestHostService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var target: PhoneTarget? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = PhoneTarget.current(this)
        if (current == PhoneTarget.Android) {
            stopSelf()
            return START_NOT_STICKY
        }
        target = current
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.guest_status_title), NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.deck_launcher_art)
            .setContentTitle(getString(R.string.guest_status_title))
            .setContentText(getString(R.string.guest_host_notification)).setOngoing(true).build())
        scope.launch { runCatching { GuestConnections.get(this@GuestHostService).slot(current).resume() } }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        target?.let { GuestConnections.get(this).slot(it).suspendListener() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "deck-guest-host"
        private const val NOTIFICATION = 4811

        fun start(context: Context) {
            context.startForegroundService(Intent(context, GuestHostService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuestHostService::class.java))
        }
    }
}
