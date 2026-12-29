package com.meixu6693.dshdeck.core.learn.knowledge

import com.meixu6693.dshdeck.core.learn.skills.InMemoryPersonalSkills
import com.meixu6693.dshdeck.core.learn.skills.personalSkill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCatalogTest {
    @Test fun emptyCatalogHasNoFallback() {
        val catalog = GuideCatalog()
        assertTrue(catalog.items.isEmpty())
        assertTrue(catalog.find("notes").isEmpty())
        assertEquals("skill_not_found", (catalog.view("notes") as GuideView.Failed).error)
    }

    @Test fun longSkillIsClippedAndHasNoAttachments() {
        val content = "字".repeat(VIEW_LIMIT + 500)
        val catalog = GuideCatalog(InMemoryPersonalSkills(personalSkill("notes", body = content)))
        val v = catalog.view("personal:notes") as GuideView.Found
        assertTrue(v.truncated)
        assertEquals(content.length, v.totalChars)
        assertEquals(content.take(VIEW_LIMIT) + "\n…(truncated)", v.content)
        assertEquals("file_not_found", (catalog.view("notes", "../SKILL.md") as GuideView.Failed).error)
    }
}
