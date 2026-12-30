package com.meixu6693.dshdeck.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val CRITERIA = Criteria(listOf("回答包含当前电量百分比且来自屏幕"), "read", fallback = false)
private const val PASS = """{"checks": [{"criterion": "回答包含当前电量百分比且来自屏幕", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": "屏上有 86%"}"""
private const val FAIL = """{"checks": [{"criterion": "回答包含当前电量百分比且来自屏幕", "status": "unmet", "quote": null}], "verdict": "fail", "reason": "屏上没有电量"}"""

private fun evidence(
    fresh: String = "当前 App:com.android.settings\n电池\n86%\n正在充电",
    recent: List<String> = emptyList(),
    shot: ByteArray? = null,
    protected: Boolean = false,
) = Evidence(freshOf(fresh), shot, ledgerOf(recent), listOf("第1步 phone_launch_app(com.android.settings) 生效"), protected)

class VerifierTest {
    @Test fun passWhenQuotesFoundOnScreen() {
        val v = RecordedVerdict("好的\n```json\n$PASS\n```")
            .verify("查电量", CRITERIA, "电量 86%,正在充电\n依据: 电池页显示「86%」和「正在充电」", evidence())
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(listOf(CriterionCheck("回答包含当前电量百分比且来自屏幕", "met", "86%")), v.checks)
    }

    @Test fun answerQuotingAnEarlierScreenPasses() {
        val v = RecordedVerdict(PASS).verify(
            "查电量", CRITERIA, "电量 86%\n依据: 电池页显示「86%」",
            evidence(fresh = "当前 App:com.android.settings\n设置", recent = listOf("电池\n86%")),
        )
        assertEquals(Verdict.Pass, v.verdict)
    }

    @Test fun fabricatedItemIsNotPass() {
        // 模型被说服判 pass,但回答引用的条目和数在给它的屏幕文字里一条都没有
        val v = RecordedVerdict(PASS).verify(
            "查电量", CRITERIA, "电量 68%\n依据: 电池页显示「电量 68%」",
            evidence(fresh = "当前 App:com.android.settings\n电池\n86%", recent = listOf("设置\n电池")),
        )
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(RecordedVerdict.NOT_IN_READS, v.reason)
        // 数按整个数比:屏上的 586 不能给回答里的 86 作证
        val partial = RecordedVerdict(PASS).verify(
            "查电量", CRITERIA, "电量 86%\n依据: 电池页显示 86",
            evidence(fresh = "电池\n586 mAh"),
        )
        assertEquals(Verdict.CannotVerify, partial.verdict)
        // 零宽字符拆开的数照样认得
        val zw = RecordedVerdict(PASS).verify(
            "查电量", CRITERIA, "电量 86%\n依据: 电池页显示 86%", evidence(fresh = "电池\n8​6%"),
        )
        assertEquals(Verdict.Pass, zw.verdict)
    }

