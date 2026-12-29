package com.meixu6693.dshdeck.remote

import android.content.Context
import android.webkit.WebView
import com.meixu6693.dshdeck.cap.web.HostMode
import com.meixu6693.dshdeck.cap.web.WebHost
import java.io.Closeable

/**
 * 远程会话的不可见 WebView 宿主。Activity 退到后台、窗口不再可见后，Chromium 仍会把页面当作可见，
 * 因而控制页的轮询/重试定时器和官方站点的同源请求可以继续运行。显示内容不参与用户界面。
 *
 * 生命周期跟进程中的 RemoteConnection 绑定；进程保活仍由 WebShellKeepAliveService 的前台通知负责。
 */
internal class RemoteKeepAliveHost(context: Context) : Closeable {
    private val host = WebHost(
        context.applicationContext, SIZE, SIZE, DENSITY, desktopFirst = false,
    )
    private val attached = linkedSetOf<WebView>()

    /** 私有显示实际可用；Detached 回退不能保证页面继续调度。 */
    val usable: Boolean get() = !host.closed && host.mode != HostMode.Detached

    /** 把 [view] 挂到同一块私有显示上；失败时调用方保留原来的 Activity 挂载路径。主线程调用。 */
    fun attach(view: WebView, preserveViewport: Boolean = false): Boolean {
        if (!usable) return false
        val pageWidth = view.width
        val pageHeight = view.height
        val added = runCatching {
            host.attachAuxiliary(view)
            // The display clips the page to one pixel. Keep the actual layout
            // stable so the conversation does not remount on every app switch.
            if (preserveViewport && pageWidth > 1 && pageHeight > 1) {
                view.layoutParams = view.layoutParams.apply {
                    width = pageWidth
                    height = pageHeight
                }
            }
        }.isSuccess
        if (!added || !usable) {
            runCatching { host.detach(view) }
            return false
        }
        attached += view
        return true
    }

    /** 只从保活显示上摘下，不销毁 WebView；销毁仍由原来的所有者负责。 */
    fun detach(view: WebView) {
        if (attached.remove(view)) runCatching { host.detach(view) }
    }

    override fun close() {
        for (view in attached.toList()) runCatching { host.detach(view) }
        attached.clear()
        runCatching { host.close() }
    }

    private companion object {
        // Only JavaScript runs here; there is no visual output. One pixel is the
        // smallest non-zero surface and keeps the virtual display/frame buffers minimal.
        const val SIZE = 1
        const val DENSITY = 160
    }
}
