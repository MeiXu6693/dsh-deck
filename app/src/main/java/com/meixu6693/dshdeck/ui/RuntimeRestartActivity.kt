package com.meixu6693.dshdeck.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.widget.ProgressBar
import android.widget.FrameLayout
import android.view.Gravity
import com.meixu6693.dshdeck.DeckQuit
import com.meixu6693.dshdeck.R

/** A foreground handoff. The next host may start only after the old process and its native singletons exit. */
class RuntimeRestartActivity : Activity() {
    private val reopen = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (intent.extras?.getBinder(OWNER)?.isBinderAlive == true) {
                window.decorView.postDelayed(this, 100)
                return
            }
            startActivity(Intent(this@RuntimeRestartActivity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val progress = ProgressBar(this).apply { contentDescription = getString(R.string.runtime_restarting) }
        setContentView(progress, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    override fun onResume() {
        super.onResume()
        window.decorView.post(reopen)
    }

    override fun onPause() {
        window.decorView.removeCallbacks(reopen)
        super.onPause()
    }

    internal companion object {
        private const val OWNER = "owner"
        fun start(context: Context) {
            context.startActivity(Intent(context, RuntimeRestartActivity::class.java)
                .putExtras(Bundle().apply { putBinder(OWNER, Binder()) })
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            DeckQuit.quit(context.applicationContext)
        }
    }
}
