package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.meixu6693.dshdeck.cap.phone.display.PipInput
import com.meixu6693.dshdeck.core.harness.UserTakeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 96dp 小窗拖动吸附角；点击变 220dp 大窗；大窗内第一次点才接管，点外回小窗并交还控制权。 */
object PhonePreviewOverlay {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var root: FrameLayout? = null
    private var image: ImageView? = null
    private var windowManager: WindowManager? = null
    @Volatile var suppressed = false
    private var expanded = false
    private var takingOver = false
    private var input: PipInput? = null
    private var lastBitmap: Bitmap? = null
    private var lastNeeds = false
    private var lastDone = false
    private var posX = 0
    private var posY = 0

    fun show(context: Context, bitmap: Bitmap, needsYou: Boolean, done: Boolean, pipInput: PipInput?) {
        if (suppressed || !Settings.canDrawOverlays(context)) return
        lastBitmap = bitmap; lastNeeds = needsYou; lastDone = done; input = pipInput
        main.post { render(context) }
    }

    fun hide() {
        android.util.Log.i("DeckPhonePreview", "overlay hide")
        main.post {
            takingOver = false; UserTakeover.end()
            root?.let { runCatching { windowManager?.removeView(it) } }
            root = null; image = null; windowManager = null; expanded = false
        }
    }

    private fun render(context: Context) {
        val bitmap = lastBitmap ?: return
        val wm = windowManager ?: (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { windowManager = it }
        val dm = context.resources.displayMetrics
        val density = dm.density
        val smallW = (96 * density).roundToInt()
        val smallH = (smallW * bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)).roundToInt()
        if (posX == 0 && posY == 0) { posX = dm.widthPixels - smallW - (16 * density).roundToInt(); posY = (48 * density).roundToInt() }
        val frameRoot = root ?: FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnTouchListener { _, event ->
                if (expanded && event.actionMasked == MotionEvent.ACTION_DOWN) { collapse(context); true } else false
            }
            wm.addView(this, params(smallW, smallH, posX, posY))
            root = this
        }
        val img = image ?: ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
            setOnTouchListener(imageTouch(context))
            frameRoot.addView(this, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            image = this
        }
        val ring = when { lastNeeds -> 0xFFFF9F0A.toInt(); lastDone -> 0; else -> 0xFF34C759.toInt() }
        val pad = (3 * density).roundToInt()
        img.setPadding(pad, pad, pad, pad)
        img.background = GradientDrawable().apply {
            cornerRadius = 18 * density; setColor(0xCC101010.toInt())
            if (ring != 0) setStroke((2 * density).roundToInt().coerceAtLeast(2), ring)
        }
        img.setImageBitmap(bitmap)
        img.alpha = if (lastDone) 0.85f else 1f
        if (expanded) {
            val bigW = (220 * density).roundToInt()
            val bigH = (bigW * bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)).roundToInt()
            val left = posX.coerceIn(0, (dm.widthPixels - bigW).coerceAtLeast(0))
            val top = posY.coerceIn(0, (dm.heightPixels - bigH).coerceAtLeast(0))
            img.layoutParams = FrameLayout.LayoutParams(bigW, bigH).apply { this.leftMargin = left; this.topMargin = top }
            wm.updateViewLayout(frameRoot, params(dm.widthPixels, dm.heightPixels, 0, 0))
        } else {
            img.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            wm.updateViewLayout(frameRoot, params(smallW, smallH, posX, posY))
        }
    }

    private fun expand(context: Context) {
        expanded = true; render(context)
    }

    private fun collapse(context: Context) {
        if (!expanded) return
        expanded = false; takingOver = false; UserTakeover.end(); render(context)
    }

    private fun imageTouch(context: Context) = object : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
        private var downAt = 0L; private var moved = false
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val density = context.resources.displayMetrics.density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY; startX = posX; startY = posY
                    downAt = System.currentTimeMillis(); moved = false; return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!expanded && hypot(event.rawX - downX, event.rawY - downY) > 8 * density) moved = true
                    if (!expanded && moved) {
                        posX = (startX + event.rawX - downX).roundToInt()
                        posY = (startY + event.rawY - downY).roundToInt()
                        move(context)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val held = System.currentTimeMillis() - downAt
                    if (held > 700 && !moved) { hide(); return true }
                    if (!expanded) {
                        if (moved) snap(context) else expand(context)
                        return true
                    }
                    if (!moved) {
                        if (!takingOver) {
                            takingOver = true; UserTakeover.begin()
                        } else if (input != null) {
                            val w = v.width.coerceAtLeast(1).toFloat(); val h = v.height.coerceAtLeast(1).toFloat()
                            scope.launch { runCatching { input?.tap(event.x / w, event.y / h) } }
                        }
                    } else if (input != null) {
                        val w = v.width.coerceAtLeast(1).toFloat(); val h = v.height.coerceAtLeast(1).toFloat()
                        val duration = (System.currentTimeMillis() - downAt).coerceAtLeast(40)
                        scope.launch { runCatching { input?.swipe(listOf(downX / w to downY / h, event.x / w to event.y / h), duration) } }
                    }
                    return true
                }
            }
            return false
        }
    }

    private fun move(context: Context) {
        val dm = context.resources.displayMetrics
        val w = (96 * dm.density).roundToInt()
        val h = lastBitmap?.let { (w * it.height.toFloat() / it.width.coerceAtLeast(1)).roundToInt() } ?: w
        root?.let { runCatching { windowManager?.updateViewLayout(it, params(w, h, posX, posY)) } }
    }

    private fun snap(context: Context) {
        val dm = context.resources.displayMetrics
        posX = if (posX + imageWidth(context) / 2 < dm.widthPixels / 2) (12 * dm.density).roundToInt() else dm.widthPixels - imageWidth(context) - (12 * dm.density).roundToInt()
        posY = if (posY + imageHeight(context) / 2 < dm.heightPixels / 2) (48 * dm.density).roundToInt() else dm.heightPixels - imageHeight(context) - (48 * dm.density).roundToInt()
        move(context)
    }

    private fun imageWidth(context: Context) = (96 * context.resources.displayMetrics.density).roundToInt()
    private fun imageHeight(context: Context): Int {
        val b = lastBitmap ?: return imageWidth(context)
        return (imageWidth(context) * b.height.toFloat() / b.width.coerceAtLeast(1)).roundToInt()
    }

    private fun params(width: Int, height: Int, x: Int, y: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            width, height,
            if (android.os.Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y }
    }
}
