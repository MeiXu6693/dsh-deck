package com.meixu6693.dshdeck.cap.phone.a11y

import android.view.KeyEvent

/**
 * 任务期音量键熄屏:TaskService 的控制器挂上端口,无障碍服务把音量键交给它。
 * 端口只在一份 TaskService 活着时存在;没有端口时音量键照常工作。
 */
object VolumeKeyDarkScreen {
    interface Port {
        /**
         * 返回 true 表示这次按键已被接管(不再调音量);只在开关键、有任务在跑、屏幕可用时返回 true。
         * 在无障碍服务的主线程上调用,实现方只做判断和投递,不做阻塞操作。
         */
        fun onVolumeKey(keyCode: Int, action: Int): Boolean
    }

    fun handle(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false
        return port?.onVolumeKey(code, action) ?: false
    }

    @Volatile
    var port: Port? = null
}
