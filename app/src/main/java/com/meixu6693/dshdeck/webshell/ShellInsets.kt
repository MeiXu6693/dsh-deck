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
        val script = "($APPLY_INSETS)(${safe.top},${safe.right},${safe.bottom},${safe.left})"
        view.evaluateJavascript(script) { applied ->
            if (revision != request || view.parent !== host) return@evaluateJavascript
            edgeToEdge = applied == "true"
            layout()
        }
    }

    private companion object {
        // The DSH frame sizes itself to its parent. Inset that parent, leaving the document and
        // viewport-fixed backgrounds full size. Portalled menus use the host's overlay clearance.
        val APPLY_INSETS = """
            function(top, right, bottom, left) {
              const root = document.querySelector('body > #root');
              let sheet = document.querySelector('style[data-deck-insets]');
              if (!root || !document.head) {
                if (sheet) sheet.remove();
                return false;
              }
              if (!sheet) {
                sheet = document.createElement('style');
                sheet.setAttribute('data-deck-insets', '');
                document.head.appendChild(sheet);
              }
              const px = [top, right, bottom, left].map(n => n / (window.devicePixelRatio || 1));
              const padding = px.map(n => n + 'px').join(' ');
              const safeBox = ' { box-sizing: border-box !important; padding: ' + padding + ' !important; }';
              const clearance = Math.max(px[0], px[2]);
              const rules = [
                'body > #root' + safeBox,
                // SettingsRoot switches to a full-height portal at 767px, bypassing the dialog margin.
                '@media (max-width: 767px) { body > [data-document-portal] ' +
                  '[role="dialog"][data-shortcut-modal="settings"]' + safeBox + ' }',
                ':root { --dsh-frame-overlay-top: ' + clearance + 'px; }',
                // Image previews are portalled to body. The drawer inside #root already clears the bars.
                'body > :not(#root) { --dsh-frame-chrome-top: ' + px[0] + 'px; }',
                // The fullscreen right panel uses 100vw even when the frame is narrower than the window.
                left || right ? '#root [data-sidebar-right-panel="fullscreen"] { max-width: calc(100vw - ' +
                  (px[1] + px[3]) + 'px); }' : ''
              ].join('\n');
              if (sheet.textContent !== rules) sheet.textContent = rules;
              const css = getComputedStyle(root);
              const edges = [css.paddingTop, css.paddingRight, css.paddingBottom, css.paddingLeft];
              const fits = sheet.sheet && css.boxSizing === 'border-box' &&
                edges.every((v, i) => Math.abs(parseFloat(v) - px[i]) < 0.1) &&
                Math.abs(root.offsetHeight - document.documentElement.clientHeight) <= 1 &&
                root.scrollHeight <= root.clientHeight + 1;
              if (!fits) sheet.remove();
              return !!fits;
            }
        """.trimIndent()
    }
}
