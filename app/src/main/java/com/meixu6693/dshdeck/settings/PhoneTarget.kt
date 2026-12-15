package com.meixu6693.dshdeck.settings

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.phone.guest.GuestConnections
import com.meixu6693.dshdeck.cap.phone.guest.GuestHostService

enum class PhoneTarget { Android, TwoYi, OtherGuest;
    companion object {
        const val TWO_YI_PACKAGE = "io.twoyi"
        private fun store(context: Context) = context.getSharedPreferences("phone-target", Context.MODE_PRIVATE)

        fun current(context: Context): PhoneTarget {
            if (BuildConfig.HARNESS_PRODUCT) return Android
            val prefs = store(context)
            return entries.firstOrNull { it.name == prefs.getString("target", null) }
                ?: if (prefs.getBoolean("two-yi", false)) TwoYi else Android
        }

        fun select(context: Context, target: PhoneTarget) {
            if (BuildConfig.HARNESS_PRODUCT) return
            val previous = current(context)
            if (previous == target) return
            store(context).edit().putString("target", target.name).remove("two-yi").apply()
            if (previous != Android) {
                GuestConnections.get(context).slot(previous).suspendListener()
                GuestHostService.stop(context)
            }
        }
    }
}
