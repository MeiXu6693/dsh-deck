package com.meixu6693.dshdeck.settings

enum class PhoneTarget { Android, TwoYi, OtherGuest;
    companion object {
        const val TWO_YI_PACKAGE = "io.twoyi"
        val current = Android
    }
}
