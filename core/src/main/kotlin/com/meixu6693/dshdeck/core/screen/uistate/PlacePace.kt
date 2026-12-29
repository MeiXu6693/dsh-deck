package com.meixu6693.dshdeck.core.screen.uistate

/** 当前网站对浏览快慢的要求(App 里的节奏见 [com.meixu6693.dshdeck.core.cap.phone.AppPacing])。 */
enum class PlacePace {
    /** 没有特别说法。 */
    NORMAL,
    /** 这个网站或 App 限制浏览快慢(看得太快、太多会被拦):每页停得更久、一个任务里看的页、屏更少。 */
    CAREFUL
}
