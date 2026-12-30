package com.meixu6693.dshdeck.core.safety.verify

import com.meixu6693.dshdeck.core.screen.observation.Observation
import com.meixu6693.dshdeck.core.model.ModelJson
import com.meixu6693.dshdeck.core.model.ModelJson.field
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 复核离线评测记录时使用的检查项。 */
data class Criteria(val items: List<String>, val kind: String, val fallback: Boolean)

enum class Verdict(val wire: String) { Pass("pass"), Fail("fail"), CannotVerify("cannot_verify") }

/** 一条标准的核对结果;[status] 为 met / unmet / unknown,[quote] 是支持它的屏幕原文。 */
data class CriterionCheck(val criterion: String, val status: String, val quote: String?)

/**
 * [groundedBy] 为 "image":文字证据里找不到的只有画面上的状态(不带数字的引文),由看过截图的核查器判 pass;
 * 运行记录里与按文字核实的 pass 区分开。[notFound] 是兜底在任何证据来源里都没找到的回答事实。
 */
data class Verification(
    val verdict: Verdict,
    val checks: List<CriterionCheck>,
    val reason: String,
    val groundedBy: String? = null,
    val notFound: List<String> = emptyList(),
) {
    /** 没满足的标准;核查器判 fail 却没指出哪条时用它给的理由。 */
    val unmet: List<String>
        get() = checks.filter { it.status == "unmet" }.map { it.criterion }.ifEmpty { if (verdict == Verdict.Fail) listOf(reason) else emptyList() }
}

/** 从已提供的结论和证据复算评测结果，不调用模型。 */
internal class RecordedVerdict(private val record: String) {
    fun verify(goal: String, criteria: Criteria, answer: String, evidence: Evidence, earlierGoals: List<String> = emptyList()): Verification {
        val reads = evidence.sources(evidence.ledger.forAnswer(goal, answer))
        if (evidence.protected && reads.isEmpty()) {
            return Verification(Verdict.CannotVerify, emptyList(), "结果页受系统防截屏保护，无法核实")
        }
        val v = parse(record) ?: return Verification(Verdict.CannotVerify, emptyList(), "无法解析核查记录")
        return when (v.verdict) {
            Verdict.Pass -> when {
                // 没有逐条核对每一条标准的 pass 不算数
                v.checks.size < criteria.items.size -> v.copy(verdict = Verdict.CannotVerify, reason = NOT_EVERY_CRITERION)
                evidence.nothingRead -> v
                else -> backstop(v, goal, answer, reads, imageSent = evidence.freshImage != null && !evidence.protected, evidence.today)
            }
            // 接着上文的追问没列出标准,只能对照一句没头没尾的原话,判 fail 不可靠
            Verdict.Fail -> if (criteria.fallback && earlierGoals.isNotEmpty()) v.copy(verdict = Verdict.CannotVerify, reason = FOLLOW_UP_UNCLEAR)
                else if (v.reason.isBlank()) v.copy(reason = FAIL_WITHOUT_REASON) else v
            Verdict.CannotVerify -> v
        }
    }

    companion object {
        const val IMAGE = "image"
        const val NOT_IN_READS = "回答的依据在读到的界面、网页或命令输出里都找不到"
        const val NOT_EVERY_CRITERION = "核查器没有逐条核对每一条标准"
        const val FAIL_WITHOUT_REASON = "核查器认为没有做成,但没有指出哪条标准没满足"
        const val FOLLOW_UP_UNCLEAR = "这是接着上文的追问,没能列出具体标准,核查判不准"
        const val TRUNCATED = "回答依据的是屏上被截断的文字(以…结尾),只看到了一部分,没能完整核实"
        private val STATUSES = setOf("met", "unmet", "unknown")

        /**
         * 复核用的账本条目:每条换成节选([EvidenceLedger.excerpt]),对上回答事实的行一定留下,条目一条不丢。
         * 先按前后各 [EvidenceLedger.EXCERPT_CONTEXT] 行取,总字数超过 [budget] 就减少前后的行数,还超就把每条截到平均的份额(至少 [EvidenceLedger.MIN_EXCERPT] 字)。
         */
        internal fun excerpts(goal: String, answer: String, chosen: List<Observation>, budget: Int, today: java.time.LocalDate? = null): List<Observation> {
            val hits = chosen.map { Grounding.hitLines(goal, answer, it.text, today) }
            for (ctx in EvidenceLedger.EXCERPT_CONTEXT downTo 0) {
                val ex = chosen.mapIndexed { i, r -> EvidenceLedger.excerpt(r.text, hits[i], ctx) }
                if (ex.sumOf { it.length } <= budget) return chosen.mapIndexed { i, r -> r.copy(text = ex[i]) }
            }
            val cap = maxOf(EvidenceLedger.MIN_EXCERPT, budget / chosen.size.coerceAtLeast(1))
            return chosen.mapIndexed { i, r -> r.copy(text = EvidenceLedger.excerpt(r.text, hits[i], 0, cap)) }
        }

        internal fun backstop(v: Verification, goal: String, answer: String, screens: List<String>, imageSent: Boolean, today: java.time.LocalDate? = null): Verification {
            val g = Grounding.check(goal, answer, screens, today)
            val ok = when (g.found) {
                true -> true
                false -> false
                // 回答里没有可核对的东西,或只有数对上、没有引文定位:至少要有一条 met 的引文真在屏上
                null -> v.checks.any { it.status == "met" && it.quote != null && Grounding.quoteInReads(it.quote, screens) }
            }
            val missing = g.unmatched.map { it.text }
            val result = when {
                ok -> v
                imageSent && g.unmatched.all { it.visualOnly } && (g.anchored || g.unmatched.none { it.kind == Grounding.Kind.Quote }) ->
                    v.copy(groundedBy = IMAGE, notFound = missing)
                else -> v.copy(verdict = Verdict.CannotVerify, reason = NOT_IN_READS, notFound = missing)
            }
            // 依据是屏上被截断的文字(以 … 结尾):只看到了一部分,核实不了全貌
            return if (result.verdict == Verdict.Pass && Grounding.builtOnTruncated(answer, screens)) result.copy(verdict = Verdict.CannotVerify, reason = TRUNCATED) else result
        }

        /**
         * 回复里第一个能读的 JSON 对象(见 [ModelJson]:容忍代码块、前后的话、键名写法);结论缺失或不认识时返回 null。
         * 各条结论和总结论矛盾时按各条算。
         */
        internal fun parse(text: String): Verification? {
            val obj = ModelJson.firstObject(text) ?: return null
            val verdict = when ((obj.field("verdict", "result", "conclusion") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "pass", "passed" -> Verdict.Pass
                "fail", "failed" -> Verdict.Fail
                "cannot_verify", "cannotverify", "unknown" -> Verdict.CannotVerify
                else -> return null
            }
            val checks = (obj.field("checks", "criteria_checks", "results") as? JsonArray).orEmpty().mapNotNull { c ->
                val o = c as? JsonObject ?: return@mapNotNull null
                val criterion = (o.field("criterion", "criteria", "item") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val status = (o.field("status", "state") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it in STATUSES } ?: "unknown"
                val quote = (o.field("quote", "evidence") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
                CriterionCheck(criterion, status, quote)
            }
            val reason = (obj.field("reason", "explanation") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val effective = when {
                checks.any { it.status == "unmet" } -> Verdict.Fail
                verdict == Verdict.Pass && checks.any { it.status == "unknown" } -> Verdict.CannotVerify
                else -> verdict
            }
            return Verification(effective, checks, reason)
        }
    }
}
