package com.meixu6693.dshdeck.shell

import android.os.Binder
import android.os.Bundle
import com.meixu6693.dshdeck.cap.phone.shell.HandoffProvider
import com.meixu6693.dshdeck.core.device.shell.HelperHandoff
import com.meixu6693.dshdeck.settings.HomeShortcut

/** The manifest also requires INTERACT_ACROSS_USERS_FULL. Helper attach retains its own checks. */
class HelperHandoffProvider : HandoffProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != HomeShortcut.METHOD) return super.call(method, arg, extras)
        val uid = Binder.getCallingUid()
        if (uid != HelperHandoff.SHELL_UID && uid != 0) throw SecurityException("Android shell required")
        val app = context ?: return null
        val token = Binder.clearCallingIdentity()
        return try {
            HomeShortcut.call(app, arg, extras)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }
}
