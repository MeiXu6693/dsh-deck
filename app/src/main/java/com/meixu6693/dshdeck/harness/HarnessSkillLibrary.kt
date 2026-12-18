package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.Uri
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.harness.HarnessSkillFiles
import com.meixu6693.dshdeck.core.workspace.FdStat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** DSH discovers these directories directly in its project and global skill roots. */
internal class HarnessSkillLibrary(
    private val context: Context,
    private val dirs: SandboxDirs = SandboxDirs(context),
) {
    private val workRoot = checkNotNull(dirs.root.parentFile)
    private val workPath = "${dirs.root.name}/work"
    private val gate = dirs.gate
    private val files = HarnessSkillFiles(gate)

    data class Installed(val skill: HarnessSkillFiles.Skill, val contents: HarnessSkillFiles.Snapshot)

    class Review internal constructor(
        val scope: WorkspaceKey?,
        val skill: HarnessSkillFiles.Skill,
        val before: HarnessSkillFiles.Snapshot?,
        val after: HarnessSkillFiles.Snapshot,
        internal val staging: File,
        internal val parent: String,
    ) : Closeable {
        val changes = HarnessSkillFiles.changes(before, after)
        override fun close() { staging.deleteRecursively() }
    }

    suspend fun list(scope: WorkspaceKey?): List<String> {
        if (scope == null) return withContext(Dispatchers.IO) { DshHomeStores.get(context).listSkills() }
        return access(scope) { root, parent ->
            roots(parent).flatMap { path ->
                gate.entries(root, path).mapNotNull { (name, kind) ->
                    name.takeIf {
                        kind == FdStat.Kind.DIR && HarnessSkillFiles.validName(name) &&
                            gate.entries(root, "$path/$name").any { it.first == HarnessSkillFiles.MANIFEST && it.second == FdStat.Kind.FILE }
                    }
                }
            }.distinct().sorted()
        }
    }

    suspend fun installed(scope: WorkspaceKey?, name: String): Installed {
        require(HarnessSkillFiles.validName(name))
        if (scope == null) {
            val snapshot = withContext(Dispatchers.IO) { globalSnapshot(name) }
                ?: throw IOException("The skill is missing.")
            return Installed(HarnessSkillFiles.metadata(snapshot.markdown), snapshot)
        }
        return access(scope) { root, parent ->
            val location = locate(root, parent, name)
            val snapshot = files.snapshot(root, "$location/$name")
            Installed(HarnessSkillFiles.metadata(snapshot.markdown), snapshot)
        }
    }

    suspend fun prepareImport(scope: WorkspaceKey?, uri: Uri): Review = stage(scope, unpack = { staging ->
        val archive = File(staging.parentFile, "bundle.zip")
        val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the selected ZIP.")
        stream.use { input ->
            archive.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                var count = input.read(buffer)
                while (count >= 0) {
                    total += count
                    require(total <= HarnessSkillFiles.MAX_BYTES) { "The ZIP exceeds 256 MiB." }
                    output.write(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
        }
        try {
            files.extract(archive, staging)
        } finally {
            archive.delete()
        }
    })

    suspend fun prepareNew(scope: WorkspaceKey?, markdown: String): Review = stage(scope, unpack = { staging ->
        val skill = HarnessSkillFiles.metadata(markdown)
        gate.replace(staging, HarnessSkillFiles.MANIFEST, markdown.toByteArray())
        skill
    })

    suspend fun prepareEdit(
        scope: WorkspaceKey?, original: Installed, markdown: String,
    ): Review {
        val skill = HarnessSkillFiles.metadata(markdown)
        require(skill.name == original.skill.name) { "The skill name cannot change while editing." }
        if (scope == null) {
            return stage(scope, expected = original.contents, editGlobal = { staging ->
                val store = DshHomeStores.get(context)
                val content = store.readSkill(skill.name) ?: throw IOException("The skill is missing.")
                val before = snapshotOf(content)
                if (before != original.contents) throw Changed()
                for ((path, entry) in original.contents.entries) {
                    if (entry.directory) {
                        gate.mkdirs(staging, path)
                        continue
                    }
                    gate.createNew(staging, path).use { target ->
                        target.output().use { output ->
                            if (path == HarnessSkillFiles.MANIFEST) output.write(markdown.toByteArray())
                            else output.write(content.files[path] ?: throw IOException("The skill file is missing."))
                        }
                        target.setExecuteBits(entry.executeBits)
                    }
                }
                skill
            })
        }
        return stage(scope, expected = original.contents, editProject = { staging, location ->
            val (root, parent) = location
            val found = locate(root, parent, skill.name)
            assertReviewed(root, found, skill.name, original.contents)
            files.copyForEdit(root, "$found/${skill.name}", original.contents, staging, markdown)
            skill
        })
    }

    suspend fun confirm(draft: Review) {
        if (draft.scope == null) {
            val store = withContext(Dispatchers.IO) { DshHomeStores.get(context) }
            val before = withContext(Dispatchers.IO) { globalSnapshot(draft.skill.name) }
            if (before != draft.before) throw Changed()
            if (files.snapshot(draft.staging, "skill") != draft.after) throw Changed()
            if (draft.changes.isEmpty()) return
            val contents = LinkedHashMap<String, ByteArray>()
            val modes = LinkedHashMap<String, Int>()
            val directories = LinkedHashMap<String, Int>()
            for ((path, entry) in draft.after.entries) {
                if (entry.directory) {
                    directories[path] = 0b111101101
                } else {
                    val bytes = gate.openRead(draft.staging, "skill/$path").use { file ->
                        if (file.size > HarnessSkillFiles.MAX_BYTES) throw IOException("The skill file is too large.")
                        file.read(0, file.size.toInt())
                    }
                    contents[path] = bytes
                    modes[path] = 0b110100100 or (entry.executeBits and 0b001001001)
                }
            }
            withContext(Dispatchers.IO) { store.publishSkill(draft.skill.name, contents, modes, directories) }
            return
        }
        access(draft.scope) { root, parent ->
            val name = draft.skill.name
            val location = locate(root, parent, name)
            if (location != draft.parent) throw Changed()
            val relative = "$location/$name"
            assertReviewed(root, location, name, draft.before)
            if (files.snapshot(draft.staging, "skill") != draft.after) throw Changed()
            if (draft.changes.isEmpty()) return@access
            val previous = previous(location, name)
            if (draft.before != null) gate.moveDirectory(root, relative, root, previous)
            try {
                gate.moveDirectory(draft.staging, "skill", root, relative)
            } catch (failure: Exception) {
                try {
                    recover(root, location)
                } catch (recovery: Exception) {
                    failure.addSuppressed(recovery)
                }
                throw failure
            }
            // The replacement is already visible. If cleanup is interrupted, recover() finishes it.
            runCatching { gate.deleteTree(root, previous) }
            Unit
        }
    }

    /** Roll back a publication interrupted by process death before opening the DSH host. */
    suspend fun recoverForHost() = withContext(Dispatchers.IO) {
        DshHomeStores.get(context).recoverSkills()
        synchronized(publication) {
            for ((name, kind) in gate.entries(workRoot, workPath)) {
                if (kind != FdStat.Kind.DIR) continue
                roots("$workPath/$name/.dsh/skills").forEach { runCatching { recover(workRoot, it) } }
            }
        }
    }

    private suspend fun globalSnapshot(name: String): HarnessSkillFiles.Snapshot? {
        val content = DshHomeStores.get(context).readSkill(name) ?: return null
        return snapshotOf(content)
    }

    private fun snapshotOf(content: DshSkillContent): HarnessSkillFiles.Snapshot {
        val entries = sortedMapOf<String, HarnessSkillFiles.Entry>()
        for ((path, _) in content.directories) entries[path] = HarnessSkillFiles.Entry(directory = true)
        for ((path, bytes) in content.files) {
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            entries[path] = HarnessSkillFiles.Entry(
                directory = false, sha256 = hash,
                executeBits = (content.modes[path] ?: 0) and 0b001001001,
            )
        }
        val markdownBytes = content.files[HarnessSkillFiles.MANIFEST]
            ?: throw IOException("The skill has no ${HarnessSkillFiles.MANIFEST}.")
        if (markdownBytes.size > 256 * 1024) throw IOException("SKILL.md is too large.")
        val markdown = markdownBytes.decodeToString()
        return HarnessSkillFiles.Snapshot(entries, markdown)
    }

    private suspend fun stage(
        scope: WorkspaceKey?,
        expected: HarnessSkillFiles.Snapshot? = null,
        unpack: ((File) -> HarnessSkillFiles.Skill)? = null,
        editProject: ((File, Pair<File, String>) -> HarnessSkillFiles.Skill)? = null,
        editGlobal: (suspend (File) -> HarnessSkillFiles.Skill)? = null,
    ): Review = withContext(Dispatchers.IO) {
        val tmp = Files.createTempDirectory(context.cacheDir.toPath(), "dsh-skill-review-").toFile()
        try {
            gate.mkdirs(tmp, "skill")
            val staging = File(tmp, "skill")
            val imported = unpack?.invoke(staging)
            if (scope == null) {
                val skill = imported ?: checkNotNull(editGlobal)(staging)
                val before = globalSnapshot(skill.name)
                if (expected != null && expected != before) throw Changed()
                Review(null, skill, before, files.snapshot(tmp, "skill"), tmp, GLOBAL_PARENT)
            } else {
                access(scope) { root, parent ->
                    val skill = imported ?: checkNotNull(editProject)(staging, root to parent)
                    val location = locate(root, parent, skill.name)
                    val before = current(root, location, skill.name)
                    if (expected != null && expected != before) throw Changed()
                    Review(scope, skill, before, files.snapshot(tmp, "skill"), tmp, location)
                }
            }
        } catch (failure: Throwable) {
            tmp.deleteRecursively()
            throw failure
        }
    }

    private suspend fun <T> access(scope: WorkspaceKey?, block: (File, String) -> T): T = withContext(Dispatchers.IO) {
        checkNotNull(scope) { "Global skills use the DSH store." }
        dirs.tree.shared {
            synchronized(publication) {
                val root = workRoot
                val parent = "$workPath/${dirs.workspace(scope).name}/.dsh/skills"
                roots(parent).forEach { recover(root, it) }
                block(root, parent)
            }
        }
    }

    private fun current(root: File, parent: String, name: String): HarnessSkillFiles.Snapshot? {
        val kind = gate.entries(root, parent).firstOrNull { it.first == name }?.second ?: return null
        if (kind != FdStat.Kind.DIR) throw IOException("The skill destination is unavailable.")
        return files.snapshot(root, "$parent/$name")
    }

    private fun assertReviewed(root: File, parent: String, name: String, expected: HarnessSkillFiles.Snapshot?) {
        if (current(root, parent, name) != expected) throw Changed()
    }

    private fun roots(parent: String): List<String> = if (parent.endsWith("/.dsh/skills")) {
        listOf(parent, parent.removeSuffix("/.dsh/skills") + "/.agents/skills")
    } else listOf(parent)

    private fun locate(root: File, parent: String, name: String): String =
        roots(parent).firstOrNull { path -> gate.entries(root, path).any { it.first == name } } ?: parent

    private fun previous(parent: String, name: String): String =
        "${parent.substringBeforeLast('/')}/$PREVIOUS$name"

    private fun recover(root: File, parent: String) {
        val storage = parent.substringBeforeLast('/')
        for ((entry, kind) in gate.entries(root, storage)) {
            val name = entry.removePrefix(PREVIOUS)
            if (entry == name || !HarnessSkillFiles.validName(name) || kind != FdStat.Kind.DIR) continue
            val installed = gate.entries(root, parent).any { it.first == name }
            if (installed) gate.deleteTree(root, "$storage/$entry")
            else gate.moveDirectory(root, "$storage/$entry", root, "$parent/$name")
        }
    }

    class Changed : IOException("The installed skill changed while this draft was open. Reopen it and review again.")

    companion object {
        private val publication = Any()
        private const val PREVIOUS = ".deck-skill-previous-"
        private const val GLOBAL_PARENT = "skills"
    }
}
