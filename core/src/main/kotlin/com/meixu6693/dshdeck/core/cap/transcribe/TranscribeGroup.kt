package com.meixu6693.dshdeck.core.cap.transcribe

import com.meixu6693.dshdeck.core.tool.AgentTool

internal object TranscribeGroup {
    val tools: List<AgentTool> = listOf(AudioTranscribe)
}
