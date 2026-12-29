package com.meixu6693.dshdeck.chat.ui

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.i18n.uiLocale
import com.meixu6693.dshdeck.chat.SharedFile
import com.meixu6693.dshdeck.core.agent.GoalChecklist
import com.meixu6693.dshdeck.core.agent.DeskTurn
import com.meixu6693.dshdeck.core.agent.NoticeTurn
import com.meixu6693.dshdeck.core.agent.Turn
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.task.SteerNote
import com.meixu6693.dshdeck.task.SteerState
import com.meixu6693.dshdeck.task.unconsumed

enum class StepState { Ok, Run, Wait, Dim }

/**
 * 一步里的一个动作:做了什么([label],工具的界面说法,不是工具名)、对什么、结果如何(运行记录里的 effect)。
 * 点开这一步时逐条列出来——一行标题写的是汇总,想看它到底点了什么、打了什么字,看这里。
 */
data class StepAction(val label: String, val target: String?, val effect: String?, val failed: Boolean)

/**
 * 执行过程里的一行,来自实际做过的事(运行事件里的活动):[title] 是做了什么(读取类合并成「看了微信的聊天列表」),
 * [reason] 是模型给那一步写的用意(没写时为空),[subtitle] 是没成功时的说明,平时为空。
 */
data class StepRow(val step: Int, val title: String, val subtitle: String, val state: StepState, val reason: String = "") {
    /** 这一步在界面上的说法:模型自己的话,没有时用工具的说法。 */
    val text: String get() = if (shouldHideRawReason(reason)) title else reason.ifEmpty { title }

    companion object {
        /**
         * 当界面语言为非中文环境（如当前语言为英文），而模型未遵循指令输出了包含中文字符的用意时，
         * 避免在界面上展示突兀的生硬中文，回退为已本地化的动作标题（如 Tap · WeChat）。
         * 「像中文」要求含汉字且不含假名:日语书面语几乎必混假名(助词/活用),只有假名能把日语从汉字里分出来,
         * 否则日语界面下模型按语言指令写的日语用意会被整条隐藏。
         */
        internal fun shouldHideRawReason(reason: String, isChineseLocale: Boolean = uiLocale().language == "zh"): Boolean {
            if (reason.isEmpty()) return false
            if (isChineseLocale) return false
            return reason.any { it in '\u4e00'..'\u9fa5' } && reason.none { it in '\u3040'..'\u30ff' }
        }
    }
}

sealed interface ExchangeStatus {
    data object Working : ExchangeStatus
    data object WaitingUnlock : ExchangeStatus
    /** 付款接管时 [item]/[amount]/[address] 单独列在卡片上。 */
    data class NeedsTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : ExchangeStatus
    data class NeedsInput(val prompt: String, val options: List<String>?) : ExchangeStatus
    /**
     * 等用户同意一次要花钱的操作(只能同意这一次);[title]「要你同意:<动作>」,[body] 一行一个字段(App、对象、完整内容、金额)。
     * [key] 是这次申报的编号,按钮带着它,点在旧卡片上不算数。
     */
    data class NeedsConfirmation(
        val title: String, val body: String, val key: Int,
        val phoneApproval: com.meixu6693.dshdeck.core.safety.gate.PhoneApproval? = null,
    ) : ExchangeStatus
    /** 停下来等;[resumable] 时点「继续」接着做,否则条件满足后自动继续(卡片上不给「继续」)。 */
    data class Paused(val why: String, val resumable: Boolean = true) : ExchangeStatus
    /** 还没开始,排在开始队列里;轮到时自动开始,只能取消。 */
    data class Queued(val why: String) : ExchangeStatus
    /**
     * [verified] 为 false 表示办完了但没能核实,[note] 是原因;这时不打绿勾。[unconfirmed] 是回答里核对后仍没找到出处的几处,
     * 卡片上逐条列出。[reviewed] 为 false 是什么也没核对(聊天、回答里没有可核对的值):不打任何标。[evidence] 只有旧记录里模型自己写的「依据:」段才有;新的回答来源从运行记录里取(见 [evidenceSource])。
     */
    data class Done(
        val answer: String, val evidence: String?, val verified: Boolean = true, val note: String? = null,
        val unconfirmed: List<String> = emptyList(), val reviewed: Boolean = true,
    ) : ExchangeStatus {
        val unverifiedLine: String? get() = when {
            unconfirmed.isNotEmpty() -> tr(R.string.chat_unconfirmed, unconfirmed.joinToString(tr(R.string.list_sep)))
            verified || !reviewed -> null
            else -> note?.let { tr(R.string.chat_unverified_because, it) } ?: tr(R.string.chat_unverified)
        }
    }
    data class Failed(val reason: String) : ExchangeStatus
    /**
     * 用户停止了。[summary] 是停止后补上的交代(做过什么、哪些没做完),当作这一轮的回答;还没写好、没什么可交代时为 null。
     * [summarizing] 时交代还在写(「正在整理已做的事…」)。
     */
    data class Cancelled(val summary: String? = null, val summarizing: Boolean = false) : ExchangeStatus
}

