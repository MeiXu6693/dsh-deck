package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.agent.SpeedFlags
import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.screen.uistate.IdleScroll
import com.meixu6693.dshdeck.media.BitmapImageOps
import kotlin.random.Random
import kotlinx.coroutines.launch

internal fun TaskRun.assembleTools(a: RunAssembly, ph: RunPhone, spec: RunSpec, speed: SpeedFlags): RunTools {
    val approval = a.approvalControl.start(alwaysAsk = provenance.origin == RunOrigin.Mcp || noticeTainted)
    a.approval = approval
    val tools = harnessPhoneDispatcher(
        spec, ph.privatePhone,
        inlineScreen = speed.inlineScreen,
        adaptiveVision = speed.adaptiveVision,
        imageOps = BitmapImageOps,
        pacing = ph.pace.appPacing(),
        tempo = { ph.pace.of(it).tempo },
        capped = { ph.pace.capped(it) },
        idle = IdleScroll(Random.Default),
    )
    a.dispatcher = tools
    tools.manualControl = manualControl
    manualTargetNow = target@{
        if (stopPressed || job?.isActive != true || takeover?.handedOver == true) return@target null
        val frame = runState._frames.value ?: return@target null
        val display = phone?.display?.current ?: return@target null
        if (!a.previewAllowed()) return@target null
        TaskRun.ManualTarget(
            ph.accessedPhone, "phone:${display.displayId}", frame.width, frame.height, display.width, display.height,
        )
    }
    a.side.launch { manualControl.state.collect { loop?.state?.value?.let(::publish) } }
    return RunTools(approval, tools)
}
