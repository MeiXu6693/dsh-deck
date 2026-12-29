package com.meixu6693.dshdeck.voicecall.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meixu6693.dshdeck.voicecall.VoiceCallAudioRoute
import com.meixu6693.dshdeck.voicecall.VoiceCallFeed
import com.meixu6693.dshdeck.voicecall.VoiceCallSession
import com.meixu6693.dshdeck.voicecall.VoiceCallTranscript
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 一通通话的页面侧持有物:会话、前台有没有任务在办([busy])、免提、转写、上屏的对话流,以及页面此刻显不显;
 * [screens] 是此刻有虚拟屏(或网页)的任务会话,任务卡上据此显示「看画面」;[frames] 按任务给出那块屏的实时画面。
 */
@Stable
class VoiceCallHolder(
    val session: VoiceCallSession,
    val busy: StateFlow<Boolean>,
    val audioRoute: VoiceCallAudioRoute,
    val transcript: VoiceCallTranscript,
    val feed: VoiceCallFeed,
    val screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    val frames: (String) -> StateFlow<Bitmap?>? = { null },
    /** 这一通接着的会话:通话记录、跳回聊天都按它。 */
    val conversationId: String = "",
) {
    /** 这一通的编号(通话记录里的那条)。 */
    val callId: String get() = transcript.callId

    /** 通话页上正在看哪件任务的画面(任务会话编号);收起再亮回来还接着看。 */
    var watching by mutableStateOf<String?>(null)
}
