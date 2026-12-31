package com.meixu6693.dshdeck.webshell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.remote.RemoteActivity
import com.meixu6693.dshdeck.remote.RemoteConnection
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.setup.ui.ChannelSetup

/** All entry points run on the main thread. Background work starts only after
 * Android has accepted our foreground service. A rejected start is not polled. */
internal object DeckRecovery {
    private fun prefs(context: Context) = context.getSharedPreferences("deck-entry", Context.MODE_PRIVATE)
    private var requested = false

    // A binding alone is not a request to start DSH. Only recover a foreground
    // service interrupted during this boot, never an old location preference.
    private const val ACTIVE_BOOT = "hostActiveBoot"
    private fun boot(context: Context) =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    fun running(context: Context, active: Boolean) {
        val edit = prefs(context).edit()
        if (active) edit.putInt(ACTIVE_BOOT, boot(context)) else edit.remove(ACTIVE_BOOT)
        edit.apply()
    }

    fun request(context: Context) {
        if (requested || WebShellKeepAliveService.hosting || !eligible(context)) return
        requested = WebShellKeepAliveService.start(context)
    }

    fun eligible(context: Context): Boolean {
        if (!(context.applicationContext as DeckApp).foreground.entered.value) {
            val last = prefs(context).getInt(ACTIVE_BOOT, -1)
            if (last < 0 || last != boot(context) || !DeckPermissions.notificationsAllowed(context)) return false
        }
        if (FeatureFlags.get(context).quitRequested()) return false
        if (RemoteActivity.preferred(context)) return prefs(context).getBoolean("restoreRemote", false)
        return prefs(context).getBoolean("restoreLocal", false) && ChannelSetup(context).completed
    }

    fun serviceCreated() {
        requested = false
    }

    fun serviceReady(context: Context) {
        if (!eligible(context)) return
        (context.applicationContext as DeckApp).prepareForWork()
        if (RemoteActivity.preferred(context)) RemoteConnection.restore(context) else local(context)
    }

    fun local(context: Context) {
        if (FeatureFlags.get(context).quitRequested() || RemoteActivity.preferred(context)) return
        prefs(context).edit().putBoolean("restoreLocal", true).apply()
        // Reuse both an existing host and a pending start. Explicit failures
        // remain visible for the existing rescue UI.
        WebShellHostKeeper.startForEntry(context)
    }
}

/** The voice service lives in :assistant. Read all preferences in the main process. */
internal class AssistantReadyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DeckRecovery.request(context.applicationContext)
    }
}
