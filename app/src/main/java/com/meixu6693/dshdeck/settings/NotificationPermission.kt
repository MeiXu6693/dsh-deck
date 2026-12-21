package com.meixu6693.dshdeck.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build

/** Some pre-Android 13 devices backport the runtime permission and prompt on the first notification. */
internal object NotificationPermission {
    fun isBackported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val info = context.packageManager.getPermissionInfo(Manifest.permission.POST_NOTIFICATIONS, 0)
            info.packageName == "android" && info.protection == PermissionInfo.PROTECTION_DANGEROUS
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun canRequest(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || isBackported(context)

    fun mayPostWithoutPrompt(context: Context): Boolean =
        !isBackported(context) ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
