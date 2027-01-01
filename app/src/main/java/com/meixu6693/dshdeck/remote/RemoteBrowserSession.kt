package com.meixu6693.dshdeck.remote

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** One private browser visit. The launch intent contains only a one-use IPC endpoint.
 * Login codes and grants are handed over in memory, never in saved Activity state. */
internal class RemoteBrowserSession(private val connected: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val attached = CompletableDeferred<Unit>()
    private val finished = CompletableDeferred<String>()
    private var payload: Bundle? = null
    private var child: Messenger? = null
    private var verified = false
    private var remember: (() -> Unit)? = null
    private val lost = IBinder.DeathRecipient { main.post { finish("profile") } }
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid == Process.myUid()) receive(message)
        true
    })

    private fun receive(message: Message) {
        val source = message.replyTo ?: return
        if (message.what == DONE && child == null && payload != null) {
            // Isolation failed before the browser could accept any data.
            finish("profile")
            return
        }
        if (message.what == HELLO) {
            val request = payload
            if (finished.isCompleted || request == null || child != null) {
                runCatching { source.send(Message.obtain(null, STOP)) }
                return
            }
            payload = null
            child = source
            runCatching {
                source.binder.linkToDeath(lost, 0)
                source.send(Message.obtain(null, OPEN).apply { data = request })
            }.onFailure { finish("profile") }
            attached.complete(Unit)
            return
        }
        if (finished.isCompleted || source.binder != child?.binder) return
        when (message.what) {
            READY -> if (!verified) {
                verified = true
                remember?.invoke()
                connected()
            }
            DONE -> finish(message.data.getString("problem") ?: "cancel")
        }
    }

    private fun finish(problem: String) {
        attached.complete(Unit)
        finished.complete(when {
            verified -> "closed"
            problem in setOf("profile", "cancel", "used", "denied", "certificate", "address") -> problem
            else -> "network"
        })
    }

    suspend fun open(activity: RemoteActivity, request: JSONObject, address: OfficialAddress?): String {
        val profiles = RemoteBrowserProfiles(activity.applicationContext)
        val directory = withContext(Dispatchers.IO) {
            profiles.prune()
            profiles.directory(address)
        }
        if (finished.isCompleted || activity.isFinishing ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return "cancel"
        if (address != null) remember = { profiles.verified(address, directory) }
        payload = Bundle().apply {
            putString("directory", directory)
            putString("url", request.getString("url"))
            if (address != null) {
                putString("site", address.id)
                putString("ticket", request.optString("ticket"))
                putString("token", request.optString("token"))
            } else {
                putString("grant", request.getString("browserGrant"))
                putLong("expiresAt", request.getLong("expiresAt"))
            }
        }
        try {
            activity.startActivity(Intent(activity, RemoteBrowserActivity::class.java).putExtra(BROKER, endpoint))
            if (withTimeoutOrNull(15_000) { attached.await() } == null) return "profile"
            return finished.await()
        } finally {
            close()
        }
    }

    fun close() {
        payload = null
        remember = null
        finish("cancel")
        child?.let {
            runCatching { it.send(Message.obtain(null, STOP)) }
            runCatching { it.binder.unlinkToDeath(lost, 0) }
        }
        child = null
    }

    companion object {
        const val PROCESS = ":remoteBrowser"
        const val BROKER = "deck.browser.session"
        const val HELLO = 1
        const val OPEN = 2
        const val READY = 3
        const val DONE = 4
        const val STOP = 5

        fun available(context: Context): Boolean = runCatching {
            val component = ComponentName(context, RemoteBrowserActivity::class.java)
            val info = context.packageManager.getActivityInfo(component, 0)
            info.enabled && !info.exported && info.processName == context.packageName + PROCESS
        }.getOrDefault(false)
    }
}
