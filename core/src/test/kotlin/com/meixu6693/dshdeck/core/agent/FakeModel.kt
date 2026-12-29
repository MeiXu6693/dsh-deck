package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.model.Capabilities
import com.meixu6693.dshdeck.core.model.ChatModel
import com.meixu6693.dshdeck.core.model.Message
import com.meixu6693.dshdeck.core.model.ModelReply
import com.meixu6693.dshdeck.core.model.ToolSpec

/** 按脚本回复;脚本项是回复或要抛出的异常。 */
class FakeModel(vararg script: Any, private val repeatLast: Boolean = false, contextTokens: Int = 128_000, groundingVerified: Boolean = true) : ChatModel {
    override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = contextTokens, reasoning = false, groundingVerified = groundingVerified)
    private val script = script.toMutableList()
    val requests = mutableListOf<List<Message>>()
    val offeredTools = mutableListOf<List<String>>()
    var system: String? = null

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        this.system = system
        requests += messages
        offeredTools += tools.map { it.name }
        val next = if (repeatLast && script.size == 1) script[0] else script.removeAt(0)
        if (next is Throwable) throw next
        return next as ModelReply
    }
}
