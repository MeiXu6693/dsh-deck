package com.meixu6693.dshdeck.proactive

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.proactive.DayDigest
import com.meixu6693.dshdeck.core.proactive.DigestLine
import com.meixu6693.dshdeck.core.proactive.DigestNote
import com.meixu6693.dshdeck.core.proactive.DigestPool
import com.meixu6693.dshdeck.core.proactive.ObservedContact
import com.meixu6693.dshdeck.core.proactive.ObservedTopic
import com.meixu6693.dshdeck.core.proactive.SpanDigest
import com.meixu6693.dshdeck.core.proactive.SpanKind

/**
 * 「Deck 知道了什么」里的各级页面。最上面是索引(栈是空的):每天、每周、每月各一行,话题、联系人、清除各一个入口。
 * 往下:某一天([Day])、某一周或某个月([Span])的句子;再往下是一句的依据([DayLine]、[SpanLine])和一句分段归纳
 * 那段时间的通知原文([Note])。
 *
 * 用稳定的东西认(哪一天、哪一周、哪一句、句子的 id),不用列表里的位置:下面的数据随时会变(重做、删除往上传、到期)。
 * 指的东西不在了就退回上一级([KnowData.valid]),删除也就不会落到「现在排在那个位置上的另一条」头上。
 */
internal sealed interface KnowPage {
    data object Topics : KnowPage
    data object Contacts : KnowPage
    data object Clear : KnowPage
    data class Day(val day: Long) : KnowPage
    data class Span(val kind: SpanKind, val start: Long) : KnowPage
    /** 当日归纳里的一句:看它依据的分段归纳。 */
    data class DayLine(val day: Long, val line: DigestLine) : KnowPage
    /** 周、月归纳里的一句:看它出自哪几天、哪几周。 */
    data class SpanLine(val kind: SpanKind, val start: Long, val line: DigestLine) : KnowPage
    /** 一句分段归纳:看它那段时间的通知原文。 */
    data class Note(val id: String) : KnowPage
}

/** 这一页存着的归纳(运行时那几条流此刻的值),和由它算出来的:索引上列哪些、某一页指的东西还在不在。 */
internal class KnowData(
    val today: Long,
    /** 现在能做新的归纳(总开关、「当日消息归纳」都开着,模型确认过):今天、本周、本月即使还没有东西也各占一行。 */
    val canMake: Boolean,
    val notes: List<DigestNote>,
    val days: List<DayDigest>,
    val weeks: List<SpanDigest>,
    val months: List<SpanDigest>,
) {
    fun spans(kind: SpanKind): List<SpanDigest> = if (kind == SpanKind.Week) weeks else months

    fun current(kind: SpanKind): Long = if (kind == SpanKind.Week) DigestPool.weekOf(today) else DigestPool.monthOf(today)

    fun day(day: Long): DayDigest? = days.firstOrNull { it.day == day }

    fun span(kind: SpanKind, start: Long): SpanDigest? = spans(kind).firstOrNull { it.start == start }

    /** 索引上「每天」列的日子,新的在前:有当日归纳的、还有分段归纳的(归纳还没做出来、或被删掉了,句子还在),能做时加上今天。 */
    fun dayKeys(): List<Long> =
        (days.map { it.day } + notes.map { it.day } + if (canMake) listOf(today) else emptyList()).distinct().sortedDescending()

    /** 索引上「每周」「每月」列的,新的在前:存着的,能做时加上本周(本月)。 */
    fun spanKeys(kind: SpanKind): List<Long> =
        (spans(kind).map { it.start } + if (canMake) listOf(current(kind)) else emptyList()).distinct().sortedDescending()

    fun valid(page: KnowPage): Boolean = when (page) {
        KnowPage.Topics, KnowPage.Contacts, KnowPage.Clear -> true
        is KnowPage.Day -> page.day in dayKeys()
        is KnowPage.Span -> page.start in spanKeys(page.kind)
        is KnowPage.DayLine -> day(page.day)?.lines?.contains(page.line) == true
        is KnowPage.SpanLine -> span(page.kind, page.start)?.lines?.contains(page.line) == true
        is KnowPage.Note -> notes.any { it.id == page.id }
    }
}

