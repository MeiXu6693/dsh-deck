package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.webshell.CloseReason
import com.meixu6693.dshdeck.webshell.WebShellHostKeeper
import java.io.IOException

/**
 * Stop all writers to the shared Appine store before a base store swap.
 * An active SDK task or a Web host that cannot stop aborts the switch so the
 * old store stays usable.
 */
internal suspend fun stopHarnessForStoreSwitch(context: Context) {
    val app = context.applicationContext
    val deck = app as? DeckApp
    if (deck != null && (deck.taskState.busy.value || deck.taskState.activeConversations.value.isNotEmpty())) {
        throw IOException("A Deck task is still running; the runtime store was not switched.")
    }
    if (!HarnessSdkSessionHost.get(app).stopIfIdle()) {
        throw IOException("A Harness task is still running; the runtime store was not switched.")
    }
    if (WebShellHostKeeper.isActive()) {
        WebShellHostKeeper.stopAndWait(app, CloseReason.Replace)
    }
}
