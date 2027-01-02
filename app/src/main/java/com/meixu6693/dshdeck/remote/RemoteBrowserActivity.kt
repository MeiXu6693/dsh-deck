package com.meixu6693.dshdeck.remote

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.webshell.BrowserEngine
import com.meixu6693.dshdeck.webshell.DshPage
import com.meixu6693.dshdeck.webshell.EdgeGestureHost
import com.meixu6693.dshdeck.webshell.WebEntry
import com.meixu6693.dshdeck.webshell.WebViewProblemDialog
import kotlin.system.exitProcess
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Foreground-only fallback. One process and one WebView per visit.
 * No local server, phone, file picker, plugin bridge or background renderer. */
class RemoteBrowserActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val lost = IBinder.DeathRecipient { main.post { finish() } }
    private var broker: Messenger? = null
    private var view: DshPage? = null
    private var site: OfficialDsh? = null
    private var deadline: Job? = null
    private var owner = false
    private var problem = "cancel"
    private var ready = false
    private val endpoint = Messenger(Handler(Looper.getMainLooper()) { command ->
        if (!isFinishing && !isDestroyed && command.sendingUid == Process.myUid()) {
            when (command.what) {
                RemoteBrowserSession.STOP -> finish()
                RemoteBrowserSession.OPEN -> if (view == null) {
                    runCatching { open(command.data) }.onFailure { fail("profile") }
                }
            }
        }
        true
    })

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Application.getProcessName() != packageName + RemoteBrowserSession.PROCESS || claimed) {
            finish()
            return
        }
        claimed = true
        owner = true
        broker = IntentCompat.getParcelableExtra(intent, RemoteBrowserSession.BROKER, Messenger::class.java)
        if (savedInstanceState != null || broker == null) {
            finish()
            return
        }
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(FrameLayout(this).apply {
            addView(ProgressBar(context), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        })
        onBackPressedDispatcher.addCallback(this) {
            val current = view
            if (ready && current?.canGoBack() == true) current.goBack() else finish()
        }
        if (runCatching { broker?.binder?.linkToDeath(lost, 0) }.isFailure) {
            fail("profile")
            return
        }
        timeout(15_000)
        send(RemoteBrowserSession.HELLO)
    }

    private fun send(event: Int) {
        runCatching {
            broker?.send(Message.obtain(null, event).apply {
                replyTo = endpoint
                if (event == RemoteBrowserSession.DONE) data = Bundle().apply { putString("problem", problem) }
            })
        }.onFailure { if (!isFinishing) finish() }
    }

    private fun timeout(ms: Long) {
        deadline?.cancel()
        deadline = lifecycleScope.launch {
            delay(ms)
            fail("network")
        }
    }

    private fun fail(reason: String) {
        if (isFinishing || isDestroyed) return
        problem = reason
        finish()
    }

    private fun open(data: Bundle) {
        val url = requireNotNull(data.getString("url"))
        val official = data.getString("site")?.let {
            OfficialDsh(OfficialAddress(it, url), "", fresh = true, dev = false, keepHost = null, browserOnly = true)
        }
        // Wait for the same-UID broker. Never fall back to a shared directory
        // if this provider initialized WebView before we could isolate it.
        val suffix = RemoteBrowserProfiles.checked(requireNotNull(data.getString("directory")), official != null)
        BrowserEngine.directory(suffix)
        site = official
        val page = DshPage(this)
        view = page
        page.isSaveFromParentEnabled = false
        RemoteNavigation.configure(page)
        val host = EdgeGestureHost(this)
        host.setGesturesEnabled(false)
        host.addView(page, ViewGroup.LayoutParams(-1, -1))
        setContentView(host)
        host.shellInsets.observe {}
        val navigation = RemoteNavigation(url, official, lifecycleScope,
            if (official == null) WebEntry.RemoteWindow else WebEntry.DirectWindow,
            active = { !isFinishing && !isDestroyed && view === page },
            started = {
                host.shellInsets.reset()
                if (official != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            },
            login = {
                official?.needsLogin()
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            },
            committed = {
                deadline?.cancel()
                window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                host.shellInsets.committed(page)
                if (!ready) {
                    ready = true
                    page.clearHistory()
                    page.requestFocus()
                    send(RemoteBrowserSession.READY)
                }
            },
            fail = { fail(official?.problem ?: "network") })
        val startup = navigation.startup
        page.webChromeClient = startup.chromeClient()
        // Keep the normal path in this process free of Compose until a problem actually occurs.
        lifecycleScope.launch {
            startup.problem.first { it != null }
            if (isFinishing || isDestroyed) return@launch
            host.addView(ComposeView(this@RemoteBrowserActivity).apply {
                setContent {
                    startup.problem.collectAsState().value?.let { issue ->
                        DeckTheme {
                            WebViewProblemDialog(issue, dismiss = { startup.dismiss(issue) },
                                retry = { startup.retryPage(page, issue) })
                        }
                    }
                }
            }, ViewGroup.LayoutParams(-2, -2))
        }
        timeout(if (official == null) 180_000L else 900_000L)
        navigation.open(page, data.getString("grant").orEmpty(), data.getLong("expiresAt"),
            data.getString("ticket").orEmpty(), data.getString("token").orEmpty())
        data.clear()
    }

    override fun onDestroy() {
        if (!owner) {
            super.onDestroy()
            return
        }
        deadline?.cancel()
        site?.destroy()
        view?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        view = null
        send(RemoteBrowserSession.DONE)
        runCatching { broker?.binder?.unlinkToDeath(lost, 0) }
        broker = null
        super.onDestroy()
        // A data directory cannot be changed after WebView initialization.
        // Only this private process may exit, after the Activity has been torn down.
        main.post { exitProcess(0) }
    }

    companion object {
        private var claimed = false
    }
}
