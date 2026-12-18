package com.meixu6693.dshdeck.cap.phone.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds

/** Shared by the Android Use metadata, screenshot crop and registered accessibility snapshot. */
internal object AndroidUseWindows {
    data class Candidate(
        val id: Int, val packageName: String?, val layer: Int, val bounds: AndroidUseBounds?,
        val focused: Boolean = false, val active: Boolean = false,
    )

    data class Scope(val target: Candidate, val windowIds: List<Int>)

    fun resolve(windows: List<AccessibilityWindowInfo>, pkg: String, width: Int, height: Int): Scope? {
        val content = ScreenReader.contentWindows(windows)
        if (content.firstOrNull { it.isFocused }?.type == AccessibilityWindowInfo.TYPE_SYSTEM) return null
        val candidates = content.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .take(2).map { window ->
                val r = Rect().also { window.getBoundsInScreen(it) }
                val bounds = if (r.intersect(0, 0, width, height)) {
                    AndroidUseBounds(r.left, r.top, r.width(), r.height())
                } else null
                Candidate(window.id, window.root?.packageName?.toString(), window.layer, bounds,
                    window.isFocused, window.isActive)
            }.toList()
        return choose(candidates, pkg, width, height)
    }

    // Candidates are already in descending layer order. Never search past a dialog or another app.
    fun choose(windows: List<Candidate>, pkg: String, width: Int, height: Int): Scope? {
        val top = windows.firstOrNull() ?: return null
        if (top.packageName != pkg || width < 2 || height < 2) return null
        val rect = top.bounds ?: return null
        val front = Scope(top, listOf(top.id))
        if (top.focused || rect.width > width / 3 || rect.height > height / 4 ||
            rect.width.toLong() * rect.height > width.toLong() * height / 20 ||
            (rect.x != 0 && rect.x + rect.width != width)
        ) return front

        val page = windows.getOrNull(1) ?: return front
        val base = page.bounds ?: return front
        if (page.layer >= top.layer || page.packageName != pkg ||
            !(page.focused || (page.active && !top.active)) ||
            base.width < width * 3 / 4 || base.height < height * 3 / 4 ||
            base.x > rect.x || base.y > rect.y ||
            base.x + base.width < rect.x + rect.width || base.y + base.height < rect.y + rect.height
        ) return front
        // The visible edge widget stays in the tree and the pixels. Use the page's stable coordinates.
        return Scope(page, listOf(top.id, page.id))
    }
}
