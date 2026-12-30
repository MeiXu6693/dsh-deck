package com.meixu6693.dshdeck.core.safety.verify

import com.meixu6693.dshdeck.core.screen.observation.ObsKind
import com.meixu6693.dshdeck.core.screen.observation.Observation

/** 本次任务采集的界面、动作和用户明确提供的材料。 */
class Evidence(
    val fresh: List<Observation>,
    val freshImage: ByteArray?,
    val ledger: EvidenceLedger,
    val actions: List<String>,
    val protected: Boolean,
    val appOpened: Boolean = true,
    /** 每次接管的结局,不随动作清单滚出(跳过、超时说明用户没有处理)。 */
    val takeovers: List<String> = emptyList(),
    /** 用户给的事实:记忆检索结果、本次任务里对提问的回答。 */
    val userFacts: List<String> = emptyList(),
    /** 运行时钟:核查当下的时刻和时区。回答正文里紧挨着「明天」「周日」的日期按它换算核对(见 [Grounding.check])。 */
    val nowMs: Long = System.currentTimeMillis(),
    val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    /** 运行时钟的日期。 */
    val today: java.time.LocalDate get() = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    /** 再看一眼读到的文字,一条观察一段。 */
    val freshText: String get() = fresh.joinToString("\n") { it.text }

    /** 没打开 App、也没读到任何界面、网页或命令输出:回答只能凭对话或常识,没有可对照的材料。 */
    val nothingRead: Boolean get() = !appOpened && !protected && freshText.isBlank() && ledger.isEmpty && userFacts.isEmpty()

    /** 账本里某几类观察的原文,按读到的先后(看账本记了什么用)。 */
    fun read(vararg kinds: ObsKind): List<String> = ledger.all.filter { it.kind in kinds }.map { it.text }

    /** 能对照回答的全部文字,一次读的一处:再看的一眼、账本里挑出的条目 [chosen](全文)、用户给的每条事实。 */
    fun sources(chosen: List<Observation>): List<String> =
        (listOf(freshText) + chosen.map { it.text } + userFacts).filter { it.isNotBlank() }
}
