package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.phone.a11y.AndroidScreen
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidUseWindows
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

        val task = runCatching { screen.shell.topTaskId(displayId) }.getOrDefault(-1)
        if (task < 0 || screen.userOf(task) != app.user ||
            runCatching { screen.shell.packageOfTask(task) }.getOrNull() != app.packageName
        ) return null
        val target = AndroidUseWindows.resolve(
            screen.a11y.windowsOn(displayId), app.packageName, displayWidth, displayHeight,
        )?.target ?: return null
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
