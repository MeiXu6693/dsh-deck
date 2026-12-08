package com.meixu6693.dshdeck.cap.phone.a11y

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.TextView
import com.meixu6693.dshdeck.R
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 透明遮罩方案:全屏透明无障碍浮层覆盖窗口亮度,并保持常亮。
 * 移除窗口后由系统或前台应用重新决定亮度。
 * 只在主线程加/拆窗口。
 */
internal class MinimumBrightnessWindow(private val service: ScreenAccessibility) {
    private var view: View? = null
    private val manager get() = service.getSystemService(WindowManager::class.java)

    private var hint: TextView? = null
    private val hideHint = Runnable { hint?.visibility = View.INVISIBLE }

    /** 加不上返回 false,调用方据此不接管音量键。 */
    fun show(): Boolean {
        if (view != null) return true
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val density = service.resources.displayMetrics.density
        fun dp(value: Int) = (density * value + 0.5f).toInt()
        val message = TextView(service).apply {
            setText(R.string.dark_screen_volume_hint)
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(dp(20), dp(12), dp(20), dp(12))
            background = GradientDrawable().apply {
                setColor(0xCC303030.toInt())
                cornerRadius = dp(12).toFloat()
            }
            visibility = View.INVISIBLE
        }
        val overlay = FrameLayout(service).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(message, FrameLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                message.visibility = View.VISIBLE
                message.removeCallbacks(hideHint)
                message.postDelayed(hideHint, 3_000L)
            }
        }
        @Suppress("DEPRECATION")
        overlay.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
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
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
        }
        return runCatching {
            manager.addView(overlay, params)
            hint = message
            view = overlay
            true
        }.getOrElse {
            Log.w(TAG, "minimum brightness overlay failed", it)
            false
        }
    }

    fun hide() {
        val current = view ?: return
        hint?.removeCallbacks(hideHint)
        hint = null
        view = null
        runCatching { manager.removeView(current) }
    }

    private companion object {
        const val TAG = "DeckDimScreen"
    }
}
