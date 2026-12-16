package com.meixu6693.dshdeck.cap.phone.a11y

import android.view.KeyEvent

/**
 * 全局音量键熄屏的按键入口:总开关打开时控制器挂上端口,无障碍服务和 Web 页面把音量键交给它。
 * 总开关关闭时不挂端口,[handle] 直接放行,音量键完全照常工作。
 */
object VolumeKeyDarkScreen {
    interface Port {
        /**
         * 返回 true 表示这次按键已被接管(不再调音量);总开关关着或当前不能熄屏时返回 false。
         * 在无障碍服务的主线程上调用,实现方只做判断和投递,不做阻塞操作。
         */
        fun onVolumeKey(event: KeyEvent): Boolean
    }

    fun handle(event: KeyEvent): Boolean {
        val target = port ?: return false
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false
        return target.onVolumeKey(event)
    }

    @Volatile
    var port: Port? = null
}
