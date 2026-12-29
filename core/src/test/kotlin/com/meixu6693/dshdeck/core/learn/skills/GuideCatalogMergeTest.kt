package com.meixu6693.dshdeck.core.learn.skills

import com.meixu6693.dshdeck.core.learn.knowledge.PERSONAL_KIND
import com.meixu6693.dshdeck.core.learn.knowledge.GuideCatalog
import com.meixu6693.dshdeck.core.learn.knowledge.GuideView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCatalogMergeTest {
    private fun merged(vararg s: PersonalSkill) = GuideCatalog(InMemoryPersonalSkills(*s))

    @Test fun personalSkillUsesItsOwnName() {
        val c = merged(personalSkill("xianyu", body = "## 入口\n我的闲鱼做法", display = "我的闲鱼"))
        val xianyus = c.items.filter { it.name == "xianyu" }
        assertEquals(listOf(PERSONAL_KIND), xianyus.map { it.kind })
        val v = c.view("xianyu") as GuideView.Found
        assertEquals(PERSONAL_KIND, v.info.kind)
        assertEquals("## 入口\n我的闲鱼做法", v.content)
        assertEquals(1, c.items.size)
        assertTrue(c.view("personal:xianyu") is GuideView.Found)
        assertEquals("skill_not_found", (c.view("app:xianyu") as GuideView.Failed).error)
    }

    @Test fun invalidPersonalFailsLoudly() {
        val broken = PersonalSkill("xianyu", "没有头部的乱码", SkillStatus.active, null, null, 0L, emptyList())
        val c = merged(broken)
        assertEquals("personal_skill_invalid", (c.view("xianyu") as GuideView.Failed).error)
        // 名字对不上、正文为空也算坏
        assertEquals("personal_skill_invalid", (merged(personalSkill("xianyu").copy(name = "xianyu2")).view("xianyu2") as GuideView.Failed).error)
        assertEquals("personal_skill_invalid", (merged(personalSkill("my-x", body = "  ")).view("my-x") as GuideView.Failed).error)
    }

    @Test fun pendingAndSuspendedHidden() {
        val store = InMemoryPersonalSkills(personalSkill("xianyu", status = SkillStatus.suspended), personalSkill("my-trip"))
        store.putPending("d1", personalSkill("my-draft"))
        val c = GuideCatalog(store)
        assertTrue(c.find("my-draft").isEmpty())
        assertEquals("skill_not_found", (c.view("my-draft") as GuideView.Failed).error)
        assertTrue(c.items.none { it.name == "xianyu" })
        assertEquals(listOf("my-trip"), c.find("my-trip").map { it.name })
        // 收下后立即可见
        store.approve("d1")
        assertEquals(listOf("my-draft"), c.find("my-draft").map { it.name })
    }

    @Test fun searchesOnlyAvailableSkills() {
        val c = merged(personalSkill("family-msg", description = "给家人发消息"), personalSkill("trip", display = "我的行程"))
        assertEquals(listOf("family-msg"), c.find("家人").map { it.name })
        assertEquals(listOf("trip"), c.find("看看我的行程").map { it.name })
        assertTrue(c.find("天气").isEmpty())
    }
}
