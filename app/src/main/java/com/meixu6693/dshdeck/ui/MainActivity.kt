package com.meixu6693.dshdeck.ui

import android.content.Context
import android.content.Intent
import com.meixu6693.dshdeck.remote.RemoteActivity
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.setup.ui.ChannelSetupScreen
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor
import com.meixu6693.dshdeck.webshell.WebShellActivity
import com.meixu6693.dshdeck.webshell.DeckRecovery

/**
 * 首次启动由通道选择页准备运行环境，此后按上次选择进入本机 WebShell 或远程连接。
 * 分享和「用其他应用打开」不经过这里,走 share/ShareEntryActivity(半透明中转):
 * 用户只会看到 WebShell 那一次滑入,不会先看到 MainActivity 的窗口再叠一次动画。
 */
class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // 用户重新打开 Deck：撤掉「完全退出」标记，否则后台的 web-phone 运行会被静默跳过。
        com.meixu6693.dshdeck.DeckQuit.resume(this)
        enter()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A launcher tap clears activities above the singleTask chooser. Honor
        // the location selected since its creation without resetting downloads.
        if (intent.action == Intent.ACTION_MAIN) {
            com.meixu6693.dshdeck.DeckQuit.resume(this)
            if (RemoteActivity.preferred(this)) enterRemote()
        }
    }

    private fun enterRemote() {
        startActivity(Intent(this, RemoteActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun enter() {
        val local = intent.action == RemoteActivity.ACTION_LOCAL
        if (!local && intent.action == Intent.ACTION_MAIN && RemoteActivity.preferred(this)) {
            enterRemote()
            return
        }
        if (ChannelSetup(this).completed) {
            enterWebShell()
            return
        }
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            DeckTheme(dark = dark, reduceMotion = animationsOff(this@MainActivity)) {
                ChannelSetupScreen(onEnter = ::enterWebShell, onRemote = {
                    // Keep the chooser and its scroll position while the user signs in.
                    startActivity(Intent(this@MainActivity, RemoteActivity::class.java)
                        .putExtra(RemoteActivity.FROM_SETUP, true))
                }, returnToRemote = local)
            }
        }
    }

    private fun enterWebShell() {
        RemoteActivity.rememberMode(this, remote = false)
        DeckRecovery.local(this)
        Log.i(TAG, "entering WebShell")
        startActivity(WebShellActivity.intent(this))
        finish()
    }

    companion object {
        /** 旧通知/胶囊/任务仍会带上这些 extra;启动入口不再看它们,留着只为 intent 兼容。 */
        const val EXTRA_OPEN_CONVERSATION = "open_conversation"
        const val EXTRA_OPEN_CALLS = "open_calls"
        const val EXTRA_CALL_HISTORY_ID = "call_history_id"
        const val EXTRA_OPEN_TEACH = "open_teach"
        const val EXTRA_TEACH_GOAL = "teach_goal"
        const val EXTRA_OPEN_VOICE_CALL = "open_voice_call"
        private const val TAG = "DeckMain"
    }
}
