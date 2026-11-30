package com.meixu6693.dshdeck.harness

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

class WebHostForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Deck Web host", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(ID, Notification.Builder(this, CHANNEL)
            .setSmallIcon(com.meixu6693.dshdeck.R.drawable.ic_notification)
            .setContentTitle("Deck Web host")
            .setOngoing(true)
            .build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }
    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "web_host"
        private const val ID = 73
        fun start(context: Context) = context.startForegroundService(Intent(context, WebHostForegroundService::class.java))
    }
}
