package com.meixu6693.dshdeck.core.cap.phone

/**
 * 点击风控策略（docs/design/specs/2026-12-10-click-policy.md）。
 *
 * 事实前提：受保护 App 能从 in-app 侧识别无障碍/注入输入，客户端伪装只能降低误触发、不能绕过服务端风控。
 * 所以这里只做三件事：普通应用语义优先、落坐标时保持拟人节奏、高风险应用一律交还用户。
 */
object ClickPolicy {
    enum class Strategy { Semantic, PacedTouch, Handoff }

    /**
     * 触摸注入通道，测试时用 [setInjection] 随时切换：
     *  - Auto：无障碍手势 → 内置助手(UInputManager.injectInputEvent, shell 身份) → 分点注入
    *    （和 Mika 一致：手势优先，云闪付这类 App 只把 shell 注入认成「软件模拟点击」）
     *  - Helper：只走 Shizuku/助手注入 IInputManager（不回落）
     *  - Gesture：只走无障碍 dispatchGesture
     *  - PacedStroke：只走助手分点注入（带真人节奏）
     */
    enum class Injection { Auto, Helper, Gesture, PacedStroke }

    // 没有任何应用是例外：是否可操作只看权限控制，不按包名拦截。

    /** 疑似风控页：命中即停止自动操作并交还。 */
    val riskKeywords: List<String> = listOf(
        "安全验证", "环境异常", "人机验证", "请完成验证", "滑动验证", "风险提示",
        "检测到模拟", "网络环境异常", "账号存在风险", "操作过于频繁", "验证身份",
    )

    /** 包名 → 策略：用户覆盖优先，否则按语义优先的拟人触摸，没有应用例外。 */
    fun strategyFor(packageName: String?, override: (String) -> Strategy? = { null }): Strategy {
        if (packageName.isNullOrBlank()) return Strategy.PacedTouch
        override(packageName)?.let { return it }
        // 用户既然在 Deck 里开了手机控制，受保护类 App 也按拟人节奏自动操作；
        // 真正的风控页（验证码/环境异常等）仍由 looksLikeRisk 在动作后拦下并交还。
        return Strategy.PacedTouch
    }


    /** 命中返回关键词，用于日志/卡片提示。 */
    fun looksLikeRisk(texts: Iterable<String>): String? =
        riskKeywords.firstOrNull { keyword -> texts.any { it.contains(keyword) } }

    @Volatile var injection: Injection = Injection.Auto
        private set

    fun setInjection(mode: Injection) { injection = mode }

    // ---- 审计：每次点击走了哪条路，最近一次风控命中 ----
    @Volatile var lastVia: String? = null
        private set
    @Volatile var lastRisk: String? = null
        private set

    fun record(via: String) { lastVia = via }
    fun markRisk(reason: String) { lastRisk = reason }
    fun clearRisk() { lastRisk = null }
}