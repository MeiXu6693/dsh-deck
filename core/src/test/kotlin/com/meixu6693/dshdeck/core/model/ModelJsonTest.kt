package com.meixu6693.dshdeck.core.model

import com.meixu6693.dshdeck.core.model.ModelJson.field
import com.meixu6693.dshdeck.core.safety.verify.Verdict
import com.meixu6693.dshdeck.core.safety.verify.RecordedVerdict
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 各家模型交回 JSON 的样子不同:一个容忍的读法,读不出再问一次只要 JSON。 */
class ModelJsonTest {
    private val verdict = """{"checks": [{"criterion": "电量", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": "屏上有"}"""

    @Test fun readsObjectsInTheShapesModelsReplyIn() {
        val shapes = listOf(
            verdict,
            "```json\n$verdict\n```",
            "好的,核对结果如下:\n$verdict\n以上。",
            // 对象后面又跟一段带花括号的说明:不能从第一个 { 取到最后一个 }
            "$verdict\n注:引用格式为 {原文}。",
            // 前面先有一段不是 JSON 的花括号
            "按 {checks, verdict} 的格式回答:$verdict",
            // 字符串里的括号不打乱配平
            """{"checks": [{"criterion": "标题含 } 和 {", "status": "met", "quote": "a}b{"}], "verdict": "pass", "reason": "x"}""",
        )
        for (s in shapes) assertTrue(s, RecordedVerdict.parse(s)?.verdict == Verdict.Pass)
        assertNull(ModelJson.firstObject("没有 JSON"))
        assertNull(ModelJson.firstObject("{坏的"))
    }

    @Test fun keyVariantsAreAccepted() {
        val o = ModelJson.firstObject("""{"Final_Verdict": "x", "VERDICT": "pass"}""")!!
        assertEquals("pass", o.field("verdict")!!.jsonPrimitive.content)
        val v = RecordedVerdict.parse("""{"Checks": [{"Criterion": "电量", "Status": "MET", "Quote": "86%"}], "Verdict": "Pass", "Reason": "ok"}""")!!
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals("met", v.checks.single().status)
    }

}