/**
 * 一问一答:用户的一句话、执行过程、此刻的状态或结果。[live] 表示是这次打开 App 后跑的任务(带步骤)。
 * [runId] 是任务结束后可以查看的运行记录;在跑或没有记录时为 null。
 */
data class Exchange(
    val goal: String,
    val steps: List<StepRow>,
    val status: ExchangeStatus,
    val live: Boolean,
    val runId: String? = null,
    /** 模型请求在途时只显示状态，不把等待伪装成一次执行步骤。 */
    val waitingForModel: Boolean = false,
    /** 模型这次请求已经给出的可见文字；完成前可能成为进度说明或答复。 */
    val draft: String? = null,
    /** 这一轮导出到「下载/Deck」的文件,显示成文件卡片。 */
    val files: List<SharedFile> = emptyList(),
    /** 这一轮 Deck 生成并留在工作区里的音频,显示成音频卡片。 */
    val audios: List<com.meixu6693.dshdeck.core.chat.GeneratedAudio> = emptyList(),
    /** 这一轮 Deck 生成并留在工作区里的图,显示成照片格子。 */
    val photos: List<com.meixu6693.dshdeck.core.chat.GeneratedPhoto> = emptyList(),
    /** 这次打开 App 后开始跟的时刻(毫秒);不知道时为 0。 */
    val startedAt: Long = 0L,
    /** 结束时算出的用时;没结束或不知道开始时刻时为 null。 */
    val elapsedMs: Long? = null,
    /** 到此刻实际做过的事(运行事件);[steps] 由它推出。 */
    val activities: List<RunEvent.Activity> = emptyList(),
    /** 模型给各步写的话(进度说明或调用用意),按步号。 */
    val notes: Map<Int, String> = emptyMap(),
    /** 此刻在做什么:模型这一步的话,或不经模型连做几步时的进度;没有时为空。 */
    val line: String = "",
    /** 任务进行中用户在这里插的话和它们的去向。 */
    val steers: List<SteerNote> = emptyList(),
    /** 每一步实际做的动作(按步号):标题是汇总,点开一步时看这里的明细。 */
    val stepActions: Map<Int, List<StepAction>> = emptyMap(),
    val goals: GoalChecklist? = null,
    /**
     * 前台这一轮的回话(聊天走前台时):不为 null 表示这一行是前台的一问一答,画成前台气泡,不画任务卡片;
     * 空串是还在想(画三个点)。办好了但前台一句话没说(只派了单)时不画空气泡。
     */
    val deskReply: String? = null,
    /** 前台这一轮派出(或汇报所指)的任务编号,按先后;每件在这一问一答下面画一张任务卡片。 */
    val deskTasks: List<String> = emptyList(),
    /** 前台这一轮给已有任务补话、回话或取消时的一枚小标签(只在这次打开时显示,不落盘)。 */
    val deskTool: String? = null,
    /** 这一轮是哪一通语音通话里说的([com.meixu6693.dshdeck.core.agent.Turn.callId]);打字聊的为 null。 */
    val callId: String? = null,
    /** 存下这一轮的时刻;还没存的(正在进行的)为 null。没说话的通话按它排进对话里。 */
    val atMs: Long? = null,
)

