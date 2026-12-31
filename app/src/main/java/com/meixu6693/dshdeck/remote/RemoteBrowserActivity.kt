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
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.webshell.EdgeGestureHost
import java.nio.file.Files
import java.util.UUID
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Foreground-only fallback. One process, one WebView data directory, one visit.
 * No local server, phone, file picker, plugin bridge or background renderer. */
class RemoteBrowserActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val lost = IBinder.DeathRecipient { main.post { finish() } }
    private var broker: Messenger? = null
    private var view: WebView? = null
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
        if (!isolated || runCatching { broker?.binder?.linkToDeath(lost, 0) }.isFailure) {
            fail("profile")
            return
        }
        lifecycleScope.launch(Dispatchers.IO) { removeOldVisits() }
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
        site = official
        val page = WebView(this)
        view = page
        page.isSaveFromParentEnabled = false
        RemoteNavigation.configure(page)
        val host = EdgeGestureHost(this)
        host.setGesturesEnabled(false)
        host.addView(page, ViewGroup.LayoutParams(-1, -1))
        setContentView(host)
        host.shellInsets.observe {}
        val navigation = RemoteNavigation(url, official, lifecycleScope,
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
        private var isolated = false
        private val suffix = "deck_visit_" + UUID.randomUUID()

        internal fun isolate() {
            isolated = runCatching { WebView.setDataDirectorySuffix(suffix) }.isSuccess
        }

        // Only directories created with our private random suffix in previous
        // processes. Never follow links or touch the default or Janux profile.
        private val visit = Regex("deck_visit_[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")
    }

    private fun removeOldVisits() {
        for ((root, prefix) in listOf(dataDir to "app_webview_", cacheDir to "WebView_")) {
            for (dir in root.listFiles().orEmpty()) {
                if (!dir.name.startsWith(prefix)) continue
                val name = dir.name.removePrefix(prefix)
                if (name == suffix || !visit.matches(name)) continue
                runCatching {
                    Files.walk(dir.toPath()).use { files ->
                        files.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                    }
                }
            }
        }
    }
}
