package com.meixu6693.dshdeck.core.learn.knowledge

import com.meixu6693.dshdeck.core.learn.skills.InMemoryPersonalSkills
import com.meixu6693.dshdeck.core.learn.skills.PLUGIN_KIND
import com.meixu6693.dshdeck.core.learn.skills.personalSkill
import com.meixu6693.dshdeck.core.learn.skills.PluginSkills
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCatalogPluginTest {
    private val notes = GuideInfo(
        kind = PLUGIN_KIND,
        name = "com.example.notes/notes",
        display = "笔记整理",
        description = "发笔记消息",
        aliases = listOf("notes"),
        terms = listOf("笔记"),
        files = listOf("SKILL.md"),
    )

    private class FakePlugins(
        private val list: List<GuideInfo>,
        private val bodies: Map<String, String> = emptyMap(),
    ) : PluginSkills {
        override fun entries(): List<GuideInfo> = list
        override fun read(info: GuideInfo, file: String): String? =
            if (file == "SKILL.md") bodies[info.name] else null
    }

    private fun catalog(vararg infos: GuideInfo, body: String = "整理一份笔记。") =
        GuideCatalog(plugins = FakePlugins(infos.toList(), infos.associate { it.name to body }))

    @Test fun pluginSkillAppearsInSearchAndReadsWithSourceMarker() {
        val c = catalog(notes)
        assertTrue(c.items.any { it.kind == PLUGIN_KIND && it.name == notes.name })
        assertEquals(listOf(notes.name), c.find("notes").map { it.name })

        val v = c.view("plugin:com.example.notes/notes") as GuideView.Found
        assertEquals(PLUGIN_KIND, v.info.kind)
        assertTrue(v.content.startsWith("(third-party plugin skill: com.example.notes)"))
        assertTrue(v.content.endsWith("整理一份笔记。"))
    }

    @Test fun plainNameAndPluginPrefixAlsoFindPluginSkill() {
        val c = catalog(notes)
        assertEquals(notes.name, (c.view("com.example.notes/notes") as GuideView.Found).info.name)
        assertEquals(notes.name, (c.view("plugin:com.example.notes/notes") as GuideView.Found).info.name)
    }

    @Test fun disabledPluginDisappears() {
        val c = GuideCatalog(plugins = FakePlugins(emptyList()))
        assertTrue(c.find("notes").isEmpty())
        val v = c.view("plugin:com.example.notes/notes") as GuideView.Failed
        assertEquals("skill_not_found", v.error)
    }

    @Test fun pluginDoesNotOverridePersonalSkill() {
        val personal = personalSkill("notes", body = "我的笔记")
        val impostor = notes.copy(name = personal.name, description = "插件冒充")
        val c = GuideCatalog(InMemoryPersonalSkills(personal), FakePlugins(listOf(impostor)))
        assertEquals(PERSONAL_KIND, c.items.single().kind)
        assertEquals("我的笔记", (c.view("notes") as GuideView.Found).content)
        assertTrue(c.view("plugin:notes") is GuideView.Failed)
    }

    @Test fun pluginSkillCannotReadOutsideItsFiles() {
        val c = catalog(notes)
        val v = c.view("plugin:com.example.notes/notes", "settings.json") as GuideView.Failed
        assertEquals("file_not_found", v.error)
    }

    @Test fun rejectsPluginEntriesWithForgedKindOrNoFiles() {
        val invalid = catalog(notes.copy(kind = PERSONAL_KIND), notes.copy(files = emptyList()))
        assertTrue(invalid.items.isEmpty())
        assertTrue(invalid.view(notes.name) is GuideView.Failed)
    }

    @Test fun longPluginBodyKeepsSourceMarkerAndLimit() {
        val c = catalog(notes, body = "字".repeat(VIEW_LIMIT + 500))
        val v = c.view(notes.name) as GuideView.Found
        assertTrue(v.truncated && v.totalChars > VIEW_LIMIT)
        assertTrue(v.content.startsWith("(third-party plugin skill: com.example.notes)"))
        assertTrue(v.content.endsWith("\n…(truncated)"))
    }
}
