package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.ui.notify.DeckNotify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.NotificationPermission
import com.meixu6693.dshdeck.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import com.meixu6693.dshdeck.remote.RemoteActivity
import kotlinx.coroutines.launch

/** One notification for the local host or the selected remote connection.
 * A sticky restart goes through the same recovery gate as a system binding. */
class WebShellKeepAliveService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observer: Job? = null
    private var started = false
    private val permissions = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!intent.getBooleanExtra(NotificationManager.EXTRA_BLOCKED_STATE, false)) {
                refreshNotification(context)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DeckRecovery.serviceCreated()
        val flags = FeatureFlags.get(this)
        val initial = WebShellHostKeeper.state.value
        if (flags.quitRequested() || (inactive(initial, remote.value) && !DeckRecovery.eligible(this))) {
            stopSelf()
            return
        }
        ensureChannel()
        try {
            startForeground(NOTIFICATION_ID, notification(initial, remote.value))
        } catch (denied: RuntimeException) {
            Log.w(TAG, "Cannot enter foreground: " + denied.javaClass.simpleName)
            stopSelf()
            return
        }
        // Check the previous process's recovery permission before writing our own marker.
        hosting = true
        if (inactive(initial, remote.value)) DeckRecovery.serviceReady(this)
        DeckRecovery.running(this, true)
        ContextCompat.registerReceiver(this, permissions, IntentFilter().apply {
            addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        started = true
        observer = scope.launch {
            combine(WebShellHostKeeper.state, remote, refresh) { host, session, _ -> host to session }
                .collect { (current, session) ->
                    if (flags.quitRequested() || inactive(current, session)) stopSelf()
                    else {
                        val built = notification(current, session)
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, built)
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!started || FeatureFlags.get(this).quitRequested()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val state = WebShellHostKeeper.state.value
        if (inactive(state, remote.value)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        (application as com.meixu6693.dshdeck.DeckApp).removedFromRecents(rootIntent)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        hosting = false
        if (started) unregisterReceiver(permissions)
        DeckRecovery.running(this, false)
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
            description = getString(R.string.remote_locations)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun inactive(state: HostState, session: Session?) =
        session == null && (state is HostState.Stopped || state is HostState.Exited || state is HostState.Failed)

    private fun notification(state: HostState, session: Session?): Notification {
        val title = getString(R.string.app_name)
        val place = session?.name ?: getString(R.string.remote_here)
        val destination = if (session == null) WebShellActivity.intent(this)
            else Intent(this, RemoteActivity::class.java)
        val open = PendingIntent.getActivity(
            this, 0, destination.setAction(PICK_LOCATION)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val detail = when {
            session?.recovering == true -> getString(R.string.remote_wait_notification, place)
            session == null && state !is HostState.Ready -> getString(R.string.webshell_service_starting)
            else -> getString(R.string.remote_running, place)
        }
        val builder = DeckNotify.service(this, CHANNEL, title, detail)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(DeckNotify.service(this, CHANNEL, getString(R.string.remote_public)).build())
            .setShowWhen(false)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        // Web phone sessions live under this foreground host. TaskService
        // needs its own foreground lease only for independent work.
        @Volatile internal var hosting = false
            private set
        const val PICK_LOCATION = "com.meixu6693.dshdeck.PICK_LOCATION"
        private data class Session(val owner: Any, val name: String, val recovering: Boolean = false)
        private val remote = MutableStateFlow<Session?>(null)
        private val refresh = MutableStateFlow(0L)

        // Permission changes do not emit host state. Repost the same id even
        // when the service was running with its notification suppressed.
        internal fun refreshNotification(context: Context) {
            if (!DeckPermissions.notificationsAllowed(context)) return
            if (hosting) refresh.update { it + 1 }
            else if (remote.value != null || WebShellHostKeeper.state.value is HostState.Ready) start(context)
        }

        internal fun connected(context: Context, owner: Any, name: String) {
            remote.value = Session(owner, name)
            start(context.applicationContext)
        }

        internal fun reconnecting(context: Context, owner: Any, name: String) {
            if (remote.value?.owner !== owner && remote.value != null) return
            val next = Session(owner, name, recovering = true)
            if (remote.value == next) return
            remote.value = next
            start(context.applicationContext)
        }

        internal fun disconnected(owner: Any) {
            if (remote.value?.owner === owner) remote.value = null
        }

        private const val TAG = "DeckWebShellService"

        /** 旧版本就在用这个频道与编号，保留以免用户已关掉的频道又被重新打开。 */
        private const val CHANNEL = "deck_webshell_host"
        private const val NOTIFICATION_ID = 43199
        // Separate from the foreground notification so late service teardown cannot remove it.
        private const val PAUSED_TAG = "paused"

        internal fun showPaused(context: Context) {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (!manager.areNotificationsEnabled() || !NotificationPermission.mayPostWithoutPrompt(context)) return
                val open = PendingIntent.getActivity(
                    context, NOTIFICATION_ID,
                    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val detail = context.getString(R.string.remote_paused)
                val paused = DeckNotify.service(context, CHANNEL, context.getString(R.string.app_name), detail)
                    .setContentIntent(open)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setPublicVersion(DeckNotify.service(context, CHANNEL, detail).build())
                    .setShowWhen(false)
                    .build()
                manager.notify(PAUSED_TAG, NOTIFICATION_ID, paused)
            }.onFailure { Log.w(TAG, "Cannot post paused notification: " + it.javaClass.simpleName) }
        }

        internal fun clearPaused(context: Context) {
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(PAUSED_TAG, NOTIFICATION_ID) }
                .onFailure { Log.w(TAG, "Cannot clear paused notification: " + it.javaClass.simpleName) }
        }

        fun start(context: Context): Boolean {
            if (hosting) return true
            if (FeatureFlags.get(context).quitRequested() || !NotificationPermission.mayPostWithoutPrompt(context)) return false
            val intent = Intent(context, WebShellKeepAliveService::class.java)
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure { Log.w(TAG, "Android declined the WebShell foreground service", it) }.getOrDefault(false)
        }

        fun stop(context: Context) {
            if (remote.value != null && !FeatureFlags.get(context).quitRequested()) return
            runCatching { context.stopService(Intent(context, WebShellKeepAliveService::class.java)) }
        }
    }
}
