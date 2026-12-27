package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.sessionPreferences
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 把 Deck 的会话归档 / 置顶同步给 DSH。
 *
 * DSH 的 workspace 注册表里存着归档集合和置顶集合（`archiveSession` / `unarchiveSession` /
 * `pinSession` / `unpinSession`），DSH Web 端的同名操作改的就是它们；Deck 只写本地对话记录，
 * 不同步的话 DSH 里同一个 session 的状态对不上。
 *
 * DSH 没就绪（运行时没装、沙箱没起、宿主连不上）时不会把意图丢掉：先记在本地，
 * 等下次 DSH 能用了再补发——每次归档 / 置顶操作、每一轮 Harness 任务结束后都会再试一遍。
 * 补发是静默的（失败只记日志），不弹提示。
 */
internal object HarnessSessionSync {
    private const val TAG = "HarnessSessionSync"
    private const val PREFS = "harness-session-sync"
    private const val PREFIX = "s:"
    private const val TITLE_PREFIX = "t:"
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    /** 一个会话还想让 DSH 变成的样子；为 null 的字段表示这次不改。 */
    @Serializable
    private data class Pending(val archived: Boolean? = null, val pinned: Boolean? = null)

    /**
     * 先记下这批会话要怎么改，再尝试同步给 DSH；DSH 不可用时留到下次。
     * 只对真正走 DSH 的会话生效（Harness 工作区，或单条对话选了 Harness 引擎）。
     */
    suspend fun update(
        context: Context,
        conversationIds: Collection<String>,
        archived: Boolean? = null,
        pinned: Boolean? = null,
    ) {
        if (archived == null && pinned == null) return
        val sessions = resolve(context, conversationIds)
        if (sessions.isEmpty()) return
        enqueue(context, sessions, Pending(archived, pinned))
        flush(context)
    }

    /** 把还没同步成功的意图再试一遍；DSH 还是不能用就继续留着。 */
    suspend fun flush(context: Context) {
        val pending = synchronized(lock) { snapshot(context) }
        if (pending.isEmpty()) return
        val runtime = HarnessRuntime(context).active() ?: return
        val access = try {
            HarnessAccess.open(context, runtime)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Log.w(TAG, "DSH session sync skipped", failure)
            return
        }
        try {
            HarnessSdkSessionHost.get(context).withControl(access.sandbox, access.configuration) { control ->
                for ((session, change) in pending) {
                    val state = try {
                        control.setSessionState(session, change.archived, change.pinned)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        // 宿主断了就留着下次；这个会话的失败不挡别的会话。
                        Log.w(TAG, "DSH session sync failed for $session", failure)
                        continue
                    }
                    // Applied：写进去了；Unknown：DSH 里根本没有这个会话，留着也没意义。
                    if (state == HarnessHostControl.SessionState.Applied || state == HarnessHostControl.SessionState.Unknown) {
                        removeIfSame(context, session, change)
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Log.w(TAG, "DSH session sync unavailable", failure)
        }
    }

    /**
     * 记下改名意图。DSH 的标题只能在会话 resume 之后写（`session/title` 事件），
     * 所以这里只排队，等这个会话下一轮跑起来、agent 是 live 的再补（见 [applyPendingTitle]）。
     */
    fun updateTitle(context: Context, conversationId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        val sessions = resolve(context, listOf(conversationId))
        if (sessions.isEmpty()) return
        synchronized(lock) {
            val edit = prefs(context).edit()
            for (session in sessions) edit.putString(TITLE_PREFIX + session, trimmed)
            edit.commit()
        }
    }

    /**
     * 删除对话时调用：DSH 没有删除会话的接口，退而求其次把它在 DSH 侧归档（从列表里收起来）。
     * 必须在对话文件删掉之前调用——要按删除前的项目 / 工作区算出 DSH 会话编号。
     */
    fun markDeleted(context: Context, conversationIds: Collection<String>) {
        val sessions = resolve(context, conversationIds)
        if (sessions.isEmpty()) return
        enqueue(context, sessions, Pending(archived = true))
    }

    /** 会话刚 resume 起来（agent live）时调用：把排队中的标题写进 DSH。 */
    suspend fun applyPendingTitle(context: Context, control: HarnessHostControl, session: String) {
        val pending = synchronized(lock) { prefs(context).getString(TITLE_PREFIX + session, null) } ?: return
        val applied = try {
            control.setSessionTitle(session, pending)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Log.w(TAG, "DSH session title failed for $session", failure)
            return
        }
        if (applied) synchronized(lock) {
            val prefs = prefs(context)
            if (prefs.getString(TITLE_PREFIX + session, null) == pending) {
                prefs.edit().remove(TITLE_PREFIX + session).commit()
            }
        }
    }

    /** 对话编号 → DSH 会话编号；没走 DSH 的对话不参与同步。 */
    private fun resolve(context: Context, conversationIds: Collection<String>): List<String> {
        val app = context.applicationContext as? DeckApp ?: return emptyList()
        val settings = HarnessSettings(context)
        return conversationIds.mapNotNull { id ->
            val workspace = app.workspaceResolver.resolve(id)
            val project = (workspace as? WorkspaceKey.Project)?.let { app.projects.get(it.id) }
            if (project?.harness != true && !settings.selected(id)) return@mapNotNull null
            HarnessConversationLinks(context).session(id, workspace) ?: harnessSessionId(id, workspace)
        }.distinct()
    }

    private fun enqueue(context: Context, sessions: Collection<String>, change: Pending) {
        synchronized(lock) {
            val prefs = prefs(context)
            val edit = prefs.edit()
            for (session in sessions) {
                val old = read(prefs, session) ?: Pending()
                val merged = Pending(
                    archived = change.archived ?: old.archived,
                    pinned = change.pinned ?: old.pinned,
                )
                edit.putString(PREFIX + session, json.encodeToString(Pending.serializer(), merged))
            }
            edit.commit()
        }
    }

    private fun snapshot(context: Context): Map<String, Pending> {
        val prefs = prefs(context)
        val out = LinkedHashMap<String, Pending>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(PREFIX) || value !is String) continue
            val change = runCatching { json.decodeFromString(Pending.serializer(), value) }.getOrNull() ?: continue
            out[key.removePrefix(PREFIX)] = change
        }
        return out
    }

    private fun read(prefs: SharedPreferences, session: String): Pending? =
        prefs.getString(PREFIX + session, null)?.let {
            runCatching { json.decodeFromString(Pending.serializer(), it) }.getOrNull()
        }

    /** 只在待办还是刚才那份时清掉；期间用户又改了的话保留新的那份。 */
    private fun removeIfSame(context: Context, session: String, expected: Pending) {
        synchronized(lock) {
            val prefs = prefs(context)
            if (read(prefs, session) == expected) prefs.edit().remove(PREFIX + session).commit()
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.sessionPreferences(PREFS)
}
