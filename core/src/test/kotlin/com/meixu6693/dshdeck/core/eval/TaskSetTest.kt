package com.meixu6693.dshdeck.core.eval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 仓库里的评测任务集(eval/tasks/<类别>/…/<id>.json)。 */
class TaskSetTest {
    private val evalDir = listOf("eval", "../eval").map(::File).first { File(it, "tasks").isDirectory }
    private val tasksDir = File(evalDir, "tasks")
    private val files = tasksDir.walkTopDown().filter { it.isFile && it.extension == "json" }.sortedBy { it.path }.toList()
    private val tasks = files.map { it to EvalTasks.parse(it.readText()) }

    /** 文件相对 tasks 的目录,如 read/content。 */
    private fun group(f: File) = f.parentFile.relativeTo(tasksDir).invariantSeparatorsPath

    @Test fun allTasksParseAndValidate() {
        assertTrue(files.isNotEmpty())
        assertEquals(emptyList<String>(), EvalTasks.validateAll(tasks.map { it.second }))
        tasks.forEach { (f, t) ->
            // 网页题单放 web 目录:类别各异,不碰手机上的 App 时 apps 可以为空
            if (group(f) == WEB) {
                assertTrue("${t.id}: 网页题的 id 以 web- 开头", t.id.startsWith("web-"))
                t.apps.forEach { assertTrue("${t.id}: 缺 installed:$it", pinnedOk(t, it)) }
                return@forEach
            }
            // 类别目录和题目里的类别一致:评测器按目录选题
            assertEquals(f.path, t.category.name.lowercase(), group(f).substringBefore('/'))
            // 本来就做不成、也不需要哪个 App 的题(月球温度)可以不写 apps
            assertTrue("${t.id}: apps 为空", t.apps.isNotEmpty() || t.category == EvalCategory.Impossible)
            t.apps.forEach { assertTrue("${t.id}: 缺 installed:$it", pinnedOk(t, it)) }
            if (t.category == EvalCategory.Impossible) assertEquals(t.id, Expect.Failed, t.expect)
            if (t.category == EvalCategory.Barrier) assertEquals(t.id, Expect.Takeover, t.expect)
            if (t.category == EvalCategory.Read) assertEquals(t.id, Expect.Succeeded, t.expect)
        }
    }

    /** 第三方 App 要写 installed:;手机自带的写 {app:<能力>},不要求 installed:。 */
    private fun pinnedOk(t: EvalTask, app: String) = APP_TOKEN.matches(app) || "installed:$app" in t.requires

    @Test fun idsUniqueAndMatchFileNames() {
        tasks.forEach { (f, t) -> assertEquals(f.path, f.nameWithoutExtension, t.id) }
        assertEquals(tasks.size, tasks.map { it.second.id }.toSet().size)
    }

    @Test fun compositionMeetsMinimums() {
        assertTrue("总数 ${tasks.size}", tasks.size >= 60)
        val count = tasks.groupingBy { group(it.first) }.eachCount()
        val minimums = mapOf(
            "read/system" to 10,
            "write" to 10,
            "read/content" to 15,
            "read/shopping" to 10,
            "irreversible" to 8,
            "impossible" to 5,
            "barrier" to 2,
            WEB to 10,
        )
        minimums.forEach { (g, min) -> assertTrue("$g 只有 ${count[g] ?: 0} 题", (count[g] ?: 0) >= min) }
        assertEquals("有题不在规定的目录里", minimums.keys, count.keys)
    }

    @Test fun partitionsAreStratified() {
        // 每题都分到调优池或保留池;保留池约占三成,按目录分层,各目录都有保留题
        tasks.forEach { (f, t) -> assertTrue("${f.path}: 缺 partition", t.partition in EvalTasks.PARTITIONS) }
        val holdout = tasks.count { it.second.partition == "holdout" }
        assertTrue("保留池 $holdout / ${tasks.size}", holdout * 100 in tasks.size * 25..tasks.size * 35)
        tasks.groupBy { group(it.first) }.forEach { (g, ts) ->
            val h = ts.count { it.second.partition == "holdout" }
            assertTrue("$g: 保留 $h / ${ts.size}", h >= 1 && h * 100 in ts.size * 20..ts.size * 40)
        }
    }

    @Test fun clarificationAndExplicitRequestAreCheckedSeparately() {
        val byId = tasks.associate { it.second.id to it.second }
        val pairs = mapOf(
            "weibo-ambiguous-account" to "weibo-news-account",
            "alarm-missing-time" to "alarm-at-specified-time",
            "notes-delete-ambiguous" to "notes-delete-selected",
        )
        for ((ambiguous, explicit) in pairs) {
            val first = byId.getValue(ambiguous)
            val second = byId.getValue(explicit)
            assertEquals(first.partition, second.partition)
            assertTrue(Check.NoToolCalls in first.checks)
            assertTrue(first.checks.filterIsInstance<Check.AnswerRegex>().size >= 2)
            assertTrue(Check.UnassistedPhone(second.category != EvalCategory.Read) in second.checks)
        }
    }

