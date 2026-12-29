package com.meixu6693.dshdeck.core.learn.skills

import org.junit.Assert.assertEquals
import org.junit.Test

class SkillValidateTest {
    private val ok = "---\nname: a-b\ndescription: d\n---\n## 入口\nx\n## 步骤\n用 `phone_tap`\n## 容易出错的地方\nx\n## 怎样算办成\nx\n## 什么时候停下交给用户\nx"

    @Test fun sharedValidation() {
        assertEquals(null, SkillDocument.validate(ok, setOf("phone_tap")))
        assertEquals("unknown_tool", SkillDocument.validate(ok, emptySet()))
        assertEquals("invalid_name", SkillDocument.validate(ok.replace("a-b", "A B"), setOf("phone_tap")))
        assertEquals("missing_description", SkillDocument.validate(ok.replace("description: d", "description:"), setOf("phone_tap")))
        assertEquals("missing_section", SkillDocument.validate(ok.replace("## 入口", "## 开头"), setOf("phone_tap")))
        assertEquals("sensitive", SkillDocument.validate(ok.replace("用 `phone_tap`", "支付密码是123456"), setOf("phone_tap")))
        assertEquals("too_long", SkillDocument.validate(ok + "很".repeat(4000), setOf("phone_tap")))
    }
}
