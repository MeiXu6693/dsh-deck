package com.meixu6693.dshdeck.debug

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Bundle
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.display.AgentDisplay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * 临时真机探针:不经过无障碍,用 Shizuku 助手截图与注入点击。
 * mode=virtual 用 Deck 虚拟屏 + ImageReader;mode=main 用主屏 screencap + injectTap(0)。
 * 只存在于 debug 构建;结果写到 files/probe/。
 */
class PhoneProbeActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.tencent.mm"
        val taps = intent.getStringExtra("taps").orEmpty()
        val settle = intent.getIntExtra("settle_ms", 6000)
        val width = intent.getIntExtra("width", 1080)
        val height = intent.getIntExtra("height", 2400)
        val dpi = intent.getIntExtra("dpi", 450)
        val mode = intent.getStringExtra("mode") ?: "virtual"
        val outDir = File(getExternalFilesDir(null), "probe").apply { mkdirs() }
        val log = StringBuilder()

        scope.launch {
            var display: AgentDisplay? = null
            try {
                val shell = PhoneServices.of(applicationContext).shellManager.readyHelper()
                if (shell == null) {
                    writeStatus(outDir, "error", "helper unavailable")
                    return@launch
                }
                log.appendLine("helper ok mode=$mode")
                val screen = if (mode == "main") 0 else {
                    val dm = getSystemService(DisplayManager::class.java)
                    display = AgentDisplay(shell, width, height, dpi, dm)
                    display.displayId
                }
                val useGesture = mode == "virtual-gesture"
                log.appendLine("display id=$screen")
                val find = intent.getStringExtra("find").orEmpty()
                if (mode == "main") {
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch == null) {
                        log.appendLine("no launch intent for $pkg")
                    } else {
                        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        runOnUiThread { startActivity(launch) }
                        log.appendLine("started $pkg")
                    }
                } else {
                    val started = shell.startAppInUser(screen, pkg, 0, false)
                    log.appendLine("start $pkg -> $started")
                }
                delay(settle.toLong())
                saveFrame(shell, display, screen, File(outDir, "shot-0.png"), log)
                if (mode == "virtual-node" && find.isNotBlank()) {
                    val service = com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility.instance.value
                    val clicked = if (service == null) {
                        log.appendLine("a11y service null")
                        false
                    } else {
                        clickNodeByText(service, screen, find, log)
                    }
                    log.appendLine("node click $find -> $clicked")
                    delay(2000)
                    saveFrame(shell, display, screen, File(outDir, "shot-1.png"), log)
                }
                var index = 1
                for (raw in taps.split("|").map { it.trim() }.filter { it.isNotEmpty() }) {
                    val parts = raw.split(",")
                    if (parts.size < 2) { log.appendLine("bad tap $raw"); continue }
                    val x = parts[0].trim().toIntOrNull() ?: continue
                    val y = parts[1].trim().toIntOrNull() ?: continue
                    val waitMs = parts.getOrNull(2)?.trim()?.toLongOrNull() ?: 1500L
                    val ok = if (useGesture) {
                        val service = com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility.instance.value
                        if (service == null) {
                            log.appendLine("a11y service null")
                            false
                        } else {
                            service.gesture(screen, android.graphics.Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 60)
                        }
                    } else {
                        shell.injectTap(screen, x, y)
                    }
                    log.appendLine("tap $x,$y -> $ok wait=$waitMs gesture=$useGesture")
                    delay(waitMs)
                    saveFrame(shell, display, screen, File(outDir, "shot-$index.png"), log)
                    index++
                }
                writeStatus(outDir, "ok", log.toString())
            } catch (t: Throwable) {
                log.appendLine("error ${t.javaClass.simpleName}: ${t.message}")
                writeStatus(outDir, "error", log.toString())
            } finally {
                runCatching { display?.release() }
                finish()
            }
        }
    }

    private fun clickNodeByText(
        service: com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility,
        displayId: Int,
        text: String,
        log: StringBuilder,
    ): Boolean {
        for (window in service.windowsOn(displayId)) {
            val root = window.root ?: continue
            val found = findNode(root, text) ?: continue
            var clickable: android.view.accessibility.AccessibilityNodeInfo? = found
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            val target = clickable ?: found
            val rect = android.graphics.Rect().also(target::getBoundsInScreen)
            log.appendLine("node text=${target.text ?: target.contentDescription} class=${target.className} bounds=$rect clickable=${target.isClickable}")
            return target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        }
        return false
    }

    private fun findNode(
        root: android.view.accessibility.AccessibilityNodeInfo,
        text: String,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val label = node.text?.toString() ?: node.contentDescription?.toString()
            if (label?.contains(text) == true) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun saveFrame(
        shell: com.meixu6693.dshdeck.shell.IDeckShell,
        display: AgentDisplay?,
        displayId: Int,
        file: File,
        log: StringBuilder,
    ) {
        var png = display?.latestFramePng()
        if (png == null) {
            repeat(3) { attempt ->
                png = runCatching { shell.screencapPng(displayId) }
                    .onFailure { log.appendLine("screencap error ${it.javaClass.simpleName}: ${it.message}") }
                    .getOrNull()
                if (png != null) return@repeat
                Thread.sleep(400)
            }
        }
        if (png == null) {
            log.appendLine("frame null ${file.name}")
            return
        }
        FileOutputStream(file).use { it.write(png) }
        log.appendLine("saved ${file.name} bytes=${png.size}")
    }

    private fun writeStatus(dir: File, state: String, text: String) {
        File(dir, "status.txt").writeText("$state\n$text")
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
