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
import com.meixu6693.dshdeck.core.tool.Verb

/** The scheduled and Web catalogs use the same handlers as a running phone turn. */
internal object HarnessPhoneTools {
    private val actions = setOf(
        Verb.Observe, Verb.ListElements, Verb.ListApps, Verb.LaunchApp, Verb.Tap, Verb.TypeText,
        Verb.ClearText, Verb.Scroll, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneCommand,
    )
    val interactive: List<AgentTool> = listOf(RequestConfirmation, HandToUser)
    val commands = (PhoneScreenTools.all + listOf(PhoneCommand, ListApps, LaunchApp))
        .filter { it.sandboxCallable && it.verb in actions }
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
): ToolDispatcher {
    val phone = object : CapabilityProvider {
        override val id = PHONE
        override fun open(spec: RunSpec) = PhoneCapability(
            screen, deepLinks = false, pacing = pacing, appTempo = tempo, appCapped = capped,
            idle = idle, tools = HarnessPhoneTools.commands,
        )
    }
    val config = ToolConfig(
        visionEnabled = false, recordFrames = true, vision = null,
        inlineScreen = inlineScreen, adaptiveVision = adaptiveVision, imageOps = imageOps,
        memory = null, profile = null, utterances = null, conversationId = spec.threadId, runSpec = spec,
    )
    return RunAssembler(listOf(phone)).assemble(
        spec, config, stableRefs = inlineScreen, generalTools = HarnessPhoneTools.interactive,
    )
}
