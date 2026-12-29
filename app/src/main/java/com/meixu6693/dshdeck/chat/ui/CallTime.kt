package com.meixu6693.dshdeck.chat.ui

import android.content.Context
import android.text.format.DateUtils

/** 通话接通的时刻:今天的只给时间,更早的带上日期。 */
internal fun callTime(context: Context, ms: Long): String {
    val flags = DateUtils.FORMAT_SHOW_TIME or
        if (DateUtils.isToday(ms)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, ms, flags)
}
