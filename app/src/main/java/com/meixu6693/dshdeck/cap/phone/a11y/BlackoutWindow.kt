package com.meixu6693.dshdeck.cap.phone.a11y

import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 没有真熄屏权限时的降级:一块全屏黑色无障碍浮层,带 FLAG_KEEP_SCREEN_ON,
 * 屏幕看起来是黑的、也不会因超时睡过去;任务仍照常操作虚拟屏。
 * 只在主线程加/拆窗口。
 */
internal class BlackoutWindow(private val service: ScreenAccessibility) {
    private var view: View? = null
    private val manager get() = service.getSystemService(WindowManager::class.java)

    fun isShowing(): Boolean = view != null

    /** 加不上返回 false,调用方据此不接管音量键。 */
    fun show(): Boolean {
        if (view != null) return true
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val black = View(service).apply { setBackgroundColor(Color.BLACK) }
        @Suppress("DEPRECATION")
        black.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        return runCatching {
            manager.addView(black, params)
            view = black
            true
        }.getOrElse {
            Log.w(TAG, "blackout overlay failed", it)
            false
        }
    }

    fun hide() {
        val current = view ?: return
        view = null
        runCatching { manager.removeView(current) }
    }

    private companion object {
        const val TAG = "DeckBlackout"
    }
}
