package com.meixu6693.dshdeck.capsule

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deck 自己的界面(对话页、网页接管页等任一 Activity)此刻是否看得见:数已经 onStart、还没 onStop 的 Activity。
 * 转屏这类重建时旧的先停、新的再起,中间不算离开前台。由 App 在启动时登记,只在主线程回调。
 */
class AppForeground(private val onEntry: () -> Unit = {}) : Application.ActivityLifecycleCallbacks {
    // A process may be started by a provider, an accessibility binding or a
    // voice session. None of these is an instruction to reopen Deck's UI.
    private val _entered = MutableStateFlow(false)
    val entered: StateFlow<Boolean> = _entered.asStateFlow()

    private fun enter(activity: Activity) {
        if (_entered.value || activity.isFinishing || !isEntry(activity.javaClass.name)) return
        _entered.value = true
        onEntry()
    }

    // API 29+. The host may already be needed inside Activity.onCreate.
    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = enter(activity)

    internal fun removed(root: android.content.Intent?): Boolean {
        if (!_entered.value) return false
        val type = root?.component?.className
        if (type != null && !isEntry(type)) return false
        _entered.value = false
        return true
    }

    private fun isEntry(type: String) =
        type == com.meixu6693.dshdeck.ui.MainActivity::class.java.name ||
        type == com.meixu6693.dshdeck.webshell.WebShellActivity::class.java.name ||
        type == com.meixu6693.dshdeck.remote.RemoteActivity::class.java.name
    private var started = 0
    /** 因为重建而停下、新实例还没起来的个数。 */
    private var recreating = 0
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    override fun onActivityStarted(activity: Activity) {
        enter(activity)
        if (recreating > 0) recreating-- else started++
        _visible.value = started > 0
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity.isChangingConfigurations) recreating++ else started = (started - 1).coerceAtLeast(0)
        _visible.value = started > 0
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
