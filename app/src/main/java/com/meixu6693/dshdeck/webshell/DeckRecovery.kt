package com.meixu6693.dshdeck.webshell

import android.content.Context
import com.meixu6693.dshdeck.remote.RemoteActivity
import com.meixu6693.dshdeck.remote.RemoteConnection
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.setup.ui.ChannelSetup

/** All entry points run on the main thread. Background work starts only after
 * Android has accepted our foreground service. A rejected start is not polled. */
internal object DeckRecovery {
    private fun prefs(context: Context) = context.getSharedPreferences("deck-entry", Context.MODE_PRIVATE)
    private var requested = false

    fun request(context: Context) {
        if (requested || WebShellKeepAliveService.hosting || !eligible(context)) return
        requested = WebShellKeepAliveService.start(context)
    }

    fun eligible(context: Context): Boolean {
        if ((context.applicationContext as? com.meixu6693.dshdeck.DeckApp)?.foreground?.entered?.value != true) return false
        if (FeatureFlags.get(context).quitRequested()) return false
        if (RemoteActivity.preferred(context)) return prefs(context).getBoolean("restoreRemote", false)
        return prefs(context).getBoolean("restoreLocal", false) && ChannelSetup(context).completed
    }

    fun serviceCreated() {
        requested = false
    }

    fun serviceReady(context: Context) {
        if (!eligible(context)) return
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
