package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.phone.a11y.AndroidScreen
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidUseWindows
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenReader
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
        if (foreground != app.packageName || ScreenReader.topPackage(windows) != app.packageName) return null
        val task = runCatching { screen.shell.topTaskId(displayId) }.getOrDefault(-1)
        val taskUser = if (task >= 0) screen.userOf(task) else -1
        if (taskUser != app.user) return null

        val window = AndroidUseWindows.resolve(windows, app.packageName, displayWidth, displayHeight)?.target
            ?: return null
        val windowId = "display:$displayId:user:${app.user}:window:${window.id}"
        return AndroidUseMetadata(
            packageName = app.packageName,
            user = app.user,
            displayId = displayId,
            generation = generation,
            windowId = windowId,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            bounds = window.bounds ?: return null,
            displayInstance = "display:$displayId:gen:$generation",
        )
    }
}
