package com.meixu6693.dshdeck.core.assembly

import com.meixu6693.dshdeck.core.cap.phone.AppPacing
import com.meixu6693.dshdeck.core.cap.phone.AppTempo
import com.meixu6693.dshdeck.core.cap.phone.LaunchApp
import com.meixu6693.dshdeck.core.cap.phone.ListApps
import com.meixu6693.dshdeck.core.cap.phone.PHONE
import com.meixu6693.dshdeck.core.cap.phone.PhoneCapability
import com.meixu6693.dshdeck.core.cap.phone.PhoneCommand
import com.meixu6693.dshdeck.core.cap.phone.PhoneScreenTools
import com.meixu6693.dshdeck.core.general.HandToUser
import com.meixu6693.dshdeck.core.general.RequestConfirmation
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.screen.uistate.IdleScroll
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.vision.ImageOps
import com.meixu6693.dshdeck.core.tool.AgentTool
import com.meixu6693.dshdeck.core.tool.ToolConfig
import com.meixu6693.dshdeck.core.tool.ToolDispatcher
import com.meixu6693.dshdeck.core.tool.ToolIndex
import com.meixu6693.dshdeck.core.tool.ToolInfo
import com.meixu6693.dshdeck.core.tool.Risk
import com.meixu6693.dshdeck.core.run.Attendance
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.screen.uistate.Interfaces

/** The scheduled and Web catalogs use the same handlers as a running phone turn. */
internal object HarnessPhoneTools {
    val interactive: List<AgentTool> = listOf(RequestConfirmation, HandToUser)
    val commands = PhoneScreenTools.all + listOf(PhoneCommand, ListApps, LaunchApp)
    val all = interactive + commands
    val index = ToolIndex(all)

    // A provider cannot substitute an unrelated implementation under a familiar name.
    fun allows(tool: ToolInfo?): Boolean = tool != null && index[tool.name] === tool
}

/** Full DSH phone catalog for labels. The per-run dispatcher still enforces run policy. */
fun harnessPhoneToolIndex(): ToolIndex = HarnessPhoneTools.index

/** DSH owns the agent loop and workspace. Only the phone surface is local to this dispatcher. */
fun harnessPhoneDispatcher(
    spec: RunSpec,
    screen: ScreenPort,
    inlineScreen: Boolean = false,
    adaptiveVision: Boolean = false,
    imageOps: ImageOps? = null,
    pacing: AppPacing = AppPacing.Off,
    tempo: (String) -> AppTempo = { AppTempo.NORMAL },
    capped: (String) -> Boolean = { false },
    idle: IdleScroll? = null,
    recordFrames: Boolean = false,
): ToolDispatcher {
    val child = spec.provenance.origin == RunOrigin.Child
    val readOnly = spec.readOnly || child
    val allowPhone = !child && (spec.capabilities == null || PHONE in spec.capabilities)
    val phone = if (allowPhone) PhoneCapability(
        screen, pacing = pacing, appTempo = tempo, appCapped = capped,
        idle = idle, tools = HarnessPhoneTools.commands,
    ) else null
    val interactive = !child && spec.provenance.attendance != Attendance.Unattended
    val tools = buildList {
        if (interactive) addAll(HarnessPhoneTools.interactive)
        if (phone != null) addAll(phone.tools())
    }.filter { !readOnly || it.risk == Risk.Read }
    val config = ToolConfig(
        visionEnabled = false, recordFrames = recordFrames, vision = null,
        inlineScreen = inlineScreen, adaptiveVision = adaptiveVision, imageOps = imageOps,
        runSpec = spec,
    )
    return ToolDispatcher(listOfNotNull(phone), tools, config, { ctx ->
        Interfaces.attach(ctx, listOfNotNull(phone?.surface), stableRefs = inlineScreen)
    })
}
