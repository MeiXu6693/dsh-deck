package com.meixu6693.dshdeck.remote

import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import java.io.Closeable

/**
 * 远程会话的不可见 WebView 宿主。Activity 退到后台、窗口不再可见后，Chromium 仍会把页面当作可见，
 * 因而控制页的轮询/重试定时器和官方站点的同源请求可以继续运行。显示内容不参与用户界面。
 *
 * 生命周期跟进程中的 RemoteConnection 绑定；进程保活仍由 WebShellKeepAliveService 的前台通知负责。
 */
internal class RemoteKeepAliveHost(context: Context) : Closeable {
    private val app = context.applicationContext
    private val reader: ImageReader
    private val display: VirtualDisplay
    private val container: FrameLayout
    private var presentation: Presentation? = null
    private var windowManager: WindowManager? = null
    private var closed = false

    init {
        checkMain()
        reader = ImageReader.newInstance(SIZE, SIZE, PixelFormat.RGBA_8888, 3)
        var created: VirtualDisplay? = null
        try {
            // Drain buffers without retaining or copying any page content.
            reader.setOnImageAvailableListener({ source ->
                if (!closed) runCatching { source.acquireLatestImage()?.close() }
            }, Handler(Looper.getMainLooper()))
            val manager = app.getSystemService(DisplayManager::class.java)
            created = manager.createVirtualDisplay("deck-web", SIZE, SIZE, DENSITY, reader.surface, 0)
                ?: error("Private display unavailable")
            display = created
            container = showPresentation(display.display) ?: addWindow(display.display)
                ?: error("Private display has no usable window")
        } catch (failure: Throwable) {
            closed = true
            runCatching { reader.setOnImageAvailableListener(null, null) }
            runCatching { created?.release() }
            runCatching { reader.close() }
            throw failure
        }
    }

    private fun showPresentation(display: Display): FrameLayout? {
        var p: Presentation? = null
        return try {
            p = Presentation(app, display)
            val c = FrameLayout(p.context)
            p.setContentView(c)
            p.show()
            presentation = p
            c
        } catch (e: Exception) {
            Log.w(TAG, "Presentation on private display failed, trying WindowManager", e)
            runCatching { p?.dismiss() }
            null
        }
    }

    private fun addWindow(display: Display): FrameLayout? {
        // Android 11 之前由调用方负责挂载。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            val wctx = app.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION, null)
            val wm = wctx.getSystemService(WindowManager::class.java)
            val c = FrameLayout(wctx)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION,
                0,
                PixelFormat.OPAQUE,
            )
            wm.addView(c, lp)
            windowManager = wm
            c
        } catch (e: Exception) {
            Log.w(TAG, "WindowManager on private display failed, falling back to activity", e)
            null
        }
    }

    /** 挂载失败时由调用方保留 Activity 挂载。切换窗口时维持会话页面的视口，避免重新布局。 */
    fun attach(view: WebView, preserveViewport: Boolean = false): Boolean {
        checkMain()
        if (closed) return false
        if (view.parent === container) return true
        val keepSize = preserveViewport && view.width > 1 && view.height > 1
        val size = if (keepSize) FrameLayout.LayoutParams(view.width, view.height)
        else FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        return runCatching {
            (view.parent as? ViewGroup)?.removeView(view)
            container.addView(view, size)
        }.onFailure { detach(view) }.isSuccess
    }

    /** 只从保活显示上摘下，不销毁 WebView。 */
    fun detach(view: WebView) {
        checkMain()
        if (view.parent === container) runCatching { container.removeView(view) }
    }

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        runCatching { reader.setOnImageAvailableListener(null, null) }
        runCatching { container.removeAllViews() }
        runCatching { presentation?.dismiss() }
        runCatching { windowManager?.removeViewImmediate(container) }
        runCatching { display.release() }
        runCatching { reader.close() }
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) {
        "RemoteKeepAliveHost must be used on the main thread"
    }

    private companion object {
        const val TAG = "DeckRemote"
        const val SIZE = 1
        const val DENSITY = 160
    }
}
