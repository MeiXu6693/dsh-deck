package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.sessionPreferences
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.agent.Turn
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.task.TaskService
import com.meixu6693.dshdeck.task.applyScheduledQuietHours
import com.meixu6693.dshdeck.ui.MainActivity
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Only the next wake instant is projected into Android's alarm manager. */
internal object HarnessAlarm {
    private const val REQUEST = 0x445348
    const val CHANGED = "[deck-schedule] changed"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val read = Mutex()
    private var observer: Job? = null
    @Volatile private var nextAt: Long? = null
    @Volatile private var loaded = false
    @Volatile private var awake = false
    val workingNow get() = awake
    private var retryAt = 0L

    @Synchronized
    fun observe(context: Context) {
        val app = context.applicationContext
        // A deferred startup can reach here after the user has already quit.
        if (FeatureFlags.get(app).quitRequested()) return
        if (observer?.isActive != true) {
            observer = scope.launch { for (change in changes) reload(app) }
        }
        refresh(app)
    }

    /** Re-read the derived alarm time from the active DSH home and re-arm. */
    suspend fun reload(context: Context) = read.withLock {
        val app = context.applicationContext
        if (FeatureFlags.get(app).quitRequested()) return@withLock
        val next = try {
            DshHomeStores.get(app).readAlarm()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return@withLock
        }
        synchronized(this) {
            if (!FeatureFlags.get(app).quitRequested()) {
                nextAt = next
                loaded = true
                rearm(app)
            }
        }
    }

    fun refresh(context: Context) {
        if (!FeatureFlags.get(context.applicationContext).quitRequested()) changes.trySend(Unit)
    }

    @Synchronized
    fun rearm(context: Context) {
        if (!loaded) return
        val manager = context.getSystemService(AlarmManager::class.java)
        val pending = pending(context)
        val time = if (FeatureFlags.get(context).quitRequested()) null else nextAt
        val now = System.currentTimeMillis()
        if (time == null || (awake && time <= now)) {
            manager.cancel(pending)
            return
        }
        val whenMs = maxOf(time, now + 500L, retryAt.takeIf { time <= now } ?: 0L)
        try {
            if (exact(context)) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pending)
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pending)
        } catch (_: SecurityException) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pending)
        }
    }

    @Synchronized
    fun working(context: Context, active: Boolean, retry: Boolean = false) {
        awake = active
        retryAt = if (retry) System.currentTimeMillis() + 5 * 60_000 else 0L
        rearm(context)
    }

    fun exact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun dueSoon(context: Context, windowMs: Long): Boolean =
        nextAt?.let { it <= System.currentTimeMillis() + windowMs } == true

    @Synchronized
    fun suspend(context: Context) {
        observer?.cancel()
        observer = null
        nextAt = null
        retryAt = 0L
        loaded = false
        context.getSystemService(AlarmManager::class.java).cancel(pending(context))
        context.stopService(Intent(context, HarnessWakeService::class.java))
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST, Intent(context, HarnessAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

class HarnessAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (FeatureFlags.get(context).quitRequested()) return
        HarnessWakeService.start(context)
    }
}

