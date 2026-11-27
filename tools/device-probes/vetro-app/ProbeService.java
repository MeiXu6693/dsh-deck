package com.wangzan101.vetroprobe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

public final class ProbeService extends Service {
    private static final String CHANNEL = "vetro-background-probe";
    private static final String STOP = "com.wangzan101.vetroprobe.STOP_TEST";
    private static final long TEST_LIMIT_MS = 20 * 60 * 1000L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wake;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
            "Vetro background test", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
            new Intent(this, ProbeService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification notice = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Vetro background test")
            .setContentText("The on-device Android guest is being tested")
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "Stop test", stop).build())
            .build();
        startForeground(1, notice);
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "VetroProbe:background");
            wake.acquire(TEST_LIMIT_MS);
            handler.postDelayed(this::stopSelf, TEST_LIMIT_MS);
            Log.i("VetroProbe", "Foreground test service active");
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (wake != null && wake.isHeld()) wake.release();
        Log.i("VetroProbe", "Foreground test service stopped");
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
