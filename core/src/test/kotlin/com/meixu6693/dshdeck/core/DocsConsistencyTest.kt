package com.meixu6693.dshdeck.core

import com.meixu6693.dshdeck.core.assembly.knownToolNames
import com.meixu6693.dshdeck.core.frontdesk.DeskToolSet
import com.meixu6693.dshdeck.core.frontdesk.DeskTools
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 文档和代码不脱节:文档里反引号包着的文件路径、Kotlin 类名、工具名,必须在仓库里真的有。
 * 范围见 docs()。历史记录在 docs/archive 下，不作为现有功能的使用说明。
 * 另外,同样这些文档里不写死会变的个数(工具、服务商、评测题有多少),见 [docsDoNotHardCodeCounts]。
 *
 * 只检查「整段反引号内容就是一个标识符」的写法;下面这些一律不查(规则,不是白名单):
 *  - 围栏代码块(```)整块不看;行内反引号里含空白的是命令或代码片段;
 *  - 含 < > * … { } ( ) = : " ' $ , ; | # 的是占位、通配、调用、键值、示例值;
 *  - 以 / ~ 开头的是设备或系统路径,含 :// 的是网址;
 *  - 路径:带 / 的,只有第一段是仓库根下真有的目录或文件才查(`files/sandbox/rootfs`、`read/system` 这类是运行时产物或分类名);
 *    不带 / 的,只有代码类扩展名(kt、py、xml 等)才查,json、md、txt 这类常是运行时产物;
 *    查的时候:根目录下直接存在,或「模块/包路径/文件」的简写(`app/task/X.kt`),或中间用 ... 省略(`core/.../X.kt`),或短文件名在仓库任意位置;
 *  - 类名:大驼峰且至少两个大写字母(`Deck` 这样的单词不当类名);在项目各模块的源码(含测试)里有 class/object/interface/typealias
 *    声明或同名文件;源码里从本仓库以外的包导入过的(安卓、JDK、库的类)不归本仓库管;
 *  - 工具名:只查「第一段是现有工具名的第一段」的 snake_case(`max_seconds` 这样的参数名不查),对照 [knownToolNames],
 *    那是工具注册处的名单,不是金样快照。
 */
class DocsConsistencyTest {
    private val root = File("..").canonicalFile
    private val skipDirs = setOf("build", ".gradle", ".git", ".kotlin", ".idea", "reference", "dist", ".claude", ".omc", "node_modules")

    private val repoFiles: List<String> by lazy {
        root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }
    private val repoDirs: List<String> by lazy {
        root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isDirectory && it != root }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }

    private val sourceFiles: List<File> by lazy {
        listOf("core/src", "app/src", "appine/src", "install/src", "web-contract/src").map { File(root, it) }.filter { it.isDirectory }
            .flatMap { d -> d.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
    }
    // Scan declarations once. Each reference is a set lookup, including names imported from libraries.
    private val names by lazy {
        val declared = mutableSetOf<String>()
        val imported = mutableSetOf<String>()
        val declaration = Regex("""\b(?:class|object|interface|typealias)\s+(\w+)""")
        val external = Regex("""(?m)^import\s+(?!com\.meixu6693\.dshdeck\.)[\w.]+\.(\w+)\b""")
        for (source in sourceFiles) {
            declared += source.nameWithoutExtension
            val text = source.readText()
            declaration.findAll(text).forEach { declared += it.groupValues[1] }
            external.findAll(text).forEach { imported += it.groupValues[1] }
        }
        declared to imported
    }

    private fun docs(): List<File> {
        val list = listOf("README.md", "README.en.md", "AGENTS.md",
            ".github/CONTRIBUTING.md", ".github/CONTRIBUTING.zh-CN.md")
            .map { File(root, it) }.toMutableList()
        File(root, "eval").listFiles()?.filter { it.isFile && it.extension == "md" }?.let { list += it }
        File(root, "tools").listFiles()?.filter { it.isDirectory }?.forEach { list += File(it, "README.md") }
        // docs/archive/ 是历史记录（旧分支的集成笔记），引用的是当时的类名，不代表现在的代码。
        File(root, "docs").takeIf { it.isDirectory }?.walkTopDown()
            ?.filter { it.isFile && it.extension == "md" && !it.relativeTo(root).invariantSeparatorsPath.startsWith("docs/archive/") }
            ?.let { list += it }
        return list.filter { it.isFile }
    }

    /** 去掉围栏代码块后,取所有行内反引号里的内容。 */
    private fun prose(text: String): String {
        var fenced = false
        return text.lines().filter { line ->
            if (line.trimStart().startsWith("```")) { fenced = !fenced; false } else !fenced
        }.joinToString("\n")
    }

    private fun spans(text: String): List<String> {
        val prose = prose(text)
        return Regex("`([^`\n]+)`").findAll(prose).map { it.groupValues[1].trim() }.toList()
    }

    private val notIdentifier = Regex("""[\s<>*…{}()=:"'$,;|#]""")
    private val pathExtensions = setOf("kt", "kts", "java", "md", "json", "xml", "txt", "yml", "yaml", "gradle", "toml", "properties", "py", "sh", "js", "html", "pro", "aidl", "cpp", "h")
    private val tool = Regex("""[a-z][a-z0-9]*(_[a-z0-9]+)+""")
    // 状态码不是模型工具名,即使其前缀与工具相同;微信消息里的字段名也一样(不是发给模型的工具)。
    private val nonToolNames = setOf(
        "copy_not_found", "copy_not_opened", "task_progress", "image_item",
        // 手机工具的错误码不是工具名。
        "phone_app_unreachable", "phone_app_not_ready", "phone_plugin_disabled", "phone_setup_required",
        "phone_permission_denied", "phone_permission_changed", "phone_permission_required", "phone_screen_changed",
        "phone_execution_unconfirmed", "phone_recovery_needs_user", "phone_target_changed", "phone_in_flight",
        "phone_in_use", "phone_in_use_by_other_session", "phone_awaiting_takeover", "phone_action_interrupted",
    )

    /**
     * 前台(聊天、通话)注册给模型的工具:定义在 [DeskTools],不在 Agent 的工具表里,文档提到它们时按「确实存在」放过。
     * 另加早先通话设计稿里的 `deck_request`:前台上线后已由这些工具取代,设计稿记的是当时的方案,不改。
     */
    private val sessionToolNames: Set<String> =
        DeskToolSet.entries.flatMap(DeskTools::specs).map { it["name"]!!.jsonPrimitive.content }.toSet() + "deck_request"
    private val classLike = Regex("""[A-Z][A-Za-z0-9]*""")

    private val toolNames: Set<String> by lazy { knownToolNames() }
    private val toolPrefixes: Set<String> by lazy { toolNames.map { it.substringBefore('_') }.toSet() }

    /**
     * 电脑/远程 API 的名字,不是发给模型的工具名。`deck_` 现在是自身工具的前缀,文档里这些
     * 远程调用名不能再靠「前缀不认识」自动放过,逐个列出来。
     */
    private val remoteApiNames = setOf(
        "deck_run_task", "deck_task_status", "deck_wait_task", "deck_answer", "deck_steer_task",
        "deck_cancel_task", "deck_list_tasks", "deck_device_state", "deck_wake_device", "deck_unlock_device",
        // 电脑侧控制 API 的名字(不是发给模型的工具);`task_` 因 task_memory_* 成了工具前缀后也要逐个列出。
        "task_steer", "task_id", "task_recovery", "task_files", "task_interrupted", "task_result_v2",
    )

    private fun isPath(s: String): Boolean =
        !s.startsWith("/") && !s.startsWith("~") && "://" !in s &&
            ('/' in s || s.substringAfterLast('.', "").let { it in pathExtensions && s.length > it.length + 1 })

    /** 文档里写的是 App 运行时才有的东西(设备上的目录和文件),不在仓库里;逐个写明为什么。 */
    private val runtimeOnly = mapOf(
        "eval/logged-in.txt" to "评测的人工登录标记,放在设备上 App 的外部文件目录,不进仓库",
        "usb-start.sh" to "手机助手启动脚本由 App 写到设备外部文件目录,不进仓库",
        "connect-computer.sh" to "电脑连接脚本由 App 写到设备外部文件目录,不进仓库",
    )

    /** 只有仓库根下确有的一级目录或文件开头的路径、以及代码类的短文件名,才是在指仓库里的东西;其余是运行时产物或相对写法。 */
    private val topLevel: Set<String> by lazy { File(root, ".").list().orEmpty().filter { it !in skipDirs }.toSet() }
    private val codeExtensions = setOf("kt", "kts", "java", "py", "sh", "gradle", "xml", "aidl", "cpp", "h")

    private fun pathExists(rel: String): Boolean {
        val clean = rel.removePrefix("./").trimEnd('/')
        if (clean.isEmpty() || clean in runtimeOnly) return true
        val dir = rel.endsWith("/")
        // 中间用 ... 省略的写法:开头是真目录前缀,结尾是某个文件路径的结尾(可不带扩展名)
        if ("..." in clean) {
            val head = clean.substringBefore("...").trimEnd('/')
            val tail = clean.substringAfterLast("...").trimStart('/')
            return repoFiles.any { f -> f.startsWith(head) && (f.endsWith("/$tail") || f.substringBeforeLast('.').endsWith("/$tail")) }
        }
        if ('/' !in clean) {
            return if (clean.substringAfterLast('.', "") in codeExtensions) repoFiles.any { it == clean || it.endsWith("/$clean") } else true
        }
        val first = clean.substringBefore('/')
        if (first !in topLevel) return true
        if (File(root, clean).exists()) return true
        // 「模块/包路径/文件」的简写(如 app/task/X.kt 指 app/src/main/java/.../task/X.kt):模块下任一路径以后面部分结尾即可
        val rest = clean.substringAfter('/')
        return if (dir) repoDirs.any { it.startsWith("$first/") && (it.endsWith("/$rest")) }
        else repoFiles.any { it.startsWith("$first/") && it.endsWith("/$rest") }
    }

    private fun classExists(name: String) = name in names.first
    private fun importedFromOutside(name: String) = name in names.second

    private fun problems(doc: File): List<String> {
        val rel = doc.relativeTo(root).invariantSeparatorsPath
        return spans(doc.readText()).distinct().mapNotNull { s ->
            if (notIdentifier.containsMatchIn(s)) return@mapNotNull null
            when {
                isPath(s) -> if (pathExists(s)) null else "$rel: 路径 `$s` 在仓库里找不到"
                tool.matches(s) -> if (s in remoteApiNames || s in nonToolNames || s in sessionToolNames || s.substringBefore('_') !in toolPrefixes || s in toolNames) null else "$rel: 工具名 `$s` 不在现有工具里"
                classLike.matches(s) && s.count { it.isUpperCase() } >= 2 && s.any { it.isLowerCase() } ->
                    if (classExists(s) || importedFromOutside(s)) null else "$rel: 类名 `$s` 在项目源码里找不到"
                else -> null
            }
        }
    }

    /**
     * 会变的东西不写死个数:「18 份 App」「60 多个工具」「128 道评测题」(英文的「18 apps」「60+ tools」)这类写法一加内容就过期。
     * 要列清单就用 README 里生成的段落(`./gradlew updateReadme`);确实要写个数的那一行末尾加 [countOk] 并说明为什么。
     */
    private val hardCount = Regex(
        """\d+\s*多?\s*(份|个|道|家)\s*(内置)?\s*(App|app|网站|站点|技能|工具|服务商|预设|(真机)?评测题)""" +
            """|\b\d+\+?\s+(built-in\s+)?(apps?|websites?|sites?|skills?|tools?|providers?|presets?|(on-device\s+)?eval\s+tasks?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val countOk = "<!-- count-ok -->"

    @Test fun docsDoNotHardCodeCounts() {
        val bad = docs().flatMap { doc ->
            val rel = doc.relativeTo(root).invariantSeparatorsPath
            doc.readLines().withIndex().filter { (_, line) -> countOk !in line && hardCount.containsMatchIn(line) }
                .map { (i, line) -> "$rel:${i + 1}: 「${hardCount.find(line)!!.value}」" }
        }
        assertTrue("文档里写死了会变的个数,请直接链接到来源:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun countPatternCatchesTypicalWording() {
        listOf("18 份 App", "12 份网站", "4 份技能", "60 多个工具", "128 道真机评测题", "7 家服务商",
            "18 apps", "12 websites", "4 skills", "60 tools", "60+ tools", "7 providers", "18 built-in apps", "128 eval tasks").forEach {
            assertTrue(it, hardCount.containsMatchIn(it))
        }
        listOf("最多 3 条知识", "一次最多 9 个", "每个任务最多 3 份,关联的技能",
            "Android 13 and later", "python3 tools/x.py", "up to 3 notes", "arm64 devices").forEach {
            assertTrue(it, !hardCount.containsMatchIn(it))
        }
    }

    @Test fun inputsAreFound() {
        assertTrue("找不到仓库根目录(工作目录应为 core/)", File(root, "settings.gradle.kts").isFile)
        assertTrue("没找到文档", docs().size >= 5)
        assertTrue(toolNames.containsAll(listOf("skill_search", "skill_read")))
        assertTrue(classExists("ToolDef"))
        // 前台的工具(聊天、通话都注册)文档里提到时算存在
        assertTrue(sessionToolNames.containsAll(listOf("dispatch_task", "add_to_task", "answer_task", "cancel_task", "ask_owner")))
        assertTrue(spans(docs().joinToString("\n") { it.readText() }).size > 50)
    }

    @Test fun docsMentionOnlyThingsThatExist() {
        // Implementation plans intentionally name files and classes that later tasks will create.
        val bad = docs().filterNot {
            it.relativeTo(root).invariantSeparatorsPath.startsWith("docs/design/plans/")
        }.flatMap(::problems)
        assertTrue("文档里提到了仓库里没有的东西:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun relativeLinksReachFilesInTheRepository() {
        val link = Regex("""\[[^\]\n]*]\(\s*<?([^\s)#?>]+)""")
        val errors = mutableListOf<String>()
        for (page in docs()) {
            val text = prose(page.readText()).replace(Regex("\u0060[^\u0060\n]*\u0060"), "")
            for (match in link.findAll(text)) {
                val dest = match.groupValues[1]
                if (':' in dest || dest.startsWith("//")) continue
                val decoded = java.net.URLDecoder.decode(dest.replace("+", "%2B"), "UTF-8")
                val base = if (decoded.startsWith("/")) root else page.parentFile
                val file = File(base, decoded.removePrefix("/")).canonicalFile
                if (!file.toPath().startsWith(root.toPath()) || !file.exists()) {
                    errors += page.relativeTo(root).path + " -> " + dest
                }
            }
        }
        assertTrue(errors.joinToString("\n"), errors.isEmpty())
    }
}
