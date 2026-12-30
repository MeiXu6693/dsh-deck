package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.model.ToolSpec

/** 每次任务独立注册，先按运行策略装配，再按屏幕端口可用性过滤。 */
internal class ToolRegistry(ctx: ToolContext, all: List<AgentTool>) {
    private val declared = all.associateBy { it.name }
    private val available = declared.filterValues { it.available(ctx) }
    private val specs by lazy { available.values.map { it.def(ctx).spec() } }

    init {
        check(declared.size == all.size) { "duplicate tool names" }
    }

    operator fun get(name: String): AgentTool? = available[name]

    fun declared(name: String): AgentTool? = declared[name]

    fun definitions(): List<ToolSpec> = specs

    fun listedNames(): List<String> = available.values.filterNot { it.offScreen }.map { it.name }
}
