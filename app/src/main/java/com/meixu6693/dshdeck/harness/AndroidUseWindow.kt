package com.meixu6693.dshdeck.harness

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidScreen
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidUseWindows
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenReader
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata

/** Reads the trusted target window geometry from the real secondary display. */
internal object AndroidUseWindow {
    fun read(screen: AndroidScreen?, app: PhoneApp?, generation: Long): AndroidUseMetadata? {
        if (screen == null || app == null) return null
        val display = screen.display.current ?: return null
        val displayId = display.displayId
        if (displayId <= 0) return null
        val displayWidth = screen.screenWidth
        val displayHeight = screen.screenHeight
        if (displayWidth < 2 || displayHeight < 2) return null

        val windows = screen.a11y.windowsOn(displayId)
        val foreground = screen.foregroundTaskPackage()
        if (foreground != app.packageName) return null
        val task = runCatching { screen.shell.topTaskId(displayId) }.getOrDefault(-1)
        val taskUser = if (task >= 0) screen.userOf(task) else -1
        if (taskUser != app.user) return null

        val resolved = AndroidUseWindows.resolve(windows, app.packageName, displayWidth, displayHeight)?.target
        val target = resolved ?: run {
            // Rootless WebView/XRiver transitions are normal. Only trust a
            // single visible application window whose task already belongs to
            // the authorized app; with multiple unknown windows wait for a root.
            val topRooted = ScreenReader.topPackage(windows)
            if (topRooted != null && topRooted != app.packageName) return null
            val content = ScreenReader.contentWindows(windows)
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            if (content.size != 1) return null
            val window = content.single()
            val rect = Rect().also { window.getBoundsInScreen(it) }
            if (!rect.intersect(0, 0, displayWidth, displayHeight)) return null
            if (rect.width() <= 0 || rect.height() <= 0) return null
            AndroidUseWindows.Candidate(
                id = window.id,
                packageName = null,
                layer = window.layer,
                bounds = AndroidUseBounds(rect.left, rect.top, rect.width(), rect.height()),
                focused = window.isFocused,
                active = window.isActive,
            )
        }
        val bounds = target.bounds ?: return null
        val windowId = "display:$displayId:user:${app.user}:window:${target.id}"
        return AndroidUseMetadata(
            packageName = app.packageName,
            user = app.user,
            displayId = displayId,
            generation = generation,
            windowId = windowId,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            bounds = bounds,
            displayInstance = "display:$displayId:gen:$generation",
        )
    }
}
