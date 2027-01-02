package com.meixu6693.dshdeck.remote

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.components.ActionSheet
import com.meixu6693.dshdeck.ui.components.SheetAction
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import androidx.compose.ui.viewinterop.AndroidView
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.webshell.DshPage
import com.meixu6693.dshdeck.webshell.WebEntry
import com.meixu6693.dshdeck.webshell.WebShellKeepAliveService
import com.meixu6693.dshdeck.webshell.WebViewProblem
import com.meixu6693.dshdeck.webshell.WebViewProblemDialog
import com.meixu6693.dshdeck.settings.NotificationPermission
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.meixu6693.dshdeck.setup.ui.ChannelSetup

/** Owns the window and Android activity results. The transport outlives this window. */
class RemoteActivity : ComponentActivity() {
    private var client: RemoteConnection? = null
    private var preview by mutableStateOf<Bitmap?>(null)

    internal fun previewRecovery(view: DshPage) {
        preview = recoveryFrame(window, view)
    }

    internal fun clearRecovery() { preview = null }

    internal val files = RemoteFiles(this)
    internal val devicePanel = com.meixu6693.dshdeck.webshell.DeckDevicePanel(this, remote = true)
    internal fun activeWeb(page: RemoteDshWeb) = client?.let { it.ui === this && it.activeWeb(page) } == true
    internal fun toast(text: String) { client?.toast(text) }
    internal fun label(name: String) = client?.label(name).orEmpty()
    private val devicePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        client?.page?.deviceSettings?.refresh()
    }
    internal fun requestDevicePermission(name: String) = devicePermission.launch(name)
    private val requestNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) WebShellKeepAliveService.refreshNotification(this)
    }

    internal fun askNotification() {
        val prefs = getSharedPreferences("deck-entry", MODE_PRIVATE)
        if (NotificationPermission.canRequest(this) && !prefs.getBoolean("askedNotifications", false) &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            prefs.edit().putBoolean("askedNotifications", true).apply()
            requestNotification.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val connection = try {
            RemoteConnection.obtain(this, if (savedInstanceState == null) intent else Intent())
        } catch (_: Exception) {
            return controllerUnavailable(WebViewProblem(WebEntry.Controller, WebViewProblem.Stage.Initialization))
        } catch (_: LinkageError) {
            return controllerUnavailable(WebViewProblem(WebEntry.Controller, WebViewProblem.Stage.Initialization))
        }
        client = connection
        connection.attach(this)
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION) {
            intent.action = null
            connection.requestLocation(this)
        }
        // AndroidX receives ON_RESUME after Activity.onPostResume on API 29+.
        // Consume notification requests only when the sheet can actually open.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                connection.resume(this@RemoteActivity)
            }
        })
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) {
                // Keep enableEdgeToEdge's automatic three-button contrast and transparent gesture bar.
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            with(connection) {
                DeckTheme(dark = dark, reduceMotion = animationsOff(this@RemoteActivity)) {
                    val screen = setup
                    val current = page
                    val frame = preview
                    // One window per outage, even if a retry is waiting for
                    // connectivity indefinitely or the next handshake stalls.
                    if (frame != null) LaunchedEffect(frame) {
                        delay(12_000L)
                        clearRecovery()
                    }
                    Box(Modifier.fillMaxSize()) {
                        // Prefer the private-display host so background throttling cannot stop
                        // the client's polling and retries. The Activity copy is only a fallback.
                        val fallback = web
                        if (!controllerHosted && fallback != null) AndroidView(factory = { fallback }, modifier = Modifier.size(1.dp), update = {
                            it.alpha = 0f
                            it.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        })
                        if (current != null && connection.ui === this@RemoteActivity) key(current) {
                            val density = LocalDensity.current
                            val direction = LocalLayoutDirection.current
                            val safe = WindowInsets.safeDrawing
                            val ime = WindowInsets.ime
                            val status = WindowInsets.statusBars
                            @OptIn(ExperimentalLayoutApi::class)
                            val keyboardVisible = WindowInsets.isImeVisible
                            AndroidView(factory = { current.host }, modifier = Modifier.fillMaxSize()) { host ->
                                host.importantForAccessibility = if (screen?.kind == "retry")
                                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                host.descendantFocusability = if (screen?.kind == "retry")
                                    ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_BEFORE_DESCENDANTS
                                host.setGesturesEnabled(!keyboardVisible)
                                host.shellInsets.darkIcons = !dark
                                host.shellInsets.update(
                                    Insets.of(
                                        safe.getLeft(density, direction), safe.getTop(density),
                                        safe.getRight(density, direction), safe.getBottom(density),
                                    ),
                                    ime.getBottom(density),
                                    status.getTop(density),
                                )
                            }
                        }
                        if (frame != null && screen?.kind == "retry") {
                            RemoteRecovery(frame, this@RemoteActivity::clearRecovery)
                        } else if (screen != null) RemoteSetupScreen(screen, window, this@RemoteActivity::openBrowser,
                            retryAction = { action("recovery", it) }) {
                            if (screen.kind == "openingWeb" && current?.official != null) current.cancelLogin()
                            else local(skipped = true)
                        }
                        prompt?.let { key(it) { PromptSheet(it) } }
                        // Older providers open the DSH page in a private process. Prompt in
                        // the primary window so "continue" and the installer have one owner.
                        if (screen != null && prompt == null && !settingsOpen) {
                            com.meixu6693.dshdeck.webshell.CompatibilityPrompt()
                        }
                        if (screen == null && current != null) {
                            val issue = key(current) { current.startup.problem.collectAsState().value }
                            if (issue == null && prompt == null && !settingsOpen && guide == null) {
                                com.meixu6693.dshdeck.webshell.CompatibilityPrompt()
                            }
                            if (issue != null && this@RemoteActivity.activeWeb(current) && prompt == null && !settingsOpen) {
                                WebViewProblemDialog(issue, dismiss = { current.startup.dismiss(issue) }, retry = {
                                    if (this@RemoteActivity.activeWeb(current) && foreground) {
                                        current.startup.retryPage(current.view, issue)
                                    }
                                })
                            } else guide?.let { step ->
                                PluginGuide(step, { guide = null }) { command ->
                                    guide = null
                                    action(command)
                                }
                            }
                            BackHandler {
                                if (current.official?.waiting == true) {
                                    if (current.ready.isCompleted) action("disconnect") else current.cancelLogin()
                                } else current.back { if (current === page) settingsOpen = true }
                            }
                            val handoff = WebPhoneTurns.awaitingHandoff.collectAsState().value
                            if (settingsOpen) ActionSheet(getString(R.string.remote_deck_settings), buildList {
                                add(SheetAction(getString(R.string.remote_switch_place, current.name), DeckIcons.Screens) {
                                    action("location")
                                })
                                if (handoff != null && ownsHandoff(current, handoff.session, handoff.callId)) {
                                    add(SheetAction(getString(R.string.remote_handoff), DeckIcons.Link) {
                                        if (WebPhoneTurns.awaitingHandoff.value == handoff)
                                            current.showHandoff(handoff.session.substringAfter('.'), handoff.callId)
                                    })
                                }
                                add(SheetAction(getString(R.string.remote_disconnect), DeckIcons.Power, destructive = true) {
                                    action("disconnect")
                                })
                            }, onDismiss = { settingsOpen = false })
                        }
                    }
                }
            }
        }
    }

    internal fun controllerUnavailable(issue: WebViewProblem) {
        if (isFinishing || isDestroyed) return
        setContent {
            DeckTheme {
                WebViewProblemDialog(issue, dismiss = { finish() }, retry = { recreate() },
                    local = { returnLocal(false) })
            }
        }
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) client?.page?.userInput()
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) client?.page?.userInput()
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION) client?.requestLocation(this)
    }

    override fun onStart() {
        super.onStart()
        client?.windowVisible(this, true)
    }

    override fun onStop() {
        client?.windowVisible(this, false)
        super.onStop()
    }

    override fun onPause() {
        clearRecovery()
        client?.takeIf { it.ui === this }?.prompt?.dismiss()
        super.onPause()
    }

    override fun onDestroy() {
        client?.detach(this)
        client = null
        super.onDestroy()
    }

    private fun openBrowser(value: String) {
        val url = Uri.parse(value)
        if (url.scheme != "https" || url.authority != RemoteNetwork.HOST) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, R.string.remote_no_browser, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    internal fun returnLocal(skipped: Boolean) {
        rememberMode(this, false)
        if (!isTaskRoot && intent.getBooleanExtra(FROM_SETUP, false) && !ChannelSetup(this).completed) {
            finish()
            return
        }
        if (isTaskRoot || !intent.getBooleanExtra(FROM_LOCAL, false) || !ChannelSetup(this).completed) {
            startActivity(Intent(this, MainActivity::class.java).apply { if (!skipped) action = ACTION_LOCAL })
        }
        finish()
    }

    companion object {
        internal const val TARGET = "selected_remote"
        internal const val MANAGE = "manage_remote"
        internal const val FROM_SETUP = "from_setup"
        internal const val FROM_LOCAL = "from_local"
        const val ACTION_LOCAL = "com.meixu6693.dshdeck.LOCAL"
        internal fun chooseFromLocal(
            activity: ComponentActivity, fromNotification: Boolean = false, active: () -> Boolean,
        ) {
            activity.lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { RemoteStore(activity).load()?.let { JSONObject(it) } }.getOrNull()
                }
                if (!active() || !activity.lifecycle.withResumed { active() }) return@launch
                val hosts = savedHostRows(saved)
                val probe = RemoteHosts()
                val target = chooseLocation(activity, hosts, "local", probe, saved,
                    fromNotification = fromNotification) ?: return@launch
                if (!active() || target.optString("action") == "local") return@launch
                activity.startActivity(Intent(activity, RemoteActivity::class.java)
                    .putExtra(FROM_LOCAL, true).putExtra(MANAGE, target.toString())
                    .putExtra(TARGET, target.optString("id")))
            }
        }

        internal fun preferred(context: Context) =
            context.getSharedPreferences("deck-entry", MODE_PRIVATE).getBoolean("remote", false)
        internal fun rememberMode(context: Context, remote: Boolean) {
            context.getSharedPreferences("deck-entry", MODE_PRIVATE).edit().putBoolean("remote", remote)
                .apply { if (!remote) putBoolean("restoreRemote", false) }.apply()
        }
    }
}
