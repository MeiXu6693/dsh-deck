package com.meixu6693.dshdeck.teach

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.core.assembly.knownToolNames
import com.meixu6693.dshdeck.core.assembly.knownTools
import com.meixu6693.dshdeck.core.learn.knowledge.FrontMatter
import com.meixu6693.dshdeck.core.learn.knowledge.GuideCatalog
import com.meixu6693.dshdeck.core.model.ChatModel
import com.meixu6693.dshdeck.core.model.ModelRole
import com.meixu6693.dshdeck.core.learn.skills.PersonalSkill
import com.meixu6693.dshdeck.core.learn.skills.PersonalSkills
import com.meixu6693.dshdeck.core.learn.teach.TeachDraft
import com.meixu6693.dshdeck.core.learn.teach.TeachObservation
import com.meixu6693.dshdeck.core.learn.teach.TeachPending
import com.meixu6693.dshdeck.core.learn.teach.TeachPhase
import com.meixu6693.dshdeck.core.learn.teach.TeachPublish
import com.meixu6693.dshdeck.core.learn.teach.TeachRecovery
import com.meixu6693.dshdeck.core.learn.teach.TeachRoute
import com.meixu6693.dshdeck.core.learn.teach.TeachSession
import com.meixu6693.dshdeck.core.learn.teach.TeachSkill
import com.meixu6693.dshdeck.core.learn.teach.TeachSummary
import com.meixu6693.dshdeck.core.learn.teach.TeachTrace
import com.meixu6693.dshdeck.core.learn.teach.TeachWatch
import com.meixu6693.dshdeck.core.learn.teach.teachGoalAccepted
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.harness.HarnessSkillLibrary
import com.meixu6693.dshdeck.harness.HarnessTeachDraft
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.modelFor
import com.meixu6693.dshdeck.task.TaskCenterState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TeachNotice { Busy, NoAccessibility, NeedGoal, SecretGoal, DraftFailed, NoSteps, SecretNote, NoVisibleStop, WatchLost }

data class TeachUi(
    val session: TeachSession? = null,
    val notice: TeachNotice? = null,
    /** 输入框里还没发出的字，只作预填，不会自己开始。 */
    val hint: String? = null,
    /** 整理好、等着用户收下的技能。 */
    val draft: PersonalSkill? = null,
    /** 被折叠掉、没有写进技能的人工步骤，只用于总结页说明。 */
    val folded: List<String> = emptyList(),
    /** 这次没有配置模型，技能由本机规则整理。 */
    val basic: Boolean = false,
    val acceptedName: String? = null,
    val saving: Boolean = false,
)

/**
 * 示范会话。只有 [TeachPhase.Recording] 会收下事件。
 * 进程起来时若上次停在采集或暂停，改成已停下，不继续采。
 */