class HarnessWakeService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var monitor: Job? = null
    @Volatile private var retry = false
    private var cpu: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (FeatureFlags.get(this).quitRequested()) {
            stopSelf()
            return START_NOT_STICKY
        }
        TaskService.ensureChannels(this)
        startForeground(WORK_NOTIFICATION, statusNotification())
        (application as com.meixu6693.dshdeck.DeckApp).prepareForWork()
        val mode = if (HarnessSettings(this).keepResident) START_STICKY else START_NOT_STICKY
        if (monitor?.isActive == true) {
            wake.trySend(Unit)
            return mode
        }
        cpu = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:harness-schedule").apply {
                setReferenceCounted(false)
            }
        monitor = scope.launch { runMonitor() }
        return mode
    }

    private suspend fun runMonitor() {
        val settings = HarnessSettings(this)
        do {
            retry = false
            HarnessAlarm.working(this, true)
            withCpu { acquire(SERVICE_LIMIT + 30_000) }
            try {
                // A cold broadcast can arrive before Application's async read.
                HarnessAlarm.reload(this)
                observeDelivery()
                HarnessAlarm.reload(this)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                retry = true
                Log.w(TAG, "Harness schedule wake failed")
            } finally {
                withCpu { if (isHeld) release() }
                HarnessAlarm.working(this, false, retry = retry)
            }
            if (!settings.keepResident || !scope.isActive) break
            // AlarmManager and explicit requests already deliver new starts.
            // Leave an idle resident service asleep until one of those events.
            if (retry) withTimeoutOrNull(5 * 60_000L) { wake.receive() } else wake.receive()
        } while (settings.keepResident && scope.isActive)
        stopSelf()
    }

    private fun withCpu(action: PowerManager.WakeLock.() -> Unit) {
        cpu?.let { lock ->
            synchronized(lock) { lock.action() }
        }
    }

    private suspend fun observeDelivery() {
        val expiresAt = SystemClock.elapsedRealtime() + SERVICE_LIMIT
        val seen = sessionPreferences("harness-delivery-notifications")
        val announced = HashSet<String>()
        HarnessSchedules(this).control { control ->
            var quiet = 0
            while (scope.isActive && SystemClock.elapsedRealtime() < expiresAt) {
                val tasks = loadSchedules(control)
                val incomplete = tasks.count { task ->
                    val receipt = task.receipt ?: return@count false
                    if (seen.getString(task.id, null) == receipt.message) return@count false
                    val conversation = resolveScheduledConversation(this@HarnessWakeService, task, control)
                    val outcome = control.scheduleOutcome(receipt.session, receipt.message)
                    val status = checkNotNull(outcome.field("status"))
                    if (status == "delivered") {
                        if (announced.add(receipt.message)) postResult(task, receipt, conversation, null, status)
                        return@count true
                    }
                    if (postResult(task, receipt, conversation, outcome.field("answer"), status)) {
                        seen.edit().putString(task.id, receipt.message).commit()
                    }
                    false
                }
                val due = tasks.any { it.executionActive || it.whenNext?.let { time -> time <= Instant.now() } == true }
                quiet = if (incomplete == 0 && !due) quiet + 1 else 0
                if (quiet >= 2) return@control
                delay(2_000)
            }
            retry = true
        }
    }

    private fun postResult(task: HarnessSchedule, receipt: HarnessSchedule.Receipt, conversation: String?, text: String?, status: String): Boolean {
        val title = when (status) {
            "delivered" -> R.string.harness_schedule_delivered
            "completed" -> R.string.harness_schedule_result_complete
            else -> R.string.harness_schedule_result_interrupted
        }
        if (conversation != null && status != "delivered") {
            val store = (application as DeckApp).conversations
            val runId = "harness-schedule-${receipt.message}"
            synchronized(store) {
                if (store.turns(conversation).none { it.runId == runId }) {
                    val answer = text?.takeIf(String::isNotBlank) ?: getString(title)
                    store.append(conversation, Turn(task.title, answer,
                        if (status == "completed") "succeeded" else "failed", runId = runId))
                }
            }
        }
        val manager = getSystemService(NotificationManager::class.java)
        // Conversation results stay available when system notifications are disabled.
        if (!manager.areNotificationsEnabled()) return true
        val key = "harness-schedule:${receipt.message}"
        val open = openActivity(key, conversation)
        val body = text?.takeIf { it.isNotBlank() }?.take(360) ?: task.title
        return runCatching {
            manager.notify(key, RESULT_NOTIFICATION, Notification.Builder(this, TaskService.CHANNEL_RESULT)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(title)).setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
                .applyScheduledQuietHours(this).build())
        }.isSuccess
    }

    private fun openActivity(key: String, conversation: String?): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setData(android.net.Uri.Builder().scheme("deck-harness").authority("notification").appendPath(key).build())
        if (conversation != null) intent.putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, conversation)
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun statusNotification(): Notification = Notification.Builder(this, TaskService.CHANNEL_RESULT)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.harness_schedule_title))
        .setContentText(getString(
            if (HarnessSettings(this).keepResident) R.string.harness_schedule_resident_active
            else R.string.harness_schedule_background,
        ))
        .setOnlyAlertOnce(true).setOngoing(true)
        .setContentIntent(openActivity("harness-schedule-running", null))
        .applyScheduledQuietHours(this).build()

    override fun onDestroy() {
        scope.cancel()
        withCpu { if (isHeld) release() }
        HarnessAlarm.working(this, false, retry = retry)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "HarnessWake"
        private const val WORK_NOTIFICATION = 0x445349
        private const val RESULT_NOTIFICATION = 0x44534a
        private const val SERVICE_LIMIT = 20 * 60_000L

        fun restoreResident(context: Context) {
            if (HarnessSettings(context).keepResident && !FeatureFlags.get(context).quitRequested()) {
                start(context)
            }
        }

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, HarnessWakeService::class.java)) }
                .onFailure { Log.w(TAG, "Android declined the Harness schedule foreground service") }
        }
    }
}
