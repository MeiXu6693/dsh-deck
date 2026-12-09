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
     *  - Auto：内置助手(UInputManager.injectInputEvent, shell 身份) → 无障碍手势 → 分点注入
     *  - Helper：只走 Shizuku/助手注入 IInputManager（不回落）
     *  - Gesture：只走无障碍 dispatchGesture
     *  - PacedStroke：只走助手分点注入（带真人节奏）
     */
    enum class Injection { Auto, Helper, Gesture, PacedStroke }

    data class RiskApp(val prefix: String, val label: String)

    /** 受保护类别：社交主 App、支付/银行/券商、政务实名。前缀匹配。 */
    val riskApps: List<RiskApp> = listOf(
        RiskApp("com.tencent.mm", "微信"),
        RiskApp("com.tencent.mobileqq", "QQ"),
        RiskApp("com.sina.weibo", "微博"),
        RiskApp("com.eg.android.AlipayGphone", "支付宝"),
        RiskApp("com.unionpay", "云闪付"),
        RiskApp("com.icbc", "工商银行"),
        RiskApp("com.ccb", "建设银行"),
        RiskApp("com.chinamworld", "中国银行"),
        RiskApp("com.bankcomm", "交通银行"),
        RiskApp("cmb.pb", "招商银行"),
        RiskApp("com.cmbchina", "招商银行"),
        RiskApp("com.android.bankabc", "农业银行"),
        RiskApp("com.ecitic", "中信银行"),
        RiskApp("com.hexin.plat.android", "同花顺"),
        RiskApp("com.eastmoney", "东方财富"),
        RiskApp("com.MobileTicket", "铁路12306"),
        RiskApp("com.tmri", "交管12123"),
        RiskApp("com.alibaba.android.rimet", "钉钉"),
        RiskApp("com.taobao", "淘宝"),
        RiskApp("com.jingdong", "京东"),
    )

    /** 疑似风控页：命中即停止自动操作并交还。 */
    val riskKeywords: List<String> = listOf(
        "安全验证", "环境异常", "人机验证", "请完成验证", "滑动验证", "风险提示",
        "检测到模拟", "网络环境异常", "账号存在风险", "操作过于频繁", "验证身份",
    )

    /** 包名 → 策略。用户覆盖优先，其次内置风险清单，其余按语义优先的拟人触摸。 */
    fun strategyFor(packageName: String?, override: (String) -> Strategy? = { null }): Strategy {
        if (packageName.isNullOrBlank()) return Strategy.PacedTouch
        override(packageName)?.let { return it }
        return if (riskApps.any { packageName.startsWith(it.prefix) }) Strategy.Handoff else Strategy.PacedTouch
    }

    fun labelOf(packageName: String?): String? =
        riskApps.firstOrNull { packageName?.startsWith(it.prefix) == true }?.label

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