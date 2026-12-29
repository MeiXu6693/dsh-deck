package com.meixu6693.dshdeck.core.cap.phone

/**
 * 一个 App 在任务里实际按哪套节奏操作:设置里「操作节奏」的全局档位和按应用覆盖解析出来的结果。
 */
enum class AppTempo {
    /** 快:这个 App 里动作之间不停留、打字一次写入、不设屏数上限。 */
    FAST,
    /** 标准:同一屏停一小会儿、换屏稍长,打字一段一段。 */
    NORMAL,
    /** 像人/限制浏览快慢:停得更久、按字数读、打字更慢。 */
    CAREFUL
}
