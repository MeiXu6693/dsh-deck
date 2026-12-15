package com.meixu6693.dshdeck

import com.meixu6693.dshdeck.core.action.ActionExecutor
import com.meixu6693.dshdeck.core.action.ActionRecorder
import com.meixu6693.dshdeck.core.action.Origin
import com.meixu6693.dshdeck.core.action.execution
import com.meixu6693.dshdeck.core.safety.guard.OperationGuards
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.tool.ToolDispatcher
import com.meixu6693.dshdeck.core.tool.ToolExecution

/** 设备测试里直接做一个工具调用:和产品一样经执行入口(不配确认关卡,不等锁屏)。 */
suspend fun ToolDispatcher.runAction(call: Part.ToolCall): ToolExecution =
    ActionExecutor(this, OperationGuards(), null, gate = {}, recorder = ActionRecorder(RunSink.NONE)).run(call, Origin.Model(0)).execution()
