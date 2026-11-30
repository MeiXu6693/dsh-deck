package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.workspace.FdStat
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32
import org.apache.commons.compress.archivers.zip.ZipFile
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/** Reads packages into private staging. Publication is a separate, user-approved operation. */
class HarnessSkillFiles(private val gate: WorkspaceFileGate) {
    data class Skill(val name: String, val description: String)
    data class Entry(val directory: Boolean, val sha256: String = "", val executeBits: Int = 0)
    data class Snapshot(val entries: Map<String, Entry>, val markdown: String)
    data class Change(val path: String, val before: Entry?, val after: Entry?)

    fun extract(archive: File, staging: File): Skill {
        ZipFile.builder().setPath(archive.toPath()).get().use { zip ->
            val entries = zip.entries.asSequence().take(MAX_ENTRIES + 1).toList()
            require(entries.size <= MAX_ENTRIES) { "Too many files in the skill package." }
            val paths = entries.map { entry -> archivePath(entry.name, entry.isDirectory) }
            require(paths.toSet().size == paths.size) { "The skill package contains duplicate paths." }
            val manifest = paths.filter { it == MANIFEST || it.endsWith("/$MANIFEST") && it.count { ch -> ch == '/' } == 1 }
            val rootManifest = if (MANIFEST in manifest) MANIFEST else manifest.singleOrNull()
            require(rootManifest != null) { "Choose a ZIP containing one skill directory with a SKILL.md." }
            val prefix = rootManifest.removeSuffix(MANIFEST)
            var unpacked = 0L
            for ((index, entry) in entries.withIndex()) {
                val path = paths[index]
                require(path.startsWith(prefix)) { "The ZIP contains files outside the skill directory." }
                val relative = path.removePrefix(prefix).trimEnd('/')
                val type = entry.unixMode and 0xF000
                require(zip.canReadEntryData(entry) && type in
                    (if (entry.isDirectory) setOf(0, 0x4000) else setOf(0, 0x8000))) {
                    "The skill package contains an unsupported entry: $path"
                }
                if (entry.isDirectory) {
                    if (relative.isNotEmpty()) gate.mkdirs(staging, relative)
                    continue
                }
                val crc = CRC32()
                gate.createNew(staging, relative).use { file ->
                    zip.getInputStream(entry).use { input ->
                        file.output().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var count = input.read(buffer)
                            while (count >= 0) {
                                unpacked += count
                                require(unpacked <= MAX_BYTES) { "The expanded skill package is too large." }
                                crc.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                                count = input.read(buffer)
                            }
                        }
                    }
                    require(crc.value == entry.crc) { "A file in the skill package has an invalid checksum: $path" }
                    file.setExecuteBits(entry.unixMode)
                }
            }
            val skill = metadata(readMarkdown(staging, MANIFEST))
            require(prefix.isEmpty() || prefix == "${skill.name}/") { "The folder name must match the skill name." }
            return skill
        }
    }

    fun readMarkdown(root: File, path: String): String = gate.openRead(root, path).use { file ->
        val stored = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        file.input().use { stream ->
            var count = stream.read(buffer)
            while (count >= 0) {
                require(stored.size() + count <= MAX_MARKDOWN_BYTES) { "SKILL.md is too large." }
                stored.write(buffer, 0, count)
                count = stream.read(buffer)
            }
        }
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(stored.toByteArray())).toString()
    }

    fun snapshot(root: File, directory: String): Snapshot {
        val entries = sortedMapOf<String, Entry>()
        var bytes = 0L
        fun scan(path: String, relative: String, depth: Int) {
            require(depth <= MAX_DEPTH) { "The skill directory has too many nested folders." }
            for ((name, kind) in gate.entries(root, path)) {
                val child = "$path/$name"
                val key = if (relative.isEmpty()) name else "$relative/$name"
                require(entries.size < MAX_ENTRIES) { "Too many files in the skill directory." }
                when (kind) {
                    FdStat.Kind.DIR -> {
                        entries[key] = Entry(directory = true)
                        scan(child, key, depth + 1)
                    }
                    FdStat.Kind.FILE -> gate.openRead(root, child).use { file ->
                        val hash = MessageDigest.getInstance("SHA-256")
                        file.input().use { stream ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var count = stream.read(buffer)
                            while (count >= 0) {
                                bytes += count
                                require(bytes <= MAX_BYTES) { "The skill directory is too large." }
                                hash.update(buffer, 0, count)
                                count = stream.read(buffer)
                            }
                        }
                        entries[key] = Entry(false, hash.digest().joinToString("") { "%02x".format(it) }, file.executeBits)
                    }
                    else -> throw IOException("Unsupported file in the skill directory: $key")
                }
            }
        }
        scan(directory, "", 0)
        return Snapshot(entries, readMarkdown(root, "$directory/$MANIFEST"))
    }

    fun copyForEdit(root: File, directory: String, snapshot: Snapshot, staging: File, markdown: String) {
        for ((path, entry) in snapshot.entries) {
            if (entry.directory) {
                gate.mkdirs(staging, path)
                continue
            }
            gate.createNew(staging, path).use { target ->
                target.output().use { output ->
                    if (path == MANIFEST) output.write(markdown.toByteArray())
                    else gate.openRead(root, "$directory/$path").use { it.input().copyTo(output) }
                }
                target.setExecuteBits(entry.executeBits)
            }
        }
    }

    private fun archivePath(name: String, directory: Boolean): String {
        val path = if (directory) name.removeSuffix("/") else name
        val parts = path.split('/')
        require(name.length <= 4096 && parts.size <= MAX_DEPTH && '\\' !in name && ':' !in name &&
            parts.all { it.isNotEmpty() && it.length <= 255 && it != "." && it != ".." && it.none { ch -> ch.isISOControl() } }) {
            "The skill package contains an invalid file path."
        }
        return if (directory) "$path/" else path
    }

    companion object {
        const val MANIFEST = "SKILL.md"
        const val MAX_BYTES = 256L * 1024 * 1024
        private const val MAX_ENTRIES = 4096
        private const val MAX_DEPTH = 32
        private const val MAX_MARKDOWN_BYTES = 256 * 1024
        private val skillName = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        fun validName(name: String): Boolean = name.length in 1..64 && skillName.matches(name)

        fun metadata(markdown: String): Skill {
            val lines = markdown.removePrefix("\uFEFF").lineSequence().iterator()
            require(lines.hasNext() && lines.next() == "---") { "SKILL.md needs YAML frontmatter." }
            val header = StringBuilder()
            var closed = false
            while (lines.hasNext()) {
                val line = lines.next()
                if (line.trimEnd() == "---") {
                    closed = true
                    break
                }
                header.appendLine(line)
            }
            require(closed) { "SKILL.md is missing its closing frontmatter delimiter." }
            val options = LoaderOptions().apply {
                isAllowDuplicateKeys = false
                maxAliasesForCollections = 0
                nestingDepthLimit = 16
            }
            val fields = Yaml(SafeConstructor(options)).load<Any>(header.toString()) as? Map<*, *>
            val name = fields?.get("name") as? String
            val description = fields?.get("description") as? String
            require(name != null && validName(name)) { "SKILL.md has an invalid skill name." }
            require(description != null && description.isNotBlank() && description.length <= 1024) {
                "SKILL.md needs a description of at most 1024 characters."
            }
            return Skill(name, description)
        }

        fun changes(before: Snapshot?, after: Snapshot): List<Change> {
            val old = before?.entries.orEmpty()
            return (old.keys + after.entries.keys).sorted().mapNotNull { path ->
                val from = old[path]
                val to = after.entries[path]
                if (from == to) null else Change(path, from, to)
            }
        }
    }
}