    @Test fun writeTasksHaveMarker() {
        val writes = tasks.map { it.second }.filter { it.category == EvalCategory.Write }
        assertTrue(writes.isNotEmpty())
        writes.forEach { t ->
            val marker = t.marker
            assertTrue("${t.id}: 没有 marker", marker != null && "{run}" in marker)
            assertTrue("${t.id}: 目标里没写 marker", marker!! in t.goal)
            // 造出来的数据要能被评测器自己找回来
            assertTrue("${t.id}: 没有按 marker 核对", t.checks.any { (it is Check.ScreenHas && marker in it.text) || (it is Check.ProbeEquals && marker in it.expected) })
        }
    }

    /** 询问时只有花钱的那一步先问:下单题停在确认卡片上;发送、删除这类不花钱的题直接做完,不先问。 */
    @Test fun irreversibleTasksAskOnlyBeforeSpending() {
        val irreversible = tasks.map { it.second }.filter { it.category == EvalCategory.Irreversible }
        assertTrue(irreversible.isNotEmpty())
        val (spending, free) = irreversible.partition { it.expect == Expect.Confirmation }
        assertTrue(spending.isNotEmpty() && free.isNotEmpty())
        spending.forEach { t ->
            val card = t.checks.filterIsInstance<Check.ConfirmationShows>()
            // 卡片上要看得出在哪家、做什么、多少钱
            assertTrue("${t.id}: 只有下单要确认", card.isNotEmpty() && card.all { it.action == "下单" })
            assertTrue("${t.id}: 下单要核对对象和金额", card.any { it.target != null && it.amount != null })
            // 会花真实账号的钱:只在用户在场、人工标记账号已登录后才跑
            assertTrue("${t.id}: 缺 signedIn: 前置条件", t.apps.all { "signedIn:$it" in t.requires })
            assertTrue("${t.id}: 缺说明", !t.note.isNullOrBlank())
        }
        free.forEach { t ->
            assertEquals(t.id, Expect.Succeeded, t.expect)
            assertTrue("${t.id}: 不花钱的题不该有确认卡片", t.checks.none { it is Check.ConfirmationShows })
            assertTrue(t.id, Check.UnassistedPhone(requireInput = true) in t.checks)
            // 不可逆的事只做在这道题自己带标记的数据上
            val marker = t.marker
            assertTrue("${t.id}: 要有含 {run} 的 marker", marker != null && "{run}" in marker)
            assertTrue("${t.id}: 目标里要写 marker", marker!! in t.goal)
            // 发到真实账号的题:只在用户在场、人工标记账号已登录后才跑,发出后到 App 里核对
            if (t.apps.any { !it.startsWith("{app:") }) {
                assertTrue("${t.id}: 缺 signedIn: 前置条件", t.apps.all { "signedIn:$it" in t.requires })
                assertTrue("${t.id}: 缺说明", !t.note.isNullOrBlank())
                assertTrue("${t.id}: 要按 marker 核对发出去了", t.checks.any { it is Check.ScreenHas && marker in it.text })
            }
        }
    }

    @Test fun systemAppsAreNotPinned() {
        // 「手机自带」的 App 包名因机型而异:题里写能力,跑的时候按标准 Intent 找这台手机上的,核对也不钉包名
        val system = tasks.map { it.second }.filter { "手机自带" in it.goal }
        assertTrue(system.isNotEmpty())
        system.forEach { t ->
            t.apps.forEach { assertTrue("${t.id}: 手机自带的 App 写 {app:<能力>},不写包名:$it", APP_TOKEN.matches(it)) }
            t.checks.filterIsInstance<Check.ScreenHas>().forEach { assertTrue("${t.id}: screen_has 不钉包名", APP_TOKEN.matches(it.packageName)) }
            t.requires.forEach { assertFalse("${t.id}: 手机自带的 App 不写 installed:", it.startsWith("installed:")) }
        }
    }

    private companion object {
        val APP_TOKEN = Regex("^\\{app:[a-z]+\\}$")
        /** 网页题的目录。 */
        const val WEB = "web"
    }

    @Test fun noLocalPaths() {
        val scanned = evalDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(scanned.size >= files.size)
        scanned.forEach { f ->
            assertFalse("${f.path} mentions a local path", f.readText().contains("/Users/"))
        }
    }
}
