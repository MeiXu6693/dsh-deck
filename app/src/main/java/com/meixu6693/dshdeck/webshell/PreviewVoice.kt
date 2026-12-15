package com.meixu6693.dshdeck.webshell

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meixu6693.dshdeck.voice.PcmRecorder
import com.meixu6693.dshdeck.voice.Wav
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Android owns the microphone while the user holds the bubble. The mounted DSH
 * composer owns recognition settings, insertion position and the unsent draft. */
internal object PreviewVoice {
    private const val MAX_MS = 60_000
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var shell = WeakReference<WebShellActivity>(null)
    private class Capture(val session: String, val host: WebShellActivity) {
        val token = UUID.randomUUID().toString()
        val mic = PcmRecorder(maxMs = MAX_MS)
        fun send(action: String, chunk: String = "") = host.sendPreviewVoice(JSONObject()
            .put("type", "deck-preview-voice").put("action", action).put("id", token)
            .put("session", session).put("chunk", chunk))
    }
    var composer: String? = null
    private var current: Capture? = null
    var fromCapsule by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var label by mutableStateOf<String?>(null)
        private set

    fun attach(host: WebShellActivity) { shell = WeakReference(host) }

    fun detach(host: WebShellActivity) {
        if (current?.host === host) clear(null)
        if (shell.get() === host) {
            shell.clear()
            composer = null
        }
    }

    fun start(session: String? = composer, capsule: Boolean = false): Boolean {
        val host = shell.get()?.takeUnless { it.isDestroyed } ?: return false
        if (current != null) return false
        if (session == null) {
            Toast.makeText(host, "请先在 Deck 打开一个会话", Toast.LENGTH_SHORT).show()
            return false
        }
        if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(host, "请先在会话麦克风入口允许录音", Toast.LENGTH_SHORT).show()
            return false
        }
        val capture = Capture(session, host)
        if (!capture.send("begin")) {
            Toast.makeText(host, "会话尚未就绪", Toast.LENGTH_SHORT).show()
            return false
        }
        if (!runCatching { capture.mic.start() }.getOrDefault(false)) {
            capture.send("cancel")
            capture.mic.cancel()
            Toast.makeText(host, "系统未能开启麦克风，请检查是否正被占用", Toast.LENGTH_SHORT).show()
            return false
        }
        current = capture
        fromCapsule = capsule
        recording = true
        label = "松手转写"
        main.postDelayed(noComposer, 3_000)
        main.postDelayed(limit, MAX_MS.toLong())
        return true
    }

    private val noComposer = Runnable { clear("请打开对应会话，并确认输入框里有麦克风按钮") }
    private val limit = Runnable { finish() }
    private val expired = Runnable { clear("转写超时，请再试一次") }

    fun finish() {
        val capture = current ?: return
        if (!recording) return
        recording = false
        label = "正在转写…"
        main.removeCallbacks(limit)
        main.postDelayed(expired, 90_000)
        scope.launch {
            val encoded = withContext(Dispatchers.IO) {
                val pcm = capture.mic.stop()
                if (pcm.isEmpty() || capture.mic.silenced.value) null
                else Base64.encodeToString(Wav.encode(pcm), Base64.NO_WRAP)
            }
            if (current !== capture) return@launch
            if (encoded == null) { clear("没有录到声音，请检查麦克风"); return@launch }
            // Keep each WebView IPC message below the Android Binder transaction limit.
            for (chunk in encoded.chunked(48 * 1024)) {
                if (!capture.send("audio", chunk)) { clear("会话已关闭"); return@launch }
            }
            if (!capture.send("finish")) clear("会话已关闭")
        }
    }

    fun reply(host: WebShellActivity, raw: String) {
        val capture = current ?: return
        val reply = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (capture.host !== host || capture.token != reply.optString("id")) return
        main.removeCallbacks(noComposer)
        when (reply.optString("status")) {
            "ready" -> Unit
            "done" -> clear("已加入会话草稿")
            "conflict" -> clear("输入位置已变，请回到原会话点「插入文字」")
            "empty" -> clear("未识别到语音")
            else -> clear("会话语音暂不可用，请检查语音设置")
        }
    }

    fun cancelRecording() { if (recording) clear(null) }

    private fun clear(message: String?) {
        val capture = current ?: return
        current = null
        fromCapsule = false
        recording = false
        label = null
        main.removeCallbacks(noComposer)
        main.removeCallbacks(limit)
        main.removeCallbacks(expired)
        capture.send("cancel")
        capture.mic.cancel()
        if (message != null) Toast.makeText(capture.host, message, Toast.LENGTH_SHORT).show()
    }
}
