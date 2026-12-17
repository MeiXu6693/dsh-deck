package com.meixu6693.dshdeck.webshell

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 只在 debug 构建里存在的 WebShell 启动入口,方便在 emulator / 真机上直接试手势和桥。
 *
 * 不带 extra 启动时,自己起一个只绑 127.0.0.1 的最小 HTTP 服务,发一个测试页,
 * 然后用 [WebShellActivity.intent] 打开正式的 WebShellActivity。测试页里有:
 * - 横滑交给页面里的 dsh-deck-touch(本页没有该插件,应提示「内部导航插件未加载」并回退页面历史);
 * - 调原生桥打开系统设置的按钮;
 * - 文件选择、下载、外链、输入法、滚动与输入法下的手势禁用。
 *
 * 也可以 adb 传真实 endpoint:
 *   am start -n <包名>/.webshell.WebShellDebugActivity \
 *       --es com.meixu6693.dshdeck.webshell.EXTRA_ENDPOINT http://127.0.0.1:8787/
 */
class WebShellDebugActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("stopHost", false)) {
            WebShellHostKeeper.stop(applicationContext, CloseReason.Quit)
            val message = android.widget.TextView(this).apply {
                text = "Stopping DSH Web host…"
                setPadding(64, 128, 64, 64)
                textSize = 18f
            }
            setContentView(message)
            // Keep the process in the foreground long enough for the host-home writeback to finish.
            window.decorView.postDelayed({ finish() }, 12_000)
            return
        }
        val provided = intent.getStringExtra(WebShellActivity.EXTRA_ENDPOINT)
        val endpoint = if (!provided.isNullOrBlank()) {
            provided
        } else {
            val port = runCatching { DebugShellServer.start() }.getOrNull()
            if (port == null) {
                Toast.makeText(this, "本地测试页启动失败", Toast.LENGTH_LONG).show()
                finish()
                return
            }
            "http://127.0.0.1:" + port + "/"
        }
        startActivity(WebShellActivity.intent(this, endpoint))
        finish()
    }
}

/** 最小回环服务器:只绑 127.0.0.1,只发测试页和 demo.txt;进程结束一起消失(daemon 线程)。 */
private object DebugShellServer {

    private var server: ServerSocket? = null
    private var port = -1

    @Synchronized
    fun start(): Int {
        server?.let { return port }
        val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        server = socket
        port = socket.localPort
        thread(isDaemon = true, name = "deck-webshell-debug") {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (failure: Exception) {
                    break
                }
                runCatching { serve(client) }
            }
        }
        return port
    }

    private fun serve(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 3000
            val reader = socket.getInputStream().bufferedReader()
            val requestLine = reader.readLine().orEmpty()
            var header = reader.readLine()
            while (!header.isNullOrEmpty()) header = reader.readLine()
            val path = requestLine.split(" ").getOrNull(1) ?: "/"
            val status: String
            val contentType: String
            val body: ByteArray
            when {
                path.startsWith("/demo.txt") -> {
                    status = "200 OK"
                    contentType = "text/plain; charset=utf-8"
                    body = "Deck WebShell 下载测试文件\n".toByteArray(Charsets.UTF_8)
                }
                path.startsWith("/favicon.ico") -> {
                    status = "404 Not Found"
                    contentType = "image/x-icon"
                    body = ByteArray(0)
                }
                else -> {
                    status = "200 OK"
                    contentType = "text/html; charset=utf-8"
                    body = TEST_PAGE.toByteArray(Charsets.UTF_8)
                }
            }
            val headerText = "HTTP/1.1 " + status + "\r\nContent-Type: " + contentType +
                "\r\nContent-Length: " + body.size + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(headerText.toByteArray(Charsets.UTF_8))
                write(body)
                flush()
            }
        }
    }

    private val TEST_PAGE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>DeckShell 测试页</title>
<style>
  body { margin: 0; font-family: system-ui, -apple-system, "Noto Sans SC", sans-serif; background: #f7f7f8; color: #1c1c1e; }
  header { padding: 16px 16px 8px; }
  h1 { font-size: 20px; margin: 0 0 6px; }
  .hint { font-size: 13px; color: #5f6068; line-height: 1.6; margin: 0; }
  .card { margin: 12px 16px; padding: 14px; background: #fff; border-radius: 14px; }
  .row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
  button { font: inherit; font-size: 14px; padding: 10px 12px; border-radius: 10px; border: 1px solid rgba(0,0,0,.12); background: #fff; color: #1c1c1e; }
  button.primary { background: #0a7cff; border-color: #0a7cff; color: #fff; }
  input[type=text] { width: 100%; box-sizing: border-box; font: inherit; padding: 10px 12px; border-radius: 10px; border: 1px solid rgba(0,0,0,.16); }
  .scroll { margin: 12px 16px 24px; padding: 14px; background: #fff; border-radius: 14px; line-height: 2; }
  #status { font-size: 12px; color: #5f6068; margin-top: 10px; word-break: break-all; }
</style>
</head>
<body>
<header>
  <h1>WebShell 测试页</h1>
  <p class="hint">横滑会交给页面里的 dsh-deck-touch;本页没有该插件,应在顶部提示「内部导航插件未加载」并回退到页面历史。</p>
</header>
<section class="card">
  <div class="row">
    <button id="settings" class="primary">Deck 系统设置</button>
  </div>
  <div id="status">检测中…</div>
</section>
<section class="card">
  <p class="hint">文件选择、输入法、下载、外链:</p>
  <div class="row">
    <input type="file">
    <a href="/demo.txt">下载测试文件</a>
    <a href="https://example.com">外链（应走 Custom Tabs）</a>
  </div>
  <p style="margin: 12px 0 0"><input type="text" placeholder="点这里弹输入法：弹起时边缘手势应禁用"></p>
</section>
<section class="scroll">
  <p>滚动测试：从左边缘或右边缘开始上下拖动时，页面应该照常滚动，不会被当成边缘手势。</p>
  <p>第 2 行：横向位移没到 40dp 之前，竖向超过 28dp 就按滚动处理。</p>
  <p>第 3 行：横向滑动还要至少是竖向的 1.4 倍才算手势。</p>
  <p>第 4 行：手势成立时会有一声轻触感反馈。</p>
  <p>第 5 行：快捷面板打开时边缘手势会被关掉，先关面板再试。</p>
  <p>第 6 行：输入法弹起时边缘手势也会被关掉，这是预期的。</p>
  <p>第 7 行：全屏视频时同样关掉边缘手势，避免和播放器手势打架。</p>
  <p>第 8 行：返回键应当先关面板，再让网页后退，最后才退出 WebShell。</p>
</section>
<script>
  function report(text) {
    document.getElementById("status").textContent = text;
  }

  document.getElementById("settings").addEventListener("click", function () {
    if (window.DeckShellBridge && typeof window.DeckShellBridge.openSystemSettings === "function") {
      window.DeckShellBridge.openSystemSettings();
    }
  });

  window.addEventListener("load", function () {
    var bridge = (typeof window.DeckShellBridge === "object") ? "yes" : "no";
    report("native bridge=" + bridge + " · origin=" + location.origin);
  });
</script>
</body>
</html>
""".trimIndent()
}
