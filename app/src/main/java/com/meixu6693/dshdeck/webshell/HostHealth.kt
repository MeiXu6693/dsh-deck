package com.meixu6693.dshdeck.webshell

/**
 * 探活的去抖计数：一次回环超时不算断线。
 *
 * 宿主跑在 PRoot 里，长回合、系统卡顿、切前后台时本机 HTTP 也可能超过读超时；
 * 以 [FAILURES_TO_DOWN] 次连续失败为准，任意一次成功就清零。
 */
internal class HostHealthTracker(private val failuresToDown: Int = FAILURES_TO_DOWN) {
    private var failures = 0

    val consecutiveFailures: Int get() = failures

    /** 已经可以判定为断开了。 */
    val isDown: Boolean get() = failures >= failuresToDown

    /** 记一次探活结果，返回当前是否判定为断开。成功会立刻清零。 */
    fun onProbe(reachable: Boolean): Boolean {
        failures = if (reachable) 0 else (failures + 1).coerceAtMost(failuresToDown)
        return isDown
    }

    fun reset() {
        failures = 0
    }

    companion object {
        /** 5s 一次、连续 3 次（约 15s）才判断开。 */
        const val FAILURES_TO_DOWN = 3
    }
}

/** host 意外退出后的处置。 */
internal enum class HostExitAction {
    /** 我们自己的关闭：不提示。 */
    Expected,

    /** code=0 且已经正常运行过：多半是被 PRoot/系统横死，自动恢复一次。 */
    RecoverOnce,

    /** 其它情况：如实报错，别用重启掩盖。 */
    Report,
}

/**
 * 退出分类：只要正常服务过一阵（[HEALTHY_UPTIME_MS]）再意外退出，就先按环境问题自动恢复一次，
 * 不纠结退出码——PRoot 打死 tracee 时有时报 0、有时报 137/143，对用户都是同一件事。
 * 起来就跑、或恢复后再退，说明是运行环境/启动本身有问题，直接报出来。
 */
internal fun hostExitAction(expected: Boolean, uptimeMs: Long): HostExitAction = when {
    expected -> HostExitAction.Expected
    uptimeMs >= HEALTHY_UPTIME_MS -> HostExitAction.RecoverOnce
    else -> HostExitAction.Report
}

/** 至少正常服务过这么久，才把意外退出当成可恢复的环境问题。 */
internal const val HEALTHY_UPTIME_MS = 30_000L
