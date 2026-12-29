package com.meixu6693.dshdeck.chat

import com.meixu6693.dshdeck.cap.sandbox.sessionFiles
import android.content.Context
import com.meixu6693.dshdeck.core.agent.Turn
import com.meixu6693.dshdeck.core.chat.GeneratedAudio
import com.meixu6693.dshdeck.core.chat.GeneratedPhoto
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.LinkOption
import java.util.UUID

/** 每个对话一个小 JSON 文件,放在 App 私有目录;重启后仍在。 */
class ConversationStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val readConversation: (File) -> String = { it.readText() },
) {
    constructor(context: Context) : this(File(context.sessionFiles, "conversations"))

    fun newConversation(): String = UUID.randomUUID().toString()

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 写入、更新或删除的对话编号。悬浮窗收到后刷新对应卡片。 */
    val changes: SharedFlow<String> = _changes.asSharedFlow()

    private val _deletions = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 删掉的对话编号:[delete] 时发一次([changes] 也照发)。悬浮胶囊据此拿掉这个对话刚结束的任务、卡片不再接着它。 */
    val deletions: SharedFlow<String> = _deletions.asSharedFlow()

    /** 本机对话按更新时间倒序排列。没有标题时使用第一条消息。 */
    fun list(): List<ConversationSummary> = listPage(0, Int.MAX_VALUE)

    /** 尚未保存首轮的活动对话排在前面，与磁盘上的对话共用一套分页。 */
    @Synchronized
    fun listPage(
        offset: Int,
        limit: Int,
        pending: List<ConversationSummary> = emptyList(),
    ): List<ConversationSummary> {
        val unsaved = pending.asSequence()
            .filter { index(file(it.id))?.first == null }
        val saved = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .map { it to it.lastModified() }
            .sortedWith(compareByDescending<Pair<File, Long>> { it.second }.thenBy { it.first.name })
            .asSequence().mapNotNull { (f, updatedAt) ->
                val index = index(f) ?: return@mapNotNull null
                val first = index.first ?: return@mapNotNull null
                val id = f.nameWithoutExtension
                ConversationSummary(id, title(id) ?: first, updatedAt, projectId(id), index.count)
            }
        return (unsaved + saved).drop(offset).take(limit).toList()
    }

    private data class MessageIndex(val modified: Long, val size: Long, val first: String?, val count: Int)
    private val indexes = mutableMapOf<String, MessageIndex>()

    /** 只取标题回退值和轮数。列表不构造 Turn，也不解码文件和媒体。 */
    private fun index(f: File): MessageIndex? {
        if (!f.isFile) return null
        val modified = f.lastModified()
        val size = f.length()
        indexes[f.name]?.let { if (it.modified == modified && it.size == size) return it }
        val texts = mapRecords(f) { _, userText, _ -> userText }.orEmpty()
        return MessageIndex(modified, size, texts.firstOrNull(), texts.size).also { indexes[f.name] = it }
    }

    /** 定时任务记录的对话标题;没有、读不到为 null。标题放在对话文件旁边的 `.title` 文件里,不动对话文件的格式。 */
    @Synchronized
    fun title(conversationId: String): String? =
        runCatching { titleFile(conversationId).takeIf { it.isFile }?.readText()?.trim() }.getOrNull()?.takeIf(String::isNotEmpty)

    /**
     * 删掉过的对话。删之后才到的「补写」(后台起好的标题、任务收尾后补的结局和交代)不再把它写回来;
     * 再往里存进一轮([append])就是重新开始用这个编号,从这里拿掉。只记在进程里。
     */
    private val deleted = mutableSetOf<String>()

    /**
     * 删掉一个对话存下的一切:对话文件、标题、项目关联,以及写到一半的临时文件和挪到一边的损坏文件。
     * 删了什么都发一次 [changes] 和 [deletions]。
     * 对话的工作区、定时任务、在跑的任务不归这里管,见 [ConversationDeleter]。
     */
    @Synchronized
    fun delete(conversationId: String) {
        val main = file(conversationId).name
        val metadata = setOf(titleFile(conversationId).name,
            projectFile(conversationId).name, projectFile(conversationId).name + ".tmp")
        val files = dir.listFiles { f -> f.name == main || f.name.startsWith("$main.") || f.name in metadata }
            ?: if (Files.notExists(dir.toPath())) emptyArray() else throw IOException("Cannot list conversation files")
        // Leave the history in place if any of its companion files cannot be removed.
        files.sortedBy { it.name == main }.forEach { file ->
            val path = file.toPath()
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw IOException("Unexpected conversation directory: ${file.name}")
            Files.deleteIfExists(path)
        }
        deleted += safe(conversationId)
        indexes.remove(main)
        _changes.tryEmit(conversationId)
        _deletions.tryEmit(conversationId)
    }

    /** 仅在初次关联定时任务时写入标题。 */
    @Synchronized
    fun setTitle(conversationId: String, title: String): Boolean {
        if (title(conversationId) != null) return false
        val t = title.trim()
        if (t.isEmpty() || safe(conversationId) in deleted) return false
        dir.mkdirs()
        val ok = runCatching { titleFile(conversationId).writeText(t) }.isSuccess
        if (ok) _changes.tryEmit(conversationId)
        return ok
    }

    /**
     * 这个对话所属的项目;没有、读不到、id 不合法为 null。放在 `<id>.project` 里。
     * 项目被删后如果旁文件意外还在,调用方经 [WorkspaceResolver] 核对后再用。
     */
    @Synchronized
    fun projectId(conversationId: String): String? =
        runCatching { projectFile(conversationId).takeIf { it.isFile }?.readText()?.trim() }
            .getOrNull()?.takeIf(ProjectStore::isValidId)

    /** 绑定对话所属的项目;null 表示解除绑定(删掉旁文件)。删掉的对话或非法项目编号不动。写进去了返回 true。 */
    @Synchronized
    fun setProject(conversationId: String, projectId: String?): Boolean {
        if (safe(conversationId) in deleted) return false
        val f = projectFile(conversationId)
        if (projectId == null) {
            val existed = f.exists()
            val ok = !existed || f.delete()
            if (existed && ok) _changes.tryEmit(conversationId)
            return ok
        }
        if (!ProjectStore.isValidId(projectId)) return false
        dir.mkdirs()
        val tmp = File(dir, "${f.name}.tmp")
        val ok = runCatching {
            tmp.writeText(projectId)
            try {
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (!tmp.renameTo(f)) {
                    f.writeText(projectId)
                    tmp.delete()
                }
            }
        }.isSuccess
        if (ok) _changes.tryEmit(conversationId)
        return ok
    }

    /** 文件损坏时当作空对话,不让它挡住新任务。 */
    @Synchronized
    fun turns(conversationId: String): List<Turn> = records(conversationId).map { it.first }

    /** 这个对话存过内容(有对话文件);空编号、读不到为 false。 */
    @Synchronized
    fun exists(conversationId: String): Boolean = file(conversationId).isFile

    /** 每一轮连同这一轮导出的文件(文件卡片)。 */
    @Synchronized
    fun records(conversationId: String): List<Pair<Turn, List<SharedFile>>> {
        val f = file(conversationId)
        if (!f.isFile) return emptyList()
        return read(f).orEmpty()
    }

    /** 列表和详情按相同规则跳过不完整的轮次。文件损坏时返回 null。 */
    private inline fun <T : Any> mapRecords(f: File, transform: (JsonObject, String, String) -> T): List<T>? = try {
        (Json.parseToJsonElement(readConversation(f)) as? JsonArray)?.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val text = str(o, "userText") ?: return@mapNotNull null
            val status = str(o, "status") ?: return@mapNotNull null
            transform(o, text, status)
        }
    } catch (_: SerializationException) {
        null
    }

    private fun read(f: File): List<Pair<Turn, List<SharedFile>>>? =
        mapRecords(f) { o, text, status ->
            fun field(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val turn = Turn(
                text, field("outcome").orEmpty(), status, field("note"), field("runId"),
                unconfirmed = (o["unconfirmed"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                result = field("result"),
                steers = (o["steers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                interruptedReplies = (o["interruptedReplies"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyList(),
                finishedReplies = (o["finishedReplies"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyList(),
                groups = (o["groups"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                atMs = field("atMs")?.toLongOrNull(),
                audios = objects(o, "audios").mapNotNull(::audioOf),
                photos = objects(o, "photos").mapNotNull(::photoOf),
                verified = field("verified")?.toBooleanStrictOrNull(),
                remoteTaskId = field("remoteTaskId"),
                outcomeSystemType = field("outcomeSystemType"),
            )
            turn to (o["files"] as? JsonArray).orEmpty().mapNotNull(::fileOf)
        }

    private fun fileOf(e: kotlinx.serialization.json.JsonElement): SharedFile? {
        val o = e as? JsonObject ?: return null
        fun field(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        return SharedFile(field("name") ?: return null, field("size")?.toLongOrNull() ?: 0, field("savedAs").orEmpty(), field("uri").orEmpty(), field("sha256"))
    }

    private fun audioOf(o: JsonObject): GeneratedAudio? {
        val path = str(o, "path") ?: return null
        return GeneratedAudio(path, str(o, "durationMs")?.toLongOrNull(), str(o, "text"), str(o, "atMs")?.toLongOrNull())
    }

    private fun photoOf(o: JsonObject): GeneratedPhoto? {
        val path = str(o, "path") ?: return null
        return GeneratedPhoto(path, str(o, "width")?.toIntOrNull() ?: 0, str(o, "height")?.toIntOrNull() ?: 0, str(o, "prompt"), str(o, "atMs")?.toLongOrNull())
    }

    @Synchronized
    fun append(conversationId: String, turn: Turn, files: List<SharedFile> = emptyList()) {
        deleted -= safe(conversationId)
        val f = file(conversationId)
        val prior = if (f.isFile) read(f) else emptyList()
        if (prior == null) {
            // 损坏的文件挪到一边留着,不拿新内容覆盖掉
            f.renameTo(File(dir, "${f.name}.corrupt-${System.currentTimeMillis()}"))
        }
        // 新的一轮记下存进来的时刻;恢复时保留已有时间戳
        val stored = if (turn.atMs == null) turn.copy(atMs = clock()) else turn
        write(conversationId, prior.orEmpty() + (stored to files))
    }

    /** 改运行编号为 [runId] 的那一轮(任务结束后补上结果);找不到就不动。 */
    @Synchronized
    fun updateTurn(conversationId: String, runId: String, transform: (Turn) -> Turn) {
        val f = file(conversationId)
        if (!f.isFile) return
        val records = read(f) ?: return
        if (records.none { it.first.runId == runId }) return
        write(conversationId, records.map { (t, fs) -> (if (t.runId == runId) transform(t) else t) to fs })
    }

    private fun write(conversationId: String, all: List<Pair<Turn, List<SharedFile>>>) {
        dir.mkdirs()
        val json = JsonArray(all.map { (it, fs) ->
            buildJsonObject {
                put("userText", it.userText); put("outcome", it.outcome); put("status", it.status)
                it.note?.let { n -> put("note", n) }; it.runId?.let { r -> put("runId", r) }; it.result?.let { r -> put("result", r) }
                it.verified?.let { v -> put("verified", v) }
                it.remoteTaskId?.let { id -> put("remoteTaskId", id) }
                it.outcomeSystemType?.let { type -> put("outcomeSystemType", type) }
                if (it.unconfirmed.isNotEmpty()) put("unconfirmed", JsonArray(it.unconfirmed.map(::JsonPrimitive)))
                if (it.steers.isNotEmpty()) put("steers", JsonArray(it.steers.map(::JsonPrimitive)))
                if (it.interruptedReplies.any(String::isNotEmpty)) put("interruptedReplies", JsonArray(it.interruptedReplies.map(::JsonPrimitive)))
                if (it.finishedReplies.any(String::isNotEmpty)) put("finishedReplies", JsonArray(it.finishedReplies.map(::JsonPrimitive)))
                if (it.groups.isNotEmpty()) put("groups", JsonArray(it.groups.map(::JsonPrimitive)))
                it.atMs?.let { t -> put("atMs", t) }
                if (it.audios.isNotEmpty()) put("audios", JsonArray(it.audios.map { a ->
                    buildJsonObject {
                        put("path", a.path); a.durationMs?.let { d -> put("durationMs", d) }
                        a.text?.let { t -> put("text", t) }; a.atMs?.let { t -> put("atMs", t) }
                    }
                }))
                if (it.photos.isNotEmpty()) put("photos", JsonArray(it.photos.map { p ->
                    buildJsonObject {
                        put("path", p.path); put("width", p.width); put("height", p.height)
                        p.prompt?.let { text -> put("prompt", text) }
                        p.atMs?.let { t -> put("atMs", t) }
                    }
                }))
                if (fs.isNotEmpty()) put("files", JsonArray(fs.map { f ->
                    buildJsonObject {
                        put("name", f.name); put("size", f.size); put("savedAs", f.savedAs); put("uri", f.uri)
                        f.sha256?.let { put("sha256", it) }
                    }
                }))
            }
        })
        // 先写临时文件再改名,写到一半被杀不会留下半个文件
        val tmp = File(dir, "${file(conversationId).name}.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file(conversationId))) {
            file(conversationId).writeText(json.toString())
            tmp.delete()
        }
        indexes.remove(file(conversationId).name)
        _changes.tryEmit(conversationId)
    }

    private fun objects(o: JsonObject, k: String) = (o[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        /** App 进程里共用的那一份(读写都在它的锁里串行)。 */
        fun shared(context: Context): ConversationStore = (context.applicationContext as com.meixu6693.dshdeck.DeckApp).conversations
    }

    // id 来自 newConversation 或外部传入,只留安全字符,免得拼出目录外的路径
    private fun file(id: String) = File(dir, "${safe(id)}.json")
    private fun titleFile(id: String) = File(dir, "${safe(id)}.title")
    private fun projectFile(id: String) = File(dir, "${safe(id)}.project")
    private fun safe(id: String) = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
}

data class ConversationSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    /** 所属项目编号;独立对话为 null。 */
    val projectId: String? = null,
    /** 已写入的有效轮数，不包含尚未落盘的任务。 */
    val turnCount: Int = 0,
)