/**
 * 「清空来自它的」列哪些 App:话题上有它的证据、有它的联系人,分段归纳、当日(周、月)归纳里有依据过它的句子,
 * 某一份归纳的概述是照着它的句子写的(概述还在时才算;分段归纳到期之后,它可能只剩在概述里),
 * 或者还留着它的通知原文([raw])——刚来了几条通知、还没归纳出任何东西的 App 只有原文,不列它就只能全部清空。
 */
internal fun clearableApps(
    topics: List<ObservedTopic>,
    contacts: List<ObservedContact>,
    notes: List<DigestNote>,
    days: List<DayDigest>,
    spans: List<SpanDigest>,
    raw: Set<String> = emptySet(),
): Set<String> = LinkedHashSet<String>().apply {
    topics.forEach { addAll(it.evidence.keys) }
    contacts.forEach { add(it.packageName) }
    notes.forEach { add(it.packageName) }
    // 概述清掉之后来源记录可能还留着:只在概述还有字时才算,不然列出来的 App 其实已经没东西可清
    days.forEach { d ->
        d.lines.forEach { addAll(it.apps) }
        if (d.brief.isNotEmpty()) addAll(d.briefApps)
    }
    spans.forEach { s ->
        s.lines.forEach { addAll(it.apps) }
        if (s.brief.isNotEmpty()) addAll(s.briefApps)
    }
    addAll(raw)
}

/**
 * 某一天的页面上,当日归纳那张卡片顶上的一句说明;不用说为 null(有句子)。页面上写的要是真的:
 * 说「会自动归纳」「点下面这一行」的那几句,只在现在真能做([canMake]:总开关、「当日消息归纳」都开着,模型确认过)时才用。
 */
internal fun dayNote(digest: DayDigest?, removed: Boolean, isToday: Boolean, canMake: Boolean): Int? = when {
    digest != null -> if (digest.lines.isEmpty()) R.string.proactive_learn_day_nothing else null
    // 被删掉的:不会再自动做了。今天的在能做的时候可以点下面那一行做回来
    removed -> if (isToday && canMake) R.string.proactive_learn_span_removed else R.string.proactive_know_removed
    !canMake -> R.string.proactive_learn_empty
    isToday -> R.string.proactive_learn_day_none
    else -> R.string.proactive_know_day_pending
}

/** 某一周(某个月)的页面上,那张卡片顶上的一句说明;[canMake] 是「这是本周(本月),而且现在能做」。 */
internal fun spanNote(digest: SpanDigest?, removed: Boolean, kind: SpanKind, canMake: Boolean): Int? = when {
    digest != null -> if (digest.lines.isEmpty()) R.string.proactive_learn_span_nothing else null
    removed -> if (canMake) R.string.proactive_learn_span_removed else R.string.proactive_know_removed
    !canMake -> R.string.proactive_learn_empty
    kind == SpanKind.Week -> R.string.proactive_learn_week_none
    else -> R.string.proactive_learn_month_none
}

/**
 * 手动「归纳到现在」这会儿为什么做不了(要显示的那句话);做得了为 null。
 * 预算用完了——按账本算出来的([budgetOut]),或者请求时被拒、执行器记着今天不再发([LearnStatus.BudgetUsedUp]);
 * 「应用访问」设置读不出来、整个停着。这些时候点了按钮也不会发请求,页面要说出来而不是没有反应。
 */
internal fun makeBlocked(budgetOut: Boolean, status: LearnStatus): Int? = when {
    status == LearnStatus.Suspended -> R.string.proactive_status_access
    budgetOut || status == LearnStatus.BudgetUsedUp -> R.string.proactive_learn_state_budget
    else -> null
}
