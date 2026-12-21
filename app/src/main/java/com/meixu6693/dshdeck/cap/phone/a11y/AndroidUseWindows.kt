package com.meixu6693.dshdeck.cap.phone.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata

/** Shared by the Android Use metadata, screenshot crop and registered accessibility snapshot. */
internal object AndroidUseWindows {
    data class Candidate(
        val id: Int, val packageName: String?, val layer: Int, val bounds: AndroidUseBounds?,
        val focused: Boolean = false, val active: Boolean = false,
    )

    data class Scope(val target: Candidate, val windowIds: List<Int>)

    sealed interface ReadScope {
        data class Ok(val target: Candidate, val windowIds: List<Int>) : ReadScope
        data class Refused(val code: String) : ReadScope
    }

    fun resolve(windows: List<AccessibilityWindowInfo>, pkg: String, width: Int, height: Int): Scope? {
        val candidates = candidates(windows, width, height) ?: return null
        return choose(candidates, pkg, width, height)
    }

    /**
     * Resolve the window scope for this read's trusted target. The returned
     * windowIds are the only windows whose nodes may enter this snapshot.
     */
    fun readScope(
        windows: List<AccessibilityWindowInfo>, target: AndroidUseMetadata,
        displayId: Int, width: Int, height: Int,
    ): ReadScope = readScopeCandidates(candidates(windows, width, height).orEmpty(), target, displayId, width, height)

    internal fun readScopeCandidates(
        candidates: List<Candidate>, target: AndroidUseMetadata,
        displayId: Int, width: Int, height: Int,
    ): ReadScope {
        if (displayId != target.displayId || width != target.displayWidth || height != target.displayHeight) {
            return ReadScope.Refused("phone_screen_changed")
        }
        val top = candidates.firstOrNull()
        val otherApp = top?.packageName?.let { it != target.packageName } == true
        val scope = choose(candidates, target.packageName, width, height)
            ?: return ReadScope.Refused(if (otherApp) "phone_target_changed" else "phone_screen_changed")
        if ((scope.target.packageName != null && scope.target.packageName != target.packageName) ||
            target.windowId != "display:$displayId:user:${target.user}:window:${scope.target.id}" ||
            scope.target.bounds != target.bounds
        ) {
            return ReadScope.Refused(if (otherApp) "phone_target_changed" else "phone_screen_changed")
        }
        return ReadScope.Ok(scope.target, scope.windowIds)
    }

    private fun candidates(
        windows: List<AccessibilityWindowInfo>, width: Int, height: Int,
    ): List<Candidate>? {
        val content = ScreenReader.contentWindows(windows)
        if (content.firstOrNull { it.isFocused }?.type == AccessibilityWindowInfo.TYPE_SYSTEM) return null
        return content.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .take(2).map { window ->
                val r = Rect().also { window.getBoundsInScreen(it) }
                val bounds = if (r.intersect(0, 0, width, height)) {
                    AndroidUseBounds(r.left, r.top, r.width(), r.height())
                } else null
                Candidate(window.id, window.root?.packageName?.toString(), window.layer, bounds,
                    window.isFocused, window.isActive)
            }.toList()
    }

    // Candidates are already in descending layer order. Never search past a dialog or another app.
    fun choose(windows: List<Candidate>, pkg: String, width: Int, height: Int): Scope? {
        val top = windows.firstOrNull() ?: return null
        // The task's package and user have already been verified. A single rootless
        // window can supply pixels, but never skip an unknown overlay to reach a page.
        if (top.packageName != pkg && !(top.packageName == null && windows.size == 1)) return null
        if (width < 2 || height < 2 || top.id < 0) return null
        val rect = top.bounds ?: return null
        if (rect.width <= 0 || rect.height <= 0 || rect.x < 0 || rect.y < 0 ||
            rect.x > width - rect.width || rect.y > height - rect.height
        ) return null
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
