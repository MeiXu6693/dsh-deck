package com.meixu6693.dshdeck.share

import com.meixu6693.dshdeck.cap.sandbox.sessionPreferences
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.webshell.WebShellActivity
import org.json.JSONArray

/** Stay over the sender until the user has reviewed the local copy. */
class ShareEntryActivity : ComponentActivity() {
    private val review by viewModels<Review>()

    internal val reviewBatch get() = review.batch

    class Review : androidx.lifecycle.ViewModel() {
        internal var batch by mutableStateOf<ShareInbox.Batch?>(null)
        internal var started = false
        private var closed = false

        internal fun ready(value: ShareInbox.Batch) {
            if (closed) ShareIntake.discard(value) else batch = value
        }

        override fun onCleared() {
            closed = true
            batch?.takeUnless { it.confirmed }?.let(ShareIntake::discard)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (!review.started) {
            review.started = true
            if (intent.action == SCREENSHOT) {
                val value = intent.getStringExtra(TOKEN)?.let(ShareIntake::review)
                if (value == null) return fail()
                review.ready(value)
            } else if (!ShareIntake.consume(this, intent, review::ready)) return fail()
        }
        val targets = sessionPreferences(PREFS).getString(RECENT, null)
            ?.let { runCatching { targets(JSONArray(it)) }.getOrNull() }.orEmpty()
        setContent {
            DeckTheme {
                ShareDialog(reviewBatch, targets, { finish() }) { batch, id ->
                    if (!batch.confirmed && !isFinishing) {
                        val destination = if (ChannelSetup(this).completed) WebShellActivity.intent(this)
                            else Intent(this, MainActivity::class.java)
                        try {
                            startActivity(destination)
                        } catch (_: RuntimeException) {
                            fail()
                            return@ShareDialog
                        }
                        ShareIntake.confirm(batch, id)
                        finish()
                    }
                }
            }
        }
    }

    private fun fail() {
        Toast.makeText(this, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        private const val SCREENSHOT = "com.meixu6693.dshdeck.REVIEW_SCREENSHOT"
        private const val TOKEN = "token"
        // Old unsplit labels could come from either runtime. Refill from the active page.
        private const val PREFS = "share-targets-v2"
        private const val RECENT = "recent"

        internal fun screenshot(context: Context, token: String) =
            Intent(context, ShareEntryActivity::class.java).setAction(SCREENSHOT)
                .putExtra(TOKEN, token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // Only the authenticated WebShell can populate this short list. The plugin
        // checks membership again before touching a draft, including after a cold start.
        internal fun rememberTargets(context: Context, rows: JSONArray) {
            if (rows.length() > 5 || targets(rows).size != rows.length()) return
            context.sessionPreferences(PREFS).edit()
                .putString(RECENT, rows.toString()).apply()
        }

        private fun targets(rows: JSONArray) = buildMap {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.opt("id") as? String ?: continue
                val label = row.opt("label") as? String ?: continue
                if (id.length in 1..512 && id != "new" && label.length in 1..128) put(id, label)
            }
        }
    }
}
