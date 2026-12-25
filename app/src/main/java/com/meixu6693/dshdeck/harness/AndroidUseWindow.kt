package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.phone.a11y.AndroidScreen
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidUseWindows
import com.meixu6693.dshdeck.cap.phone.a11y.AppCopyReader
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata

/** Reads the trusted target window geometry from the selected display. */
internal object AndroidUseWindow {
    fun read(screen: AndroidScreen?, app: PhoneApp?, generation: Long): AndroidUseMetadata? {
        if (screen == null || app == null) return null
        val displayId = screen.displayId
        if (displayId < 0 || (displayId == 0) != screen.mainScreen) return null
        val displayWidth = screen.screenWidth
        val displayHeight = screen.screenHeight
        if (displayWidth < 2 || displayHeight < 2) return null

        val target = AndroidUseWindows.resolve(
            screen.a11y.windowsOn(displayId), app.packageName, displayWidth, displayHeight,
        )?.target ?: return null
        if (target.packageName != null && target.packageName != app.packageName) return null
        val bounds = target.bounds ?: return null

        // The accessibility scope above is the authoritative check of what is on
        // top of this display. Shell task lists can lag behind a task just created
        // on a secondary display (or omit its package). Validate the user and, for
        // a rootless window, the package when shell task data is available; do not
        // discard an otherwise resolved window just because that row is missing.
        val task = runCatching { screen.shell.topTaskId(displayId) }.getOrDefault(-1)
        val taskUser = if (task >= 0) screen.userOf(task) else -1
        if (screen.mainScreen && taskUser != app.user) return null
        if (taskUser >= 0 && taskUser != app.user) return null
        if (taskUser < 0 && app.user != AppCopyReader.myUser) return null
        if (screen.mainScreen || target.packageName == null) {
            val taskPackage = if (task >= 0) {
                runCatching { screen.shell.packageOfTask(task) }.getOrNull()
            } else {
                null
            }
            if (taskPackage != app.packageName) return null
        }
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
            displayInstance = if (screen.mainScreen) "main:0:gen:$generation" else "display:$displayId:gen:$generation",
        )
    }
}
