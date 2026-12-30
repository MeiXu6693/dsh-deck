package com.meixu6693.dshdeck.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Test

/** 兜底只核回答里的具体事实:回答自己的叙述(计数、排名、步数)和引用编号不算要核对的值;编造的值照样拦下。 */
class GroundingClaimsTest {
    private val criteria = Criteria(listOf("回答给出热榜第一的问题和热度"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "回答给出热榜第一的问题和热度", "status": "met", "quote": "1561 万热度"}], "verdict": "pass", "reason": "屏上有"}"""
    private val hot = "当前 App:com.example.qa\n热榜\n为什么秋天的天空特别蓝\n1561 万热度\n城市里还能看到银河吗\n982 万热度\n" +
        "长期熬夜有哪些代价\n655 万热度\n猫为什么喜欢纸箱\n431 万热度\n第一份工作该怎么选\n307 万热度"
    private fun screen(fresh: String = hot, shot: ByteArray? = null) =
        Evidence(freshOf(fresh), shot, EvidenceLedger(), listOf("第1步 phone_launch_app(com.example.qa) 生效"), protected = false)

    // 实测:依据里「可见排名从1到5」的 1、5 被当成屏上的值,屏上只有「1561 万热度」,对的回答被判成核实不了
    @Test fun narrativeCountsAndRanksInBasisAreNotRequired() {
        val answer = "热榜前五:\n1. 为什么秋天的天空特别蓝(1561万热度)\n2. 城市里还能看到银河吗\n3. 长期熬夜有哪些代价\n4. 猫为什么喜欢纸箱\n5. 第一份工作该怎么选\n" +
            "依据: 热榜页可见排名从1到5的问题列表,共5条,第1条热度1561万"
        assertEquals(true, Grounding.found("热榜前五是什么", answer, listOf(hot)))
        assertEquals(Verdict.Pass, RecordedVerdict(pass).verify("热榜前五是什么", criteria, answer, screen()).verdict)
        // 结论里的小计数、步数同样不是值
        assertEquals(true, Grounding.found("热榜第一是什么", "第3步看到热榜,共 5 条,第一是「为什么秋天的天空特别蓝」\n依据: 热榜页", listOf(hot)))
    }

    // 实测:「@e46显」里 \b 不认汉字边界,46 被当成要核对的数
    @Test fun citationRefsGluedToChineseAreStripped() {
        val styles = listOf(
            "热榜第一是「为什么秋天的天空特别蓝」,1561万热度\n依据: @e46显示「为什么秋天的天空特别蓝」,@e47显示1561 万热度",
            "热榜第一是「为什么秋天的天空特别蓝」@e46,热度1561万@e47。\n依据: 热榜页(@e46)显示该标题",
            "热榜第一是「为什么秋天的天空特别蓝」[@e46、@e47]\n依据:@e2里写着「1561 万热度」",
        )
        for (a in styles) assertEquals(a, true, Grounding.found("热榜第一是什么", a, listOf(hot)))
        assertEquals(" 显示", Grounding.stripRefs("@e46显示"))
    }

    @Test fun madeUpNumberWithUnitIsCaught() {
        val answer = "热榜第一是「为什么秋天的天空特别蓝」,热度 1800 万\n依据: 热榜页第1条"
        val g = Grounding.check("热榜第一是什么", answer, listOf(hot))
        assertEquals(false, g.found)
        assertEquals(listOf("1800万"), g.unmatched.map { it.text })
        val v = RecordedVerdict(pass).verify("热榜第一是什么", criteria, answer, screen())
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(RecordedVerdict.NOT_IN_READS, v.reason)
        assertEquals(listOf("1800万"), v.notFound)
        // 看过截图也不放过:数能写成文字,文字里没有就是没有
        val seen = RecordedVerdict(pass).verify("热榜第一是什么", criteria, answer, screen(shot = byteArrayOf(1)))
        assertEquals(Verdict.CannotVerify, seen.verdict)
        // 价格、百分比同理
        assertEquals(false, Grounding.found("多少钱", "现价 ¥39\n依据: 商品页", listOf("商品页\n现价 ¥49")))
        assertEquals(false, Grounding.found("好评率", "好评率 97%\n依据: 商品页", listOf("商品页\n好评率 96%")))
    }

    @Test fun madeUpQuotedTitleIsCaught() {
        val answer = "热榜第一是「秋天为什么容易犯困」\n依据: 热榜页第1条「秋天为什么容易犯困」"
        assertEquals(false, Grounding.found("热榜第一是什么", answer, listOf(hot)))
        val v = RecordedVerdict(pass).verify("热榜第一是什么", criteria, answer, screen())
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(listOf("秋天为什么容易犯困"), v.notFound)
        // 不加引号的「标签:值」不是字面要核的事实(值的文字对不对由核查模型判,提示词要求名称、标题有原文);写成引文就核
        val detail = listOf("标题:为什么秋天的天空特别蓝\n作者 小王")
        assertEquals(false, Grounding.found("文章标题", "标题:「秋天为什么容易犯困」\n依据: 详情页", detail))
        assertEquals(true, Grounding.found("文章标题", "标题:「为什么秋天的天空特别蓝」\n依据: 详情页", detail))
        // 回答自己的结构(「结论:」)不是屏上的字段
        assertEquals(true, Grounding.found("热榜第一", "结论:第一条最热,是「为什么秋天的天空特别蓝」\n依据: 热榜页", listOf(hot)))
    }

    @Test fun datesAndTimesAreClaims() {
        val s = listOf("订单详情\n下单时间 2026-10-23 14:05\n已发货")
        assertEquals(true, Grounding.found("什么时候下的单", "10月23日 14:05 下的单\n依据: 订单详情「已发货」", s))
        assertEquals(false, Grounding.found("什么时候下的单", "10月22日 14:05 下的单\n依据: 订单详情「已发货」", s))
        assertEquals(false, Grounding.found("什么时候下的单", "10月23日 15:05 下的单\n依据: 订单详情「已发货」", s))
    }

    // 单选框选中、开关开着这类状态不在文字里:看过截图的核查器判 pass 时算数,记为看图核实
    @Test fun visualStateIsGroundedByImageOnlyWhenAnImageWasSent() {
        val shown = "配送方式\n标准配送\n加急配送\n¥12"
        val answer = "现在选的是「标准配送」「已选中」,运费 ¥12\n依据: 配送方式一栏"
        val crit = Criteria(listOf("回答给出当前选中的配送方式"), "read", fallback = false)
        val ok = """{"checks": [{"criterion": "回答给出当前选中的配送方式", "status": "met", "quote": "标准配送"}], "verdict": "pass", "reason": "截图里标准配送是选中的"}"""
        val v = RecordedVerdict(ok).verify("现在选的是哪种配送", crit, answer, screen(shown, shot = byteArrayOf(1)))
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(RecordedVerdict.IMAGE, v.groundedBy)
        assertEquals(listOf("已选中"), v.notFound)
        // 没有截图:同一条回答核实不了
        val noImage = RecordedVerdict(ok).verify("现在选的是哪种配送", crit, answer, screen(shown))
        assertEquals(Verdict.CannotVerify, noImage.verdict)
        // 文字全对上时照常是文字核实
        val plain = RecordedVerdict(ok).verify("现在选的是哪种配送", crit, "选的是「标准配送」\n依据: 配送方式一栏", screen(shown, byteArrayOf(1)))
        assertEquals(null, plain.groundedBy)
    }
}