class TeachRuntime(
    private val app: Context,
    private val tasks: TaskCenterState,
) {
    private val files = TeachFiles(app.filesDir)
    private val chip = TeachChip(onPause = { pause() }, onResume = { resume() }, onEnd = { end(); openReview() })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var session: TeachSession? = null
    /** 正在整理的那一次;用户丢弃或开始新的示范时作废,晚到的结果不许再写。 */
    private var work: Job? = null
    private var draft: PersonalSkill? = null
    private var nextHarnessTarget: String? = null
    private var nextHarnessOrigin: String? = null
    private var saving = false
    private var folded: List<String> = emptyList()
    private var basic = false
    private val _ui = MutableStateFlow(TeachUi())
    val ui: StateFlow<TeachUi> = _ui.asStateFlow()

    init {
        scope.launch {
            ScreenAccessibility.instance.collect { connected ->
                if (connected == null) interrupt()
            }
        }
    }

    fun recover() {
        val loaded = files.load() ?: return
        val next = TeachRecovery.afterLoad(loaded)
        val snapshot = synchronized(lock) {
            session = next
            if (next != loaded) files.save(next)
            next
        }
        when (next.phase) {
            TeachPhase.Drafting -> {
                publish(null)
                launchWork(snapshot)
            }
            TeachPhase.Reviewing -> scope.launch { restoreDraft(snapshot) }
            else -> publish(null)
        }
    }

    internal fun savedSkillFor(workspace: WorkspaceKey): String? = synchronized(lock) {
        val lesson = session ?: return@synchronized null
        if (lesson.phase == TeachPhase.Saved && lesson.harnessTarget.orEmpty().toWorkspace()?.let { it == workspace } != false) {
            lesson.acceptedSkill
        } else null
    }

    fun wantsEvents(): Boolean = synchronized(lock) { session?.phase?.collects() == true }

    fun blocksTasks(): Boolean = synchronized(lock) { session?.phase?.blocksTasks() == true }

    fun offer(event: TeachObservation) {
        synchronized(lock) {
            val cur = session ?: return
            val next = TeachTrace.reduce(cur, event, app.packageName)
            if (next === cur) return
            val grew = next.steps.size != cur.steps.size || next.phase != cur.phase || next.truncated != cur.truncated ||
                next.rawSteps.size != cur.rawSteps.size || next.rawTruncated != cur.rawTruncated
            session = next
            if (grew) files.save(next)
            publish(null)
        }
    }

    fun prefill(text: String?) {
        if (!BuildConfig.HARNESS_PRODUCT) {
            prefill(text, null)
            return
        }
        val deck = app.applicationContext as DeckApp
        val chat = deck.chat.ui.value
        val target = chat.projectId?.let(WorkspaceKey::Project)
            ?: chat.conversationId?.let(deck.workspaceResolver::resolve)
        prefill(text, target)
    }

    internal fun prefill(text: String?, workspace: WorkspaceKey?, origin: WorkspaceKey? = workspace) {
        val hint = text?.trim()?.takeIf { teachGoalAccepted(it) }
        synchronized(lock) {
            nextHarnessTarget = if (BuildConfig.HARNESS_PRODUCT) workspace?.wire.orEmpty() else null
            nextHarnessOrigin = origin?.wire.takeIf { BuildConfig.HARNESS_PRODUCT }
            _ui.value = _ui.value.copy(hint = hint)
        }
    }

    fun repeat(goal: String) {
        val (target, origin) = synchronized(lock) {
            if (saving) return
            session?.harnessTarget?.toWorkspace() to session?.harnessOrigin?.toWorkspace()
        }
        discard()
        prefill(goal, target, origin)
    }

    fun start(goal: String): TeachNotice? {
        val clean = goal.trim()
        if (clean.isEmpty()) return fail(TeachNotice.NeedGoal)
        if (!teachGoalAccepted(clean)) return fail(TeachNotice.SecretGoal)
        if (busy()) return fail(TeachNotice.Busy)
        if (ScreenAccessibility.instance.value == null) return fail(TeachNotice.NoAccessibility)
        synchronized(lock) {
            val current = session
            if (current != null && current.phase != TeachPhase.Saved && current.phase != TeachPhase.Idle) return null
        }
        work?.cancel()
        if (!chip.show(TeachPhase.Recording)) return fail(TeachNotice.NoVisibleStop)
        synchronized(lock) {
            session = TeachSession(
                newId(), clean, TeachPhase.Recording, updatedAt = System.currentTimeMillis(),
                harnessTarget = if (BuildConfig.HARNESS_PRODUCT) nextHarnessTarget.orEmpty() else null,
                harnessOrigin = nextHarnessOrigin,
            )
            draft = null
            folded = emptyList()
            basic = false
            files.save(session!!)
            publish(null)
        }
        // 提示只作预填:这次的目标已经开始了,别再拿它去猜下一次的入口
        _ui.value = _ui.value.copy(hint = null)
        TeachNotifier.tryShow(app, TeachPhase.Recording)
        (app.applicationContext as? DeckApp)?.capsule?.yieldToTeaching()
        return null
    }

    fun pause() {
        setPhase(TeachPhase.Paused, TeachPhase.Recording)
        if (synchronized(lock) { session?.phase } == TeachPhase.Paused && !chip.show(TeachPhase.Paused)) loseWatch()
    }

    fun resume(): TeachNotice? {
        if (busy()) return fail(TeachNotice.Busy)
        if (ScreenAccessibility.instance.value == null) return fail(TeachNotice.NoAccessibility)
        synchronized(lock) {
            val cur = session ?: return TeachNotice.NeedGoal
            if (cur.phase != TeachPhase.Paused && cur.phase != TeachPhase.Interrupted) return null
        }
        if (!TeachWatch.allowsCollecting(chip.show(TeachPhase.Recording))) return fail(TeachNotice.NoVisibleStop)
        synchronized(lock) {
            val cur = session
            if (cur == null || (cur.phase != TeachPhase.Paused && cur.phase != TeachPhase.Interrupted)) {
                chip.hide()
                return if (cur == null) TeachNotice.NeedGoal else null
            }
            session = cur.copy(phase = TeachPhase.Recording, updatedAt = System.currentTimeMillis())
            files.save(session!!)
            publish(null)
        }
        TeachNotifier.tryShow(app, TeachPhase.Recording)
        return null
    }

    /** 做完了：立刻进入整理，不需要用户再点生成。 */
    fun end() {
        chip.hide()
        val snapshot = synchronized(lock) {
            val cur = session ?: return
            if (cur.phase != TeachPhase.Recording && cur.phase != TeachPhase.Paused && cur.phase != TeachPhase.Interrupted) return
            val finishingLabels = cur.rawSteps.lastOrNull()?.packageName?.let { pkg ->
                runCatching { TeachEvents.finishingLabels(pkg) }.getOrDefault(emptyList())
            }.orEmpty()
            val next = cur.copy(phase = TeachPhase.Drafting, updatedAt = System.currentTimeMillis(), finishingLabels = finishingLabels)
            session = next
            files.save(next)
            publish(null)
            next
        }
        TeachNotifier.cancel(app)
        launchWork(snapshot)
    }

    /** 整理失败或没看到操作后，再整理一次。 */
    fun retry() {
        val snapshot = synchronized(lock) {
            val cur = session ?: return
            if (cur.phase != TeachPhase.Reviewing || cur.draftId != null) return
            val next = cur.copy(phase = TeachPhase.Drafting, updatedAt = System.currentTimeMillis())
            session = next
            files.save(next)
            publish(null)
            next
        }
        launchWork(snapshot)
    }

    /** 用户看过总结后收下：这时技能才启用（试用）。 */
    fun accept(): TeachNotice? {
        val cur = synchronized(lock) { session?.takeIf { it.phase == TeachPhase.Reviewing } } ?: return null
        val id = cur.draftId ?: return fail(TeachNotice.DraftFailed)
        if (BuildConfig.HARNESS_PRODUCT) {
            saveHarnessSkill(cur, id)
            return null
        }
        val approved = runCatching { skills().approve(id) }.getOrNull() ?: return fail(TeachNotice.DraftFailed)
        synchronized(lock) { markSaved(cur, approved, harness = false) }
        return null
    }

    private fun saveHarnessSkill(current: TeachSession, id: String) {
        val pending = synchronized(lock) {
            if (saving || session?.id != current.id) return
            val ready = draft ?: return
            saving = true
            publish(null)
            ready
        }
        scope.launch(Dispatchers.IO) {
            try {
                val target = current.harnessTarget.orEmpty().toWorkspace()
                if (target is WorkspaceKey.Project) {
                    check((app.applicationContext as DeckApp).projects.get(target.id) != null)
                }
                val library = HarnessSkillLibrary(app)
                library.prepareNew(target, pending.markdown).use { review ->
                    // New lessons use unique names. A retry after process death may find the same saved files.
                    if (review.before != null && review.changes.isNotEmpty()) throw HarnessSkillLibrary.Changed()
                    library.confirm(review)
                }
                synchronized(lock) {
                    saving = false
                    markSaved(current, pending, harness = true)
                }
                runCatching { skills().reject(id) }
            } catch (cancelled: CancellationException) {
                synchronized(lock) { saving = false; publish(null) }
                throw cancelled
            } catch (_: Exception) {
                synchronized(lock) { saving = false; publish(TeachNotice.DraftFailed) }
            }
        }
    }

    private fun markSaved(current: TeachSession, approved: PersonalSkill, harness: Boolean) {
        val live = session?.takeIf { it.id == current.id } ?: return
        val label = (FrontMatter.parse(approved.markdown).first["display"] as? String)
            ?.takeIf { it.isNotBlank() } ?: approved.name
        val saved = live.copy(
            phase = TeachPhase.Saved, acceptedName = label, updatedAt = System.currentTimeMillis(),
            acceptedSkill = approved.name.takeIf { harness },
        )
        files.save(saved)
        session = saved
        publish(null)
    }

    private fun String.toWorkspace(): WorkspaceKey? = takeIf(String::isNotEmpty)?.let(WorkspaceKey::parse)

    fun discard() {
        if (synchronized(lock) { saving }) return
        chip.hide()
        work?.cancel()
        val rejected = synchronized(lock) {
            val id = session?.draftId
            session = null
            draft = null
            folded = emptyList()
            basic = false
            files.delete()
            publish(null)
            id
        }
        TeachNotifier.cancel(app)
        if (rejected != null) skills().reject(rejected)
    }

    /** 草稿被拒绝、删除或收下：轨迹不再需要。 */
    fun forget(skill: PersonalSkill) {
        val traceId = synchronized(lock) { session?.id ?: files.load()?.id } ?: return
        if (!TeachSkill.retiresTrace(skill, traceId)) return
        chip.hide()
        synchronized(lock) {
            if (session?.id == traceId) {
                session = null
                draft = null
                folded = emptyList()
                basic = false
                publish(null)
            }
            if (files.load()?.id == traceId) files.delete()
        }
    }

    private suspend fun summarize(snapshot: TeachSession) {
        val route = withContext(Dispatchers.IO) {
            try {
                foldRoute(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        } ?: return failDraft(snapshot, TeachNotice.DraftFailed)
        if (route.steps.none { it.kind != null }) return failDraft(snapshot, TeachNotice.NoSteps)
        val existing = withContext(Dispatchers.IO) { TeachPending.find(skills().drafts(), snapshot.id) }
        if (existing != null) {
            adoptDraft(snapshot, route, existing.first, TeachDraft.Result(existing.second, byModel = snapshot.byModel ?: false))
            return
        }
        val outcome = withContext(Dispatchers.IO) {
            TeachSummary.run(
                current = { isCurrent(snapshot) },
                build = { build(snapshot, route, if (BuildConfig.HARNESS_PRODUCT) null else model()) },
                store = { draftId, result -> commitDraft(snapshot, route, draftId, result) },
                newId = ::newId,
            )
        }
        if (outcome == TeachSummary.Outcome.Failed) failDraft(snapshot, TeachNotice.DraftFailed)
    }

    /** 现在还是不是这一次示范：用户已经丢弃、或已经开始了新的一次，晚到的整理结果就不能再写。 */
    private fun isCurrent(snapshot: TeachSession): Boolean = synchronized(lock) {
        val cur = session
        cur?.id == snapshot.id && cur.phase == TeachPhase.Drafting
    }

    /** 草稿上次已经写完、会话没来得及落盘：只补记会话，不再写一遍。 */
    private fun adoptDraft(snapshot: TeachSession, route: TeachRoute, draftId: String, result: TeachDraft.Result) {
        synchronized(lock) {
            val cur = session ?: return
            if (cur.id != snapshot.id || cur.phase != TeachPhase.Drafting) return
            applyDraft(cur, route, draftId, result)
        }
    }

    /**
     * 写进待确认，并把草稿编号记进会话。检查和写盘在同一把锁里，丢弃那边也拿这把锁：
     * 两边谁也插不进中间，用户丢弃以后不会再冒出一份没人认领的草稿。
     */
    private fun commitDraft(snapshot: TeachSession, route: TeachRoute, draftId: String, result: TeachDraft.Result): Boolean =
        synchronized(lock) {
            val cur = session
            if (cur?.id != snapshot.id || cur.phase != TeachPhase.Drafting) return@synchronized false
            if (runCatching { TeachPublish.toPending(skills(), draftId, result.skill) }.isFailure) return@synchronized false
            applyDraft(cur, route, draftId, result)
            true
        }

    private fun applyDraft(cur: TeachSession, route: TeachRoute, draftId: String, result: TeachDraft.Result) {
        draft = result.skill
        folded = route.folded
        basic = !result.byModel
        session = cur.copy(
            phase = TeachPhase.Reviewing,
            draftId = draftId,
            byModel = result.byModel,
            updatedAt = System.currentTimeMillis(),
        )
        files.save(session!!)
        publish(null)
    }

    /** 整理一次。上一次还没跑完（用户又点了重整理）就作废，结果只认最后一次。 */
    private fun launchWork(snapshot: TeachSession) {
        work?.cancel()
        work = scope.launch {
            try {
                summarize(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { failDraft(snapshot, TeachNotice.DraftFailed) }
            }
        }
    }

    /** 草稿已经存过、会话没来得及落盘：按轨迹编号找回，不重复生成。 */
    private suspend fun restoreDraft(snapshot: TeachSession) {
        val found = try {
            withContext(Dispatchers.IO) {
                val drafts = skills().drafts()
                snapshot.draftId?.let { id -> drafts[id]?.let { id to it } } ?: TeachPending.find(drafts, snapshot.id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (found == null) {
            publish(TeachNotice.DraftFailed)
            return
        }
        val routeFolded = try {
            withContext(Dispatchers.IO) { foldRoute(snapshot).folded }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        val byModel = snapshot.byModel ?: withContext(Dispatchers.IO) { model() != null }
        synchronized(lock) {
            val cur = session ?: return
            if (cur.id != snapshot.id) return
            draft = found.second
            folded = routeFolded
            basic = !byModel
            session = cur.copy(phase = TeachPhase.Reviewing, draftId = found.first, byModel = byModel)
            files.save(session!!)
            publish(null)
        }
    }

    private fun failDraft(snapshot: TeachSession, notice: TeachNotice) {
        synchronized(lock) {
            val cur = session
            if (cur?.id != snapshot.id || cur.phase != TeachPhase.Drafting) return
            session = cur.copy(phase = TeachPhase.Reviewing, updatedAt = System.currentTimeMillis())
            // 写盘失败也要把「没能写成草稿、可以重来」的页面给出来,不能再抛回去把进程带走
            runCatching { files.save(session!!) }
            publish(notice)
        }
    }

    private suspend fun build(snapshot: TeachSession, route: TeachRoute, chosen: ChatModel?): TeachDraft.Result? {
        val skills = skills()
        val bundled = GuideCatalog.loadBundled()
        val taken = { name: String ->
            skills.get(name) != null || skills.pending().any { it.name == name } || bundled.items.any { it.name == name }
        }
        return TeachDraft.draft(
            snapshot, route, chosen, knownToolNames(), knownTools().nameOf(Verb.RunBundledScript),
            bundled.runnableScripts(), taken, System.currentTimeMillis(),
            generate = if (BuildConfig.HARNESS_PRODUCT) {
                { observations ->
                    try {
                        HarnessTeachDraft.generate(app, snapshot.id, observations)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            } else null,
        )
    }

    private fun foldRoute(snapshot: TeachSession): TeachRoute =
        TeachRoute.fold(snapshot.steps, TeachApps.launchers(app), TeachApps.defaultBrowsers(app)) { pkg ->
            TeachApps.label(app, pkg)
        }

    private fun model(): ChatModel? {
        val store = ProviderStore.get(app)
        return store.modelFor(ModelRole.Light) ?: store.modelFor(ModelRole.Main)
    }

    private fun skills(): PersonalSkills = (app.applicationContext as DeckApp).memory.skills()

    private fun interrupt() = loseWatch()

    /** 浮层或无障碍没了：停止采集，并留下原因。不再记录。 */
    private fun loseWatch() {
        chip.hide()
        val stopped = synchronized(lock) {
            val cur = session ?: return@synchronized false
            val next = TeachWatch.afterControlLost(cur.phase)
            if (next == cur.phase) return@synchronized false
            session = cur.copy(phase = next, updatedAt = System.currentTimeMillis())
            files.save(session!!)
            true
        }
        TeachNotifier.cancel(app)
        if (stopped) publish(TeachNotice.WatchLost)
    }

    private fun openReview() {
        val intent = com.meixu6693.dshdeck.task.TaskService.openAppIntent(app)
            .putExtra(com.meixu6693.dshdeck.ui.MainActivity.EXTRA_OPEN_TEACH, true)
        runCatching { app.startActivity(intent) }
    }

    private fun setPhase(next: TeachPhase, from: TeachPhase) {
        synchronized(lock) {
            val cur = session ?: return
            if (cur.phase != from) return
            session = cur.copy(phase = next, updatedAt = System.currentTimeMillis())
            files.save(session!!)
            publish(null)
        }
        TeachNotifier.tryShow(app, next)
    }

    private fun busy(): Boolean = tasks.busy.value || tasks.runs.value.isNotEmpty()

    private fun publish(notice: TeachNotice?) {
        _ui.value = _ui.value.copy(
            session = session,
            notice = notice,
            draft = draft,
            folded = folded,
            basic = basic,
            acceptedName = session?.acceptedName,
            saving = saving,
        )
    }

    private fun fail(notice: TeachNotice): TeachNotice {
        _ui.value = _ui.value.copy(notice = notice)
        return notice
    }

    private fun newId(): String = UUID.randomUUID().toString().replace("-", "")
}