/**
 * 有运行记录可看的那次运行。通知提醒那一轮([NoticeTurn])是 Deck 直接写进对话的,没跑过任务,它的编号只是用来认它的:
 * 界面上「查看过程」、来源、重新开始都按这个给,那一轮就都没有(不然点进去只会说「记录已过期」)。
 */
val Exchange.recordedRun: String? get() = runId?.takeUnless { it.startsWith(NoticeTurn.RUN_PREFIX) || it.startsWith(DeskTurn.RUN_PREFIX) }

/** 在跑时的一行进展:等你时说等什么;模型请求在途时只给中性状态;否则是这一步的话,没有就是最近做的事。 */
fun liveLine(ex: Exchange): String? {
    when (ex.status) {
        is ExchangeStatus.NeedsTakeover -> return tr(R.string.takeover_title)
        is ExchangeStatus.NeedsInput -> return tr(R.string.chat_wait_answer)
        is ExchangeStatus.NeedsConfirmation -> return tr(R.string.chat_wait_approval)
        is ExchangeStatus.Queued -> return tr(R.string.chat_queued)
        else -> Unit
    }
    if (ex.waitingForModel) return tr(R.string.chat_working)
    return ex.line.ifEmpty { null } ?: ex.steps.lastOrNull()?.text
}

/** 插话下面那行小字;还没有去向时不写。[paused] 时任务正等着用户处理,说明这句要等继续后才生效。 */
fun steerLabel(state: SteerState, paused: Boolean = false): String? = when (state) {
    SteerState.Pending, SteerState.Withdrawn -> null
    SteerState.Received -> tr(if (paused) R.string.steer_received_paused else R.string.steer_received)
    SteerState.Joined -> tr(R.string.steer_joined)
    SteerState.Next -> tr(R.string.steer_next)
    SteerState.Cancelled -> tr(R.string.steer_cancelled)
}

/**
 * 选好、等着随下一句话发出去的附件:内容地址([uri])、名字和大小;发送时才复制进对话工作区。
 * [photo] 的在输入框上方是缩略图,其余是文件小卡片。
 */
data class PendingAttachment(
    val uri: String,
    val name: String,
    val size: Long,
    val photo: Boolean = AttachmentMessage.isPhoto(name),
    val workspaceConversationId: String? = null,
    val workspacePath: String? = null,
    val retainedShare: Boolean = false,
)

enum class PipMode { Running, NeedsYou, Done }

/**
 * 画中画只放画面:状态只靠边框光(绿色在干活、橙色呼吸要你处理),要你做的事在对话卡片里。
 * [closed]:用户把这个任务的小画面关掉了,只剩右下角一个小按钮(点它再打开;要你处理时它变橙色)。
 * 关掉只管这一个任务,下一个任务照常出小画面。
 */
data class PipUi(
    val visible: Boolean = false,
    val mode: PipMode = PipMode.Running,
    val expanded: Boolean = false,
    val closed: Boolean = false,
)

enum class ComposerMode {
    /** 没有任务,发出去就是新任务。 */
    Idle,
    /** 这个对话里直接开的任务在跑(带附件开的,或旧对话里的):没打字时给停止按钮;打的字照样交给前台。 */
    Busy,
    /** Agent 在等回答,发出去就是回答。 */
    Answer,
}

/** 胶囊中发送的补充消息可以插入当前任务，也可以排入本会话的下一项任务。 */
enum class FollowUpMode { Steer, Queue }

/**
 * 插话分成两段:第一句还没交给模型的([SteerState.unconsumed])之前的,和它连同之后的。
 * 正在长出来的回答排在两段中间。
 */
internal fun steersAroundDraft(steers: List<SteerNote>): Pair<List<SteerNote>, List<SteerNote>> {
    val visible = steers.filterNot { it.state == SteerState.Withdrawn }
    val first = visible.indexOfFirst { it.state.unconsumed }.let { if (it < 0) visible.size else it }
    return visible.take(first) to visible.drop(first)
}
