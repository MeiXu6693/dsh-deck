package com.meixu6693.dshdeck.webshell

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.webkit.WebView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Shared by local and remote DSH. Keep native padding until the document accepts the safe area. */
internal class ShellInsets(private val host: EdgeGestureHost) {
    private var page: WebView? = null
    private var revision = 0
    private var safe = Insets.NONE
    private var receivedInsets = false
    private var ime = 0
    private var statusHeight = 0
    private var edgeToEdge = false
    private val protection = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, gradient(true))

    var darkIcons = true
        set(value) {
            if (field == value) return
            field = value
            protection.colors = gradient(value)
        }

    init {
        host.overlay.add(protection)
        host.addOnLayoutChangeListener { _, _, _, _, _, left, top, right, bottom ->
            sizeProtection()
            if (right == left || bottom == top) updatePage()
        }
    }

    // Cover the icon row, then fade to transparent before the toolbar controls.
    private fun gradient(darkIcons: Boolean): IntArray {
        val tint = if (darkIcons) 0x80ffffff.toInt() else 0x99000000.toInt()
        return intArrayOf(tint, tint, tint, tint and 0x00ffffff)
    }

    fun observe(imeChanged: (Boolean) -> Unit) {
        val safeTypes = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        val keyboard = WindowInsetsCompat.Type.ime()
        ViewCompat.setOnApplyWindowInsetsListener(host) { _, insets ->
            update(
                insets.getInsets(safeTypes or keyboard),
                insets.getInsets(keyboard).bottom,
                insets.getInsets(WindowInsetsCompat.Type.statusBars()).top,
            )
            imeChanged(insets.isVisible(keyboard))
            // Do not let WebView resize the visual viewport or supply a second CSS inset.
            // API 29 also passes the result to siblings (splash and notices).
            if (Build.VERSION.SDK_INT < 30) insets
            else WindowInsetsCompat.Builder(insets).setInsets(safeTypes or keyboard, Insets.NONE).build()
        }
        ViewCompat.requestApplyInsets(host)
    }

    // RemoteActivity receives the same insets from Compose, which consumes them before AndroidView.
    fun update(safeDrawing: Insets, keyboardBottom: Int, statusBarHeight: Int) {
        val old = contentInsets()
        safe = safeDrawing
        ime = keyboardBottom
        statusHeight = statusBarHeight
        layout()
        if (!receivedInsets || old != contentInsets()) {
            receivedInsets = true
            updatePage()
        }
    }

    fun reset() {
        revision++
        page = null
        edgeToEdge = false
        layout()
    }

    fun committed(view: WebView) {
        page = view
        updatePage()
    }

    // The IME still shrinks the actual WebView. Only reserve the remaining bottom inset in CSS.
    private fun contentInsets() =
        Insets.of(safe.left, safe.top, safe.right, (safe.bottom - ime).coerceAtLeast(0))

    private fun layout() {
        val native = if (edgeToEdge) Insets.NONE else safe
        host.setPadding(native.left, native.top, native.right, maxOf(native.bottom, ime))
        sizeProtection()
    }

    private fun sizeProtection() {
        val height = if (edgeToEdge) statusHeight else 0
        protection.setBounds(0, 0, host.width, height + height / 5)
    }

    private fun updatePage() {
        val view = page ?: return
        if (!receivedInsets || host.width == 0 || host.height == 0 || view.parent !== host) return
        val request = ++revision
        val safe = contentInsets()
        val script = "$applyInsets(${safe.top},${safe.right},${safe.bottom},${safe.left})"
        view.evaluateJavascript(script) { applied ->
            if (revision != request || view.parent !== host) return@evaluateJavascript
            edgeToEdge = applied == "true"
            layout()
        }
    }

    private val applyInsets by lazy {
        host.context.assets.open("webshell/safe-area.js").bufferedReader().use { it.readText() }
    }
}