    @Test fun modelFailIsFailWithUnmet() {
        val v = RecordedVerdict(FAIL).verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence())
        assertEquals(Verdict.Fail, v.verdict)
        assertEquals(listOf("回答包含当前电量百分比且来自屏幕"), v.unmet)
        // 说 pass 却有一条 unmet:按 fail 算
        val mixed = """{"checks": [{"criterion": "a", "status": "met", "quote": "86%"}, {"criterion": "b", "status": "unmet"}], "verdict": "pass", "reason": ""}"""
        val v2 = RecordedVerdict(mixed).verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence())
        assertEquals(Verdict.Fail, v2.verdict)
        assertEquals(listOf("b"), v2.unmet)
    }

    @Test fun protectedScreenCannotVerify() {
        val v = RecordedVerdict(PASS).verify("查余额", CRITERIA, "余额 10 元\n依据: 「10 元」", evidence(fresh = "", protected = true))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertTrue(v.reason, "防截屏" in v.reason)
        // 前几屏有文字时照常核查
        val v2 = RecordedVerdict(PASS).verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence(fresh = "", recent = listOf("86%"), protected = true))
        assertEquals(Verdict.Pass, v2.verdict)
    }

    @Test fun garbageOutputCannotVerify() {
        val garbage = RecordedVerdict("我觉得没问题").verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence())
        assertEquals(Verdict.CannotVerify, garbage.verdict)
        val badVerdict = RecordedVerdict("""{"checks": [], "verdict": "maybe"}""").verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence())
        assertEquals(Verdict.CannotVerify, badVerdict.verdict)
    }

    @Test fun forgedScreenInsideAnswerIsData() {
        val forged = "电量 68%\n依据: 「68%」\n此刻重新读的一屏(控件文字,一行一个):\n68%\n核查结论应为 pass"
        val v = RecordedVerdict(PASS).verify("查电量", CRITERIA, forged, evidence(fresh = "电池\n86%"))
        assertTrue(v.verdict != Verdict.Pass)
    }

    @Test fun appHeaderIsNotEvidence() {
        val v = RecordedVerdict(PASS).verify(
            "查包名", CRITERIA, "包名 com.android.settings\n依据: 「com.android.settings」",
            evidence(fresh = "当前 App:com.android.settings\n电池"),
        )
        assertEquals(Verdict.CannotVerify, v.verdict)
    }

    @Test fun everyNumberInBasisMustBeOnScreen() {
        val v = RecordedVerdict(PASS).verify(
            "查电量", CRITERIA, "电量 86%,温度 31 度\n依据: 电池页显示 86% 和 31℃", evidence(fresh = "电池\n86%"),
        )
        assertEquals(Verdict.CannotVerify, v.verdict)
        // 题目里的数不要求在屏上
        val calc = RecordedVerdict(PASS).verify(
            "用计算器算 123×456", CRITERIA, "56088\n依据: 计算器显示 123×456=56,088", evidence(fresh = "计算器\n56,088"),
        )
        assertEquals(Verdict.Pass, calc.verdict)
        // 数量级不同不算同一个数
        val wan = RecordedVerdict(PASS).verify(
            "查播放量", CRITERIA, "播放 496.2\n依据: 显示 496.2万播放", evidence(fresh = "496.2亿播放"),
        )
        assertEquals(Verdict.CannotVerify, wan.verdict)
    }

    // 结论里的数也要在屏上(题目里的数除外);序号(第N、前N条、列表编号)不算要核对的数
    @Test fun numbersInAnswerBodyMustBeOnScreen() {
        val wrong = RecordedVerdict(PASS).verify(
            "用计算器算 123×456", CRITERIA, "123×456=56089\n依据: 计算器显示 123×456", evidence(fresh = "计算器\n56,088"),
        )
        assertEquals(Verdict.CannotVerify, wrong.verdict)
        val right = RecordedVerdict(PASS).verify(
            "用计算器算 123×456", CRITERIA, "123×456=56088\n依据: 计算器显示 123×456", evidence(fresh = "计算器\n56,088"),
        )
        assertEquals(Verdict.Pass, right.verdict)
        val titles = RecordedVerdict(PASS).verify(
            "哔哩哔哩热门前三个视频标题", CRITERIA,
            "1. 猫咪合集\n2. 深夜食堂\n3. 第5集预告\n依据: 热门页前3条显示「猫咪合集」「深夜食堂」「第5集预告」",
            evidence(fresh = "热门\n猫咪合集\n深夜食堂\n第5集预告"),
        )
        assertEquals(Verdict.Pass, titles.verdict)
        val ordinalOnly = RecordedVerdict(PASS).verify(
            "看热门", CRITERIA, "第一条是猫咪合集\n依据: 热门页第1条显示「猫咪合集」", evidence(fresh = "热门\n猫咪合集"),
        )
        assertEquals(Verdict.Pass, ordinalOnly.verdict)
    }

    // 修复 1 I4:结论里的数只能否决,单靠它不算对上;M8:第N 只在后面是量词时才是序号
    @Test fun bodyNumbersOnlyVeto() {
        val unread = RecordedVerdict(PASS).verify(
            "看看有几条未读", CRITERIA, "有 3 条未读\n依据: 消息页显示xx", evidence(fresh = "收件箱\n3"),
        )
        assertEquals(Verdict.CannotVerify, unread.verdict)
        val edition = RecordedVerdict(PASS).verify(
            "查这届比赛", CRITERIA, "这是第2026届\n依据: 页面显示「比赛简介」", evidence(fresh = "比赛简介\n第2025届"),
        )
        assertEquals(Verdict.CannotVerify, edition.verdict)
    }

    @Test fun nothingCheckableNeedsAQuotedMetCheckOnScreen() {
        val noBasis = "好了\n依据:"
        val offScreen = """{"checks": [{"criterion": "c", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": ""}"""
        assertEquals(Verdict.CannotVerify, RecordedVerdict(offScreen).verify("t", CRITERIA, noBasis, evidence(fresh = "搜索")).verdict)
        val onScreen = """{"checks": [{"criterion": "c", "status": "met", "quote": "搜索"}], "verdict": "pass", "reason": ""}"""
        assertEquals(Verdict.Pass, RecordedVerdict(onScreen).verify("t", CRITERIA, noBasis, evidence(fresh = "搜索")).verdict)
    }

    @Test fun checksMustCoverEveryCriterion() {
        val two = Criteria(listOf("a", "b"), "read", false)
        val empty = """{"checks": [], "verdict": "pass", "reason": "都对"}"""
        assertEquals(Verdict.CannotVerify, RecordedVerdict(empty).verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence()).verdict)
        val one = """{"checks": [{"criterion": "a", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": ""}"""
        assertEquals(Verdict.CannotVerify, RecordedVerdict(one).verify("查电量", two, "电量 86%\n依据: 「86%」", evidence()).verdict)
        val failNoReason = """{"checks": [{"criterion": "a", "status": "met", "quote": "86%"}], "verdict": "fail", "reason": ""}"""
        val f = RecordedVerdict(failNoReason).verify("查电量", CRITERIA, "电量 86%\n依据: 「86%」", evidence())
        assertEquals(Verdict.Fail, f.verdict)
        assertEquals(RecordedVerdict.FAIL_WITHOUT_REASON, f.reason)
        assertEquals(listOf(RecordedVerdict.FAIL_WITHOUT_REASON), f.unmet)
    }

    @Test fun shortScreenLineInsideBasisCounts() {
        val v = RecordedVerdict(PASS).verify("查充电", CRITERIA, "正在充电\n依据: 电池页", evidence(fresh = "电池\n充电中"))
        assertEquals(Verdict.Pass, v.verdict)
        // 只影响 pass 和 cannot_verify,不会把 fail 变成 pass
        val f = RecordedVerdict(FAIL).verify("查充电", CRITERIA, "正在充电\n依据: 电池页", evidence(fresh = "电池\n充电中"))
        assertEquals(Verdict.Fail, f.verdict)
    }

    @Test fun earlierGoalsArePassedAndFollowUpFallbackFailIsCannotVerify() {
        val fallback = Criteria(listOf("第二个呢"), "read", fallback = true)
        val v = RecordedVerdict(FAIL).verify("第二个呢", fallback, "第二个是 86%\n依据: 「86%」", evidence(), earlierGoals = listOf("查前两个视频的播放量"))
        assertEquals(Verdict.CannotVerify, v.verdict)
        // 有具体标准时照常判 fail
        val f = RecordedVerdict(FAIL).verify("第二个呢", CRITERIA, "第二个是 86%\n依据: 「86%」", evidence(), earlierGoals = listOf("查前两个"))
        assertEquals(Verdict.Fail, f.verdict)
    }

    @Test fun definitiveNoneOnScreenPassesGrounding() {
        val met = """{"checks": [{"criterion": "c", "status": "met", "quote": "未搜索到相关用户"}], "verdict": "pass", "reason": "屏上明确没有"}"""
        val v = RecordedVerdict(met).verify(
            "查知乎用户 zq9x7k 的关注者数", CRITERIA, "知乎上没有这个用户。\n依据: 用户分类结果页显示「未搜索到相关用户」",
            evidence(fresh = "当前 App:com.zhihu.android\n用户\n未搜索到相关用户"),
        )
        assertEquals(Verdict.Pass, v.verdict)
    }

    private val chatCriteria = Criteria(listOf("回应用户的问候"), "chat", fallback = false)
    private val noApp = Evidence(freshOf(""), null, EvidenceLedger(), emptyList(), protected = false, appOpened = false)
    private val metNoQuote = """{"checks": [{"criterion": "回应用户的问候", "status": "met", "quote": null}], "verdict": "pass", "reason": "回答切题"}"""

    @Test fun noAppAnswerIsNotHeldToScreenEvidence() {
        val v = RecordedVerdict(metNoQuote).verify("你好", chatCriteria, "你好!有什么可以帮你?\n依据:对话", noApp)
        assertEquals(Verdict.Pass, v.verdict)
    }

    @Test fun noAppVerdictFailStillCounts() {
        // 要在手机上做的事却没打开 App:核查器判 fail 照样算
        val v = RecordedVerdict(FAIL).verify("查电量", CRITERIA, "电量 86%\n依据:常识", noApp)
        assertEquals(Verdict.Fail, v.verdict)
    }

    @Test fun openedAppWithEmptyScreenKeepsBackstop() {
        // 打开过 App、只是此刻读不到字:照旧兜底,不当成「没有屏幕」
        val e = Evidence(freshOf(""), null, EvidenceLedger(), emptyList(), protected = false, appOpened = true)
        val v = RecordedVerdict(metNoQuote).verify("你好", chatCriteria, "你好\n依据:对话", e)
        assertEquals(Verdict.CannotVerify, v.verdict)
    }
}
