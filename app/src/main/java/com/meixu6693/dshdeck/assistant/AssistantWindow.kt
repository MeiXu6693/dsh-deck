package com.meixu6693.dshdeck.assistant

import android.app.KeyguardManager
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.graphics.Point
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession.AssistState
import android.view.Display
import android.view.View
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.settings.DeckPermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A single user-authorized, read-only observation. No screenshots or retained assist data. */
internal object AssistantWindow {
    const val REQUEST = "com.meixu6693.dshdeck.READ_ASSIST_WINDOW"
    const val TIMEOUT_MS = 3_000L
    @Volatile var contextAllowed = true
    private class Read {
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<AssistState?>()
    }
    private val pending = AtomicReference<Read?>()

    fun primaryUnlocked(context: Context): Boolean = runCatching {
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON
    }.getOrDefault(false)

    fun active(context: Context): Boolean = runCatching {
        DeckPermissions.assistantHeld(context) &&
            VoiceInteractionService.isActiveService(context, ComponentName(context, DeckAssistant::class.java)) &&
            primaryUnlocked(context)
    }.getOrDefault(false)

    fun readable(context: Context): Boolean = contextAllowed && active(context)
    fun accepts(id: String) = pending.get()?.id == id
    fun complete(id: String, state: AssistState?) {
        pending.get()?.takeIf { it.id == id }?.result?.complete(state)
    }

    data class Snapshot(val metadata: AndroidUseMetadata, val text: String, val truncated: Boolean)

    @Suppress("DEPRECATION")
    suspend fun read(
        context: Context, user: Int, generation: Long, windowOnly: Boolean,
        authorized: (String) -> Boolean,
    ): Snapshot? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val request = Read()
        if (!readable(app) || !pending.compareAndSet(null, request)) return@withContext null
        try {
            // The bound service is in :assistant. Only a nonce crosses the process boundary.
            app.sendBroadcast(Intent(REQUEST).setPackage(app.packageName).putExtra(REQUEST, request.id))
            val state = withTimeoutOrNull(TIMEOUT_MS) { request.result.await() } ?: return@withContext null
            if (!state.isFocused || state.count != 1 || !readable(app)) return@withContext null
            val data = state.assistData ?: return@withContext null
            val pkg = data.getString(Intent.EXTRA_ASSIST_PACKAGE) ?: return@withContext null
            if (pkg == app.packageName || !authorized(pkg)) return@withContext null
            val uid = data.getInt(Intent.EXTRA_ASSIST_UID, -1)
            if (uid < 0 || uid != app.packageManager.getPackageUid(pkg, 0)) return@withContext null
            val structure = state.assistStructure ?: return@withContext null
            if (structure.activityComponent?.packageName != pkg || structure.windowNodeCount != 1) return@withContext null
            val window = structure.getWindowNodeAt(0)
            if (window.displayId != Display.DEFAULT_DISPLAY || window.rootViewNode.isAssistBlocked) return@withContext null
            val display = app.getSystemService(DisplayManager::class.java).getDisplay(window.displayId) ?: return@withContext null
            val size = Point().also { display.getRealSize(it) }
            val rect = AndroidUseBounds(window.left, window.top, window.width, window.height)
            if (rect.x < 0 || rect.y < 0 || rect.width !in 1..(size.x - rect.x) ||
                rect.height !in 1..(size.y - rect.y)) return@withContext null
            val meta = AndroidUseMetadata(pkg, user, window.displayId, generation,
                "display:0:user:$user:window:${state.activityId.hashCode()}", size.x, size.y, rect, "main:0:gen:$generation")
            val text = StringBuilder()
            var nodes = 0
            var truncated = false
            fun visit(node: AssistStructure.ViewNode, depth: Int) {
                if (depth > 32 || ++nodes > 512 || text.length >= 12_000) { truncated = true; return }
                // Skip private/editable fields and their descendants, including password hints.
                if (node.visibility != View.VISIBLE || node.isAssistBlocked || node.inputType != 0 ||
                    node.autofillType != View.AUTOFILL_TYPE_NONE || node.className?.endsWith("EditText") == true) return
                val label = (node.text ?: node.contentDescription)?.take(256)?.toString()?.trim()
                if (!label.isNullOrBlank()) text.appendLine(label.replace(Regex("[\\r\\n]+"), " "))
                for (i in 0 until node.childCount) {
                    if (truncated) break
                    visit(node.getChildAt(i), depth + 1)
                }
            }
            if (!windowOnly) visit(window.rootViewNode, 0)
            if (!authorized(pkg) || !readable(app)) return@withContext null
            Snapshot(meta, text.toString(), truncated)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            null
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: RuntimeException) {
            null
        } finally {
            pending.compareAndSet(request, null)
        }
    }
}
