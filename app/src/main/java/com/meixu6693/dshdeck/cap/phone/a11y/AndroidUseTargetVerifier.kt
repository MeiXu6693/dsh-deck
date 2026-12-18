package com.meixu6693.dshdeck.cap.phone.a11y

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.TargetPolicy
import com.meixu6693.dshdeck.core.screen.uistate.ElementLocator
import com.meixu6693.dshdeck.core.screen.uistate.Relocation
import com.meixu6693.dshdeck.core.screen.uistate.relocate
import com.meixu6693.dshdeck.harness.PhoneDispatch
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext

/** Only target/container-associated evidence may confirm an action effect. */
internal fun classifyTargetEffect(
    action: TargetPolicy.Action,
    targetChanged: Boolean,
    containerChanged: Boolean,
    containerAvailable: Boolean,
    hasEvidence: Boolean,
): TargetPolicy.Effect = when {
    action == TargetPolicy.Action.SCROLL ->
        if (containerAvailable && containerChanged) TargetPolicy.Effect.CONFIRMED else TargetPolicy.Effect.NO_PROGRESS
    targetChanged || containerChanged -> TargetPolicy.Effect.CONFIRMED
    !hasEvidence -> TargetPolicy.Effect.UNKNOWN
    else -> TargetPolicy.Effect.NO_PROGRESS
}

/** Per-request verification/dispatch counters; decisions never imply events. */
internal object TargetActionTrace {
    private val nextId = AtomicLong(0L)
    private fun log(tag: String, message: String) {
        runCatching { Log.i(tag, message) }
    }
    fun nextId(): Long = nextId.incrementAndGet()

    fun attempt(ctx: TargetValidationContext, action: String) {
        if (ctx.dispatchStartedNs == 0L) ctx.dispatchStartedNs = System.nanoTime()
        ctx.dispatchAttempts += 1
        log(
            "DeckTargetDispatch",
            "actionId=${ctx.actionId} phase=attempt action=$action requestCount=1 " +
                "attempts=${ctx.dispatchAttempts} targetEvents=${ctx.targetEvents}",
        )
    }

    fun event(ctx: TargetValidationContext, action: String, count: Int) {
        if (count <= 0) return
        ctx.targetEvents += count
        log(
            "DeckTargetDispatch",
            "actionId=${ctx.actionId} phase=event action=$action eventsAdded=$count " +
                "attempts=${ctx.dispatchAttempts} targetEvents=${ctx.targetEvents}",
        )
    }

    fun outcome(ctx: TargetValidationContext, outcome: String) {
        val now = System.nanoTime()
        val toDecision = if (ctx.decisionFinishedNs > 0L) (ctx.decisionFinishedNs - ctx.requestStartedNs) / 1_000_000.0 else -1.0
        val toDispatch = if (ctx.dispatchStartedNs > 0L) (ctx.dispatchStartedNs - ctx.requestStartedNs) / 1_000_000.0 else -1.0
        val elapsed = (now - ctx.requestStartedNs) / 1_000_000.0
        log(
            "DeckTargetDispatch",
            "actionId=${ctx.actionId} phase=outcome outcome=$outcome requestCount=1 " +
                "policyDecision=${ctx.policyDecision} policyAllowed=${ctx.policyDecision == TargetPolicy.Decision.CONTINUE} " +
                "decisions=1 attempts=${ctx.dispatchAttempts} targetEvents=${ctx.targetEvents} " +
                "fullTreeReads=${ctx.fullTreeReads} fullTreeHashes=${ctx.fullTreeHashes} " +
                "requestToDecisionMs=$toDecision requestToDispatchMs=$toDispatch totalMs=$elapsed",
        )
    }
}

internal fun rejectVerifiedDispatch(ctx: TargetValidationContext, reason: String) {
    ctx.observedEffect = TargetPolicy.Effect.UNKNOWN
    TargetActionTrace.outcome(ctx, "rejected:$reason")
}

/** Per-request read-only basis passed from HarnessPhoneAccess to the screen action layer. */
internal class TargetValidationContext(
    val expected: AndroidUseMetadata,
    val basis: TargetPolicy.Basis,
    val action: TargetPolicy.Action,
    val actionId: Long = TargetActionTrace.nextId(),
    val requestStartedNs: Long = System.nanoTime(),
) : AbstractCoroutineContextElement(Key) {
    var dispatchProbe: TargetEffectProbe? = null
    var policyDecision: TargetPolicy.Decision? = null
    var observedEffect: TargetPolicy.Effect? = null
    var dispatchAttempts: Int = 0
    var targetEvents: Int = 0
    var fullTreeReads: Int = 0
    var fullTreeHashes: Int = 0
    var decisionFinishedNs: Long = 0L
    var dispatchStartedNs: Long = 0L
    companion object Key : CoroutineContext.Key<TargetValidationContext>
}

internal class TargetEffectNode(
    val node: AccessibilityNodeInfo,
    val locator: ElementLocator,
    val state: String,
    val context: String,
)

internal class TargetEffectContainer(
    val node: AccessibilityNodeInfo,
    val key: String?,
    val fingerprint: String,
)

internal class TargetEffectProbe(
    val action: TargetPolicy.Action,
    val expected: AndroidUseMetadata,
    val targetWindowId: Int?,
    val targetWindowIds: List<Int>,
    val target: TargetEffectNode?,
    val relatedNode: AccessibilityNodeInfo?,
    val point: Pair<Int, Int>?,
    val containers: List<TargetEffectContainer>,
)

internal class ObservedTargetNode(
    val node: AccessibilityNodeInfo,
    val locator: ElementLocator,
    val bounds: Rect,
    val windowId: Int,
    val state: String,
    val context: String,
    val key: String? = null,
)

internal class ObservedElement(
    val node: AccessibilityNodeInfo,
    val locator: ElementLocator,
    val bounds: Rect,
    val windowId: Int,
    val state: String,
    val context: String,
    val editable: Boolean,
    val clickable: ObservedTargetNode?,
    val scrollable: ObservedTargetNode?,
)

/** Immutable target evidence captured from the explicit state observation, never from a later action. */
internal class TargetObservationEvidence(
    val observationId: String,
    val topPackage: String?,
    val cuaApplicationId: String?,
    val windowId: String?,
    val generation: Long?,
    val displayId: Int,
    val width: Int,
    val height: Int,
    val elements: List<ObservedElement>,
    val clickableTargets: List<ObservedTargetNode>,
    val scrollContainers: List<ObservedTargetNode>,
) {
    fun matches(admission: PhoneCallAdmission?, expected: AndroidUseMetadata, screen: AndroidScreen): Boolean =
        displayId == screen.displayId && expected.displayId == displayId &&
            (windowId == null || windowId == expected.windowId) &&
            (generation == null || generation == expected.generation) &&
            (topPackage == null || topPackage == expected.packageName) &&
            cuaApplicationId == admission?.cuaApplicationId

    fun sourceFor(
        original: NodeEntry?, liveNode: AccessibilityNodeInfo, liveLocator: ElementLocator,
    ): ObservedElement? {
        if (original != null) {
            elements.firstOrNull { it.node === original.node || it.node == original.node }?.let { return it }
        }
        var candidates = elements.filter { locatorCompatible(it.locator, liveLocator) }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]
        val liveState = stateSignature(liveNode)
        val liveContext = objectContext(liveNode, width, height)
        candidates = candidates.filter { it.state == liveState && it.context == liveContext }
        return candidates.singleOrNull()
    }

    fun clickableAt(x: Int, y: Int, targetWindowId: Int?): List<ObservedTargetNode> =
        clickableTargets.filter {
            it.bounds.contains(x, y) && (targetWindowId == null || it.windowId == targetWindowId)
        }

    fun containersAt(x: Int, y: Int): List<ObservedTargetNode> =
        scrollContainers.filter { it.bounds.contains(x, y) }
}

internal class ScrollContainerEvidence(
    val observationId: String,
    val scopeKey: String,
    val key: String,
    val node: AccessibilityNodeInfo? = null,
)

internal fun captureTargetObservation(
    screen: AndroidScreen,
    observationId: String,
    topPackage: String?,
    windowId: String?,
    generation: Long?,
    entries: List<NodeEntry>,
    admission: PhoneCallAdmission?,
): TargetObservationEvidence {
    val elements = entries.map { entry ->
        val node = entry.node
        val bounds = clippedBounds(node, screen.screenWidth, screen.screenHeight)
        val clickableNode = screen.ancestorOrSelf(node) { screen.isClickableTarget(it) }
        val clickable = clickableNode?.let { targetNode(it, screen, entry.locator) }
        val scrollable = screen.ancestorOrSelf(node) { it.isScrollable && it.isEnabled }
            ?.let { containerNode(it, screen, entry.locator) }
        ObservedElement(
            node = node,
            locator = entry.locator,
            bounds = bounds,
            windowId = node.windowId,
            state = stateSignature(node),
            context = objectContext(node, screen.screenWidth, screen.screenHeight),
            editable = ScreenReader.canSetText(node) && node.isVisibleToUser,
            clickable = clickable,
            scrollable = scrollable,
        )
    }
    fun uniqueTargets(values: List<ObservedTargetNode>): List<ObservedTargetNode> {
        val out = mutableListOf<ObservedTargetNode>()
        for (value in values) if (out.none { it.node == value.node }) out += value
        return out
    }
    return TargetObservationEvidence(
        observationId = observationId,
        topPackage = topPackage,
        cuaApplicationId = admission?.cuaApplicationId,
        windowId = windowId,
        generation = generation,
        displayId = screen.displayId,
        width = screen.screenWidth,
        height = screen.screenHeight,
        elements = elements,
        clickableTargets = uniqueTargets(elements.mapNotNull { it.clickable }),
        scrollContainers = uniqueTargets(elements.mapNotNull { it.scrollable }),
    )
}

private fun targetNode(
    node: AccessibilityNodeInfo, screen: AndroidScreen, fallback: ElementLocator,
): ObservedTargetNode? {
    val locator = ScreenReader.locatorOf(node, screen.screenWidth, screen.screenHeight) ?: fallback
    return ObservedTargetNode(
        node = node,
        locator = locator,
        bounds = clippedBounds(node, screen.screenWidth, screen.screenHeight),
        windowId = node.windowId,
        state = stateSignature(node),
        context = objectContext(node, screen.screenWidth, screen.screenHeight),
    )
}

private fun containerNode(
    node: AccessibilityNodeInfo, screen: AndroidScreen, fallback: ElementLocator,
): ObservedTargetNode {
    val locator = ScreenReader.locatorOf(node, screen.screenWidth, screen.screenHeight) ?: fallback
    return ObservedTargetNode(
        node = node,
        locator = locator,
        bounds = clippedBounds(node, screen.screenWidth, screen.screenHeight),
        windowId = node.windowId,
        state = stateSignature(node),
        context = objectContext(node, screen.screenWidth, screen.screenHeight),
        key = containerKey(node, screen.screenWidth, screen.screenHeight),
    )
}

/** Device-side verification of the original observation against the live bound target. */
internal class AndroidUseTargetVerifier(private val screen: AndroidScreen) {
    private class LocalScan(
        val clickables: List<AccessibilityNodeInfo>,
        val scrollables: List<AccessibilityNodeInfo>,
        val visited: Int,
        val failed: Boolean,
    )

    private class CheckSession(
        val screen: AndroidScreen, val deadline: Long, val trace: TargetValidationContext? = null,
    ) {
        var sampleReads = 0
        var localVisits = 0
        var timedOut = false

        fun expired(): Boolean = System.nanoTime() > deadline

        fun readAllOnce(allowedWindows: List<AccessibilityWindowInfo>): List<NodeEntry>? {
            if (sampleReads >= 1) return null
            sampleReads += 1
            trace?.let { it.fullTreeReads += 1 }
            val entries = ScreenReader.read(allowedWindows, screen.screenWidth, screen.screenHeight).entries
            if (expired()) timedOut = true
            return entries
        }

        fun scanPoint(
            x: Int, y: Int, windows: List<AccessibilityWindowInfo>,
            targetWindowId: Int?, targetWindowIds: List<Int>, needScrollables: Boolean,
        ): LocalScan {
            val content = ScreenReader.contentWindows(windows)
            val targetIndex = content.indexOfFirst { it.id == targetWindowId }
            if (targetIndex < 0 || content[targetIndex].type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                return LocalScan(emptyList(), emptyList(), 0, true)
            }
            for (i in 0 until targetIndex) {
                if (content[i].id !in targetWindowIds) return LocalScan(emptyList(), emptyList(), 0, true)
            }
            val clickables = mutableListOf<AccessibilityNodeInfo>()
            val scrollables = mutableListOf<AccessibilityNodeInfo>()
            var visited = 0
            var failed = false
            for (w in content.take(targetIndex + 1)) {
                if (w.id !in targetWindowIds) continue
                if (expired()) {
                    timedOut = true
                    return LocalScan(clickables, scrollables, visited, true)
                }
                val root = w.root
                if (root == null) {
                    return LocalScan(clickables, scrollables, visited, true)
                }
                val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
                stack.add(root to 0)
                while (stack.isNotEmpty()) {
                    if (expired()) {
                        timedOut = true
                        return LocalScan(clickables, scrollables, visited, true)
                    }
                    val (node, depth) = stack.removeLast()
                    visited += 1
                    localVisits += 1
                    if (visited > MAX_LOCAL_NODES) {
                        return LocalScan(clickables, scrollables, visited, true)
                    }
                    if (!node.isVisibleToUser) continue
                    val rect = Rect().also { node.getBoundsInScreen(it) }
                    rect.intersect(0, 0, screen.screenWidth, screen.screenHeight)
                    val empty = rect.isEmpty
                    val contains = !empty && rect.contains(x, y)
                    if (contains) {
                        if (node.isClickable && clickables.none { it == node }) clickables += node
                        if (needScrollables && node.isScrollable && node.isEnabled &&
                            scrollables.none { it == node }
                        ) scrollables += node
                    }
                    if (!empty && !contains) continue
                    if (depth >= MAX_LOCAL_DEPTH) continue
                    val count = node.childCount
                    for (i in count - 1 downTo 0) {
                        val child = node.getChild(i) ?: continue
                        stack.add(child to depth + 1)
                    }
                    if (visited > MAX_LOCAL_NODES || expired()) failed = true
                    if (failed) return LocalScan(clickables, scrollables, visited, true)
                }
            }
            return LocalScan(clickables, scrollables, visited, failed)
        }
    }

    private data class Resolved(
        val node: AccessibilityNodeInfo,
        val locator: ElementLocator,
        val originalEntry: NodeEntry,
        val relocatedTo: String?,
        val source: String,
    )

    suspend fun verifyTarget(
        expected: AndroidUseMetadata,
        basis: TargetPolicy.Basis,
        action: TargetPolicy.Action,
        ref: String?,
        snapshotId: String?,
        x: Int?,
        y: Int?,
    ): TargetPolicy.Decision {
        val startedAt = System.nanoTime()
        val context = currentCoroutineContext()
        val validation = context[TargetValidationContext]
        val session = CheckSession(screen, startedAt + VERIFY_BUDGET_NS, validation)
        screen.clearTargetVerification()
        val admission = context[PhoneCallAdmission]
        val dispatch = context[PhoneDispatch]
        val permitted = runCatching { dispatch?.check(); true }.getOrDefault(false)
        val authorized = admission?.androidUse == true && admission.valid() && permitted
        val windows = screen.windows()
        val scope = if (screen.hasDisplay) {
            AndroidUseWindows.readScope(windows, expected, screen.displayId, screen.screenWidth, screen.screenHeight)
        } else AndroidUseWindows.ReadScope.Refused("phone_screen_changed")
        val sameScope = scope is AndroidUseWindows.ReadScope.Ok
        val scopeOk = scope as? AndroidUseWindows.ReadScope.Ok
        val targetWindowId = scopeOk?.target?.id
        val targetWindowIds = scopeOk?.windowIds.orEmpty()
        var source = "none"
        val evidence = screen.targetObservation
        val evidenceOk = evidence != null && evidence.matches(admission, expected, screen)

        fun log(decision: TargetPolicy.Decision) {
            val now = System.nanoTime()
            val elapsed = (now - startedAt) / 1_000_000L
            validation?.decisionFinishedNs = now
            validation?.policyDecision = decision
            val actionId = validation?.actionId ?: 0L
            val toDecision = validation?.let { (now - it.requestStartedNs) / 1_000_000.0 } ?: -1.0
            Log.i(
                "DeckTargetVerify",
                "actionId=$actionId action=$action source=$source policyDecision=$decision " +
                    "policyAllowed=${decision == TargetPolicy.Decision.CONTINUE} elapsedMs=$elapsed " +
                    "requestToDecisionMs=$toDecision sampleReads=${session.sampleReads} " +
                    "localVisits=${session.localVisits} fullTreeReads=${validation?.fullTreeReads ?: 0} " +
                    "fullTreeHashes=${validation?.fullTreeHashes ?: 0}",
            )
        }

        fun finishFailure(decision: TargetPolicy.Decision, code: String): TargetPolicy.Decision {
            screen.clearTargetVerification()
            screen.verificationError = code
            screen.scrollEvidence = null
            log(decision)
            validation?.let {
                it.dispatchProbe = null
                it.observedEffect = null
                TargetActionTrace.outcome(it, "rejected:$decision:$code")
            }
            return decision
        }

        if (!authorized || !sameScope) {
            screen.scrollEvidence = null
            val decision = TargetPolicy.Decision.STOP
            return finishFailure(
                decision,
                targetFailureCode(
                    authorized, sameScope, (scope as? AndroidUseWindows.ReadScope.Refused)?.code,
                    basis, decision, action, false, false, false, false, false, false, false,
                ),
            )
        }
        if (basis == TargetPolicy.Basis.UNCERTAIN) {
            return finishFailure(TargetPolicy.Decision.STOP, "phone_execution_unconfirmed")
        }
        if (basis == TargetPolicy.Basis.NONE) {
            return finishFailure(TargetPolicy.Decision.OBSERVE, "ref_expired")
        }

        var sameMeaning = false
        var unique = false
        var stable = false
        var usable = false
        var unoccluded = false
        var sameContainer = action != TargetPolicy.Action.SCROLL
        var samePoint = action != TargetPolicy.Action.COORDINATE && action != TargetPolicy.Action.DOUBLE
        var editable = action != TargetPolicy.Action.SET_VALUE
        var verifiedNode: AccessibilityNodeInfo? = null
        var verifiedTarget: AccessibilityNodeInfo? = null
        var verifiedScroll: AccessibilityNodeInfo? = null
        var verifiedPoint: Pair<Int, Int>? = null
        var relocatedTo: String? = null
        var newScrollKey: String? = null

        if (action == TargetPolicy.Action.BACK) {
            sameMeaning = true
            unique = true
            stable = screen.hasDisplay && sameScope
            usable = stable
            unoccluded = true
            samePoint = true
            sameContainer = true
            editable = true
        } else if (!evidenceOk || evidence == null) {
            source = "missing-evidence"
        } else {
            source = targetRequestSource(action, ref, snapshotId, x, y) ?: "missing-source"
            when (action) {
                TargetPolicy.Action.ELEMENT, TargetPolicy.Action.SET_VALUE -> {
                    if (source != "element" || !withinDeadline(session)) {
                        // rejected below with explicit false facts
                    } else {
                        val resolved = resolveLive(session, ref!!, snapshotId!!, windows, targetWindowIds)
                        val original = resolved?.let {
                            evidence.sourceFor(it.originalEntry, it.node, it.locator)
                        }
                        val liveLocator = resolved?.locator
                        if (resolved == null || original == null || liveLocator == null) {
                            // missing evidence stays false
                        } else if (action == TargetPolicy.Action.SET_VALUE) {
                            val field = editableFrom(resolved.node) ?: resolved.node.takeIf { ScreenReader.canSetText(it) }
                            if (field == null) {
                                // rejected
                            } else {
                                val fieldLoc = ScreenReader.locatorOf(field, screen.screenWidth, screen.screenHeight)
                                val fieldOriginal = if (field == resolved.node) original
                                else evidence.sourceFor(null, field, fieldLoc ?: liveLocator)
                                if (fieldLoc == null || fieldOriginal == null || !fieldOriginal.editable) {
                                    // rejected
                                } else {
                                    val point = center(field)
                                    val stateOk = sameTargetSemantics(
                                        fieldOriginal.locator, fieldOriginal.state, fieldOriginal.context,
                                        fieldLoc, stateSignature(field), objectContext(field, screen.screenWidth, screen.screenHeight),
                                    )
                                    val sourceOk = fieldOriginal === original || sameTargetSemantics(
                                        original.locator, original.state, original.context,
                                        liveLocator, stateSignature(resolved.node),
                                        objectContext(resolved.node, screen.screenWidth, screen.screenHeight),
                                    )
                                    val pointOk = point != null && pointInside(point.first, point.second, expected) &&
                                        fieldOriginal.bounds.contains(point.first, point.second) && bounds(field).contains(point.first, point.second)
                                    val scan = if (point != null) session.scanPoint(
                                        point.first, point.second, windows, targetWindowId, targetWindowIds, false,
                                    ) else null
                                    val noBlocker = scan != null && !scan.failed &&
                                        scan.clickables.all { related(it, field) }
                                    sameMeaning = stateOk && sourceOk
                                    unique = true
                                    stable = staleSafe(field) == true
                                    usable = field.isEnabled && field.isVisibleToUser && ScreenReader.canSetText(field)
                                    editable = usable
                                    unoccluded = noBlocker
                                    samePoint = pointOk
                                    verifiedNode = resolved.node
                                    verifiedTarget = field
                                    verifiedPoint = point
                                    relocatedTo = resolved.relocatedTo
                                }
                            }
                        } else {
                            val clickable = screen.ancestorOrSelf(resolved.node) { screen.isClickableTarget(it) }
                            val observedClickable = original.clickable
                            val liveClickLoc = clickable?.let { ScreenReader.locatorOf(it, screen.screenWidth, screen.screenHeight) }
                            if (clickable == null || observedClickable == null || liveClickLoc == null) {
                                // rejected
                            } else {
                                val sourceOk = sameTargetSemantics(
                                    original.locator, original.state, original.context,
                                    liveLocator, stateSignature(resolved.node),
                                    objectContext(resolved.node, screen.screenWidth, screen.screenHeight),
                                )
                                val targetOk = sameTargetSemantics(
                                    observedClickable.locator, observedClickable.state, observedClickable.context,
                                    liveClickLoc, stateSignature(clickable),
                                    objectContext(clickable, screen.screenWidth, screen.screenHeight),
                                )
                                val point = center(clickable)
                                val pointOk = point != null && pointInside(point.first, point.second, expected)
                                val scan = if (point != null) session.scanPoint(
                                    point.first, point.second, windows, targetWindowId, targetWindowIds, false,
                                ) else null
                                val noBlocker = scan != null && !scan.failed &&
                                    scan.clickables.all { related(it, clickable) }
                                sameMeaning = sourceOk && targetOk
                                unique = true
                                stable = staleSafe(resolved.node) == true && staleSafe(clickable) == true
                                usable = clickable.isEnabled && clickable.isVisibleToUser
                                unoccluded = noBlocker
                                samePoint = pointOk
                                verifiedNode = resolved.node
                                verifiedTarget = clickable
                                verifiedPoint = point
                                relocatedTo = resolved.relocatedTo
                            }
                        }
                    }
                }

                TargetPolicy.Action.COORDINATE, TargetPolicy.Action.DOUBLE -> {
                    val coordinateSource = source == "coordinate"
                    if (!coordinateSource) {
                        // DOUBLE with a verified element reference has its own branch.
                        if (action == TargetPolicy.Action.DOUBLE && source == "element" && withinDeadline(session)) {
                            val resolved = resolveLive(session, ref!!, snapshotId!!, windows, targetWindowIds)
                            val original = resolved?.let {
                                evidence.sourceFor(it.originalEntry, it.node, it.locator)
                            }
                            val liveLoc = resolved?.locator
                            if (resolved != null && original != null && liveLoc != null) {
                                val rect = bounds(resolved.node)
                                val actual = if (!rect.isEmpty) {
                                    screen.pacing.within(rect.left, rect.top, rect.right, rect.bottom)
                                } else null
                                val pointOk = actual != null && pointInside(actual.first, actual.second, expected) &&
                                    original.bounds.contains(actual.first, actual.second) &&
                                    rect.contains(actual.first, actual.second)
                                val scan = if (actual != null) session.scanPoint(
                                    actual.first, actual.second, windows, targetWindowId, targetWindowIds, false,
                                ) else null
                                val noBlocker = scan != null && !scan.failed &&
                                    scan.clickables.all { related(it, resolved.node) }
                                sameMeaning = sameTargetSemantics(
                                    original.locator, original.state, original.context,
                                    liveLoc, stateSignature(resolved.node),
                                    objectContext(resolved.node, screen.screenWidth, screen.screenHeight),
                                )
                                unique = true
                                stable = staleSafe(resolved.node) == true
                                usable = resolved.node.isEnabled && resolved.node.isVisibleToUser
                                unoccluded = noBlocker
                                samePoint = pointOk
                                verifiedNode = resolved.node
                                verifiedTarget = resolved.node
                                verifiedPoint = actual
                                relocatedTo = resolved.relocatedTo
                            }
                        }
                    } else if (x != null && y != null && withinDeadline(session)) {
                        val originalCandidates = evidence.clickableAt(x, y, targetWindowId)
                        val chosenOriginal = chooseOriginal(originalCandidates, targetWindowId)
                        val originalTarget = chosenOriginal.first
                        if (originalTarget != null && chosenOriginal.second.isEmpty()) {
                            val scan = session.scanPoint(x, y, windows, targetWindowId, targetWindowIds, false)
                            val liveCandidates = scan.clickables.filter { it.windowId == targetWindowId }
                            val chosenLive = chooseLive(liveCandidates)
                            val liveTarget = chosenLive.first
                            if (!scan.failed && liveTarget != null) {
                                val liveLoc = ScreenReader.locatorOf(liveTarget, screen.screenWidth, screen.screenHeight)
                                val unrelated = scan.clickables.filter { !related(it, liveTarget) }
                                if (liveLoc != null) {
                                    sameMeaning = sameTargetSemantics(
                                        originalTarget.locator, originalTarget.state, originalTarget.context,
                                        liveLoc, stateSignature(liveTarget),
                                        objectContext(liveTarget, screen.screenWidth, screen.screenHeight),
                                    )
                                    unique = unrelated.isEmpty() && chosenLive.second && chosenOriginal.second.isEmpty()
                                    stable = staleSafe(liveTarget) == true
                                    usable = liveTarget.isEnabled && liveTarget.isVisibleToUser
                                    unoccluded = !scan.failed && unrelated.isEmpty()
                                    samePoint = pointInside(x, y, expected) &&
                                        originalTarget.bounds.contains(x, y) && bounds(liveTarget).contains(x, y)
                                    verifiedTarget = liveTarget
                                    verifiedPoint = x to y
                                }
                            }
                        }
                    }
                }

                TargetPolicy.Action.SCROLL -> {
                    val previous = screen.scrollEvidence
                    val scopeKey = evidenceScope(admission, expected)
                    val previousValid = previous != null && evidence != null &&
                        previous.observationId == evidence.observationId && previous.scopeKey == scopeKey
                    var originalContainer: ObservedTargetNode? = null
                    var liveNodeResolved: Resolved? = null
                    var liveContainer: AccessibilityNodeInfo? = null
                    var point: Pair<Int, Int>? = null
                    var originalUnique = false
                    if (source == "element" && ref != null && snapshotId != null && withinDeadline(session)) {
                        val resolved = resolveLive(session, ref, snapshotId, windows, targetWindowIds)
                        liveNodeResolved = resolved
                        val original = resolved?.let {
                            evidence.sourceFor(it.originalEntry, it.node, it.locator)
                        }
                        if (resolved != null && original != null) {
                            originalContainer = original.scrollable
                            liveContainer = screen.ancestorOrSelf(resolved.node) { it.isScrollable && it.isEnabled }
                            originalUnique = originalContainer != null
                            val liveLoc = resolved.locator
                            sameMeaning = sameTargetSemantics(
                                original.locator, original.state, original.context,
                                liveLoc, stateSignature(resolved.node),
                                objectContext(resolved.node, screen.screenWidth, screen.screenHeight),
                            )
                        }
                    } else if (source == "coordinate" && x != null && y != null && withinDeadline(session)) {
                        val originalCandidates = evidence.containersAt(x, y)
                        val chosen = chooseOriginalContainers(originalCandidates, targetWindowId)
                        val chosenContainer = chosen.first
                        originalContainer = chosenContainer
                        originalUnique = chosenContainer != null && chosen.second.isEmpty()
                        if (chosenContainer != null && chosen.second.isEmpty()) {
                            val scan = session.scanPoint(x, y, windows, targetWindowId, targetWindowIds, true)
                            val liveCandidates = scan.scrollables.filter { it.windowId == targetWindowId }
                            val key = chosenContainer.key
                            val matching = liveCandidates.filter {
                                containerKey(it, screen.screenWidth, screen.screenHeight) == key
                            }
                            if (!scan.failed && matching.size == 1) {
                                liveContainer = matching[0]
                                val liveLoc = ScreenReader.locatorOf(liveContainer, screen.screenWidth, screen.screenHeight)
                                val noBlocker = scan.clickables.all { related(it, liveContainer) }
                                sameMeaning = liveLoc != null && sameTargetSemantics(
                                    chosenContainer.locator, chosenContainer.state, chosenContainer.context,
                                    liveLoc, stateSignature(liveContainer),
                                    objectContext(liveContainer, screen.screenWidth, screen.screenHeight),
                                ) && containerKey(liveContainer, screen.screenWidth, screen.screenHeight) == key
                                unique = true
                                stable = staleSafe(liveContainer) == true
                                usable = liveContainer.isEnabled && liveContainer.isVisibleToUser && liveContainer.isScrollable
                                unoccluded = !scan.failed && noBlocker
                                point = x to y
                                samePoint = pointInside(x, y, expected) && bounds(liveContainer).contains(x, y)
                            }
                        }
                    } else {
                        // No ref and no point: only an unambiguous original container or a
                        // previously verified same container is valid evidence.
                        if (previousValid) {
                            originalContainer = evidence.scrollContainers.firstOrNull { it.key == previous?.key }
                        } else {
                            val distinct = evidence.scrollContainers
                            if (distinct.size == 1) originalContainer = distinct[0]
                            else {
                                val chosen = chooseOriginalContainers(distinct, targetWindowId)
                                if (chosen.second.isEmpty()) originalContainer = chosen.first
                            }
                        }
                        val container = originalContainer
                        if (container != null) {
                            originalUnique = true
                            val center = container.bounds.let { it.centerX() to it.centerY() }
                            point = center
                            val active = session.scanPoint(
                                center.first, center.second, windows, targetWindowId, targetWindowIds, true,
                            )
                            val liveCandidates = active.scrollables.filter { it.windowId == targetWindowId }
                            val matching = liveCandidates.filter {
                                containerKey(it, screen.screenWidth, screen.screenHeight) == container.key
                            }
                            if (!active.failed && matching.size == 1) {
                                liveContainer = matching[0]
                                val liveLoc = ScreenReader.locatorOf(liveContainer, screen.screenWidth, screen.screenHeight)
                                val noBlocker = active.clickables.all { related(it, liveContainer) }
                                sameMeaning = liveLoc != null && sameTargetSemantics(
                                    container.locator, container.state, container.context,
                                    liveLoc, stateSignature(liveContainer),
                                    objectContext(liveContainer, screen.screenWidth, screen.screenHeight),
                                ) && containerKey(liveContainer, screen.screenWidth, screen.screenHeight) == container.key
                                unique = true
                                stable = staleSafe(liveContainer) == true
                                usable = liveContainer.isEnabled && liveContainer.isVisibleToUser && liveContainer.isScrollable
                                unoccluded = !active.failed && noBlocker
                                samePoint = pointInside(center.first, center.second, expected) &&
                                    bounds(liveContainer).contains(center.first, center.second)
                            }
                        }
                    }
                    val sourceSemanticOk = sameMeaning
                    val container = liveContainer
                    if (originalContainer != null && container != null && sameMeaning) {
                        val liveKey = containerKey(container, screen.screenWidth, screen.screenHeight)
                        val liveContainerLoc = ScreenReader.locatorOf(container, screen.screenWidth, screen.screenHeight)
                        val containerSemanticOk = liveContainerLoc != null && liveKey == originalContainer.key &&
                            sameTargetSemantics(
                                originalContainer.locator, originalContainer.state, originalContainer.context,
                                liveContainerLoc, stateSignature(container),
                                objectContext(container, screen.screenWidth, screen.screenHeight),
                            )
                        sameMeaning = sourceSemanticOk && containerSemanticOk
                        newScrollKey = liveKey
                        val previousStale = previous != null && !previousValid
                        sameContainer = scrollContainerBasisAllows(
                            basis, originalContainer.key, liveKey, previous?.key, previousValid, previousStale,
                        )
                        unique = unique && originalUnique && sameContainer
                        verifiedScroll = container
                        verifiedNode = liveNodeResolved?.node
                        verifiedPoint = point
                        relocatedTo = liveNodeResolved?.relocatedTo
                    } else {
                        sameContainer = false
                        newScrollKey = null
                    }
                }

                TargetPolicy.Action.BACK -> Unit
            }
        }

        val timedOut = session.expired() || session.timedOut
        var decision = if (timedOut) {
            TargetPolicy.Decision.OBSERVE
        } else {
            targetDecision(
                authorized, sameScope, stable, usable, unoccluded, sameMeaning,
                unique, sameContainer, samePoint, editable, basis, action,
            )
        }
        if (timedOut) {
            return finishFailure(TargetPolicy.Decision.OBSERVE, "ref_expired")
        }
        if (decision != TargetPolicy.Decision.CONTINUE) {
            val code = targetFailureCode(
                authorized, sameScope, (scope as? AndroidUseWindows.ReadScope.Refused)?.code,
                basis, decision, action, sameMeaning, unique, stable, usable,
                sameContainer, samePoint, editable,
            )
            return finishFailure(decision, code)
        }
        screen.verifiedNode = verifiedNode
        screen.verifiedTarget = verifiedTarget
        screen.verifiedScroll = verifiedScroll
        screen.verifiedPoint = verifiedPoint
        screen.verifiedRelocatedTo = relocatedTo
        if (action == TargetPolicy.Action.SCROLL && newScrollKey != null && evidence != null) {
            screen.scrollEvidence = ScrollContainerEvidence(
                evidence.observationId, evidenceScope(admission, expected), newScrollKey, verifiedScroll,
            )
        } else if (action != TargetPolicy.Action.ELEMENT) {
            screen.scrollEvidence = null
        }
        log(decision)
        validation?.let { trace ->
            val probeTarget = when (action) {
                TargetPolicy.Action.SCROLL -> verifiedScroll
                TargetPolicy.Action.ELEMENT, TargetPolicy.Action.COORDINATE,
                TargetPolicy.Action.DOUBLE, TargetPolicy.Action.SET_VALUE -> verifiedTarget ?: verifiedNode
                TargetPolicy.Action.BACK -> null
            }
            val related = when (action) {
                TargetPolicy.Action.DOUBLE -> verifiedNode ?: verifiedTarget
                else -> probeTarget
            }
            trace.dispatchProbe = buildEffectProbe(
                action, expected, evidence, targetWindowId, targetWindowIds,
                probeTarget, related, verifiedPoint, verifiedScroll,
            )
            trace.observedEffect = null
        }
        return decision
    }

    private fun withinDeadline(session: CheckSession): Boolean = !session.expired() && !session.timedOut

    private fun resolveLive(
        session: CheckSession, ref: String, snapshotId: String, windows: List<AccessibilityWindowInfo>,
        targetWindowIds: List<Int>,
    ): Resolved? {
        val lookup = screen.ids.lookup(ref, snapshotId) as? NodeIds.Lookup ?: return null
        val entry: NodeEntry
        val snapshot: NodeSnapshot
        val current: Boolean
        when (lookup) {
            is NodeIds.Lookup.Current -> {
                entry = lookup.entry
                snapshot = lookup.snapshot
                current = true
            }
            is NodeIds.Lookup.Old -> {
                entry = lookup.entry
                snapshot = lookup.snapshot
                current = false
            }
            else -> return null
        }
        if (current && screen.unchanged(entry)) {
            val now = ScreenReader.locatorOf(entry.node, screen.screenWidth, screen.screenHeight) ?: return null
            return Resolved(entry.node, now, entry, null, "refresh")
        }
        val allowed = windows.filter { it.id in targetWindowIds }
        val nowEntries = session.readAllOnce(allowed) ?: return null
        if (session.expired() || session.timedOut) return null
        val relocation = relocate(
            entry.locator, snapshot.locators, nowEntries.map { it.locator },
            min(screen.screenWidth, screen.screenHeight),
        )
        if (relocation !is Relocation.Found) return null
        val found = nowEntries.getOrNull(relocation.index) ?: return null
        val now = found.locator
        val renamed = if (now.name != entry.locator.name) now.name else null
        return Resolved(found.node, now, entry, renamed, "relocated")
    }

    private fun editableFrom(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (ScreenReader.canSetText(start) && start.isVisibleToUser) return start
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(start)
        var visited = 0
        while (queue.isNotEmpty() && visited < 256) {
            val n = queue.removeFirst()
            visited++
            if (ScreenReader.canSetText(n) && n.isVisibleToUser) return n
            val children = n.childCount
            for (i in 0 until children) n.getChild(i)?.let(queue::add)
        }
        return null
    }

    private fun staleSafe(node: AccessibilityNodeInfo): Boolean? {
        if (!node.refresh() || !node.isVisibleToUser) return false
        return ScreenReader.locatorOf(node, screen.screenWidth, screen.screenHeight) != null
    }

    private fun bounds(node: AccessibilityNodeInfo): Rect =
        clippedBounds(node, screen.screenWidth, screen.screenHeight)

    private fun center(node: AccessibilityNodeInfo): Pair<Int, Int>? {
        val rect = bounds(node)
        if (rect.isEmpty) return null
        return rect.centerX() to rect.centerY()
    }

    private fun chooseLive(candidates: List<AccessibilityNodeInfo>): Pair<AccessibilityNodeInfo?, Boolean> {
        if (candidates.isEmpty()) return null to false
        val ordered = candidates.sortedBy { bounds(it).width().toLong() * bounds(it).height() }
        val chosen = ordered.first()
        val unrelated = ordered.drop(1).filter { !related(it, chosen) }
        return chosen to unrelated.isEmpty()
    }

    private fun chooseOriginal(
        candidates: List<ObservedTargetNode>, targetWindowId: Int?,
    ): Pair<ObservedTargetNode?, List<ObservedTargetNode>> {
        val scoped = candidates.filter { targetWindowId == null || it.windowId == targetWindowId }
        if (scoped.isEmpty()) return null to emptyList()
        val ordered = scoped.sortedBy { it.bounds.width().toLong() * it.bounds.height() }
        val chosen = ordered.first()
        val unrelated = ordered.drop(1).filter { !related(it.node, chosen.node) }
        return chosen to unrelated
    }

    private fun chooseOriginalContainers(
        candidates: List<ObservedTargetNode>, targetWindowId: Int?,
    ): Pair<ObservedTargetNode?, List<ObservedTargetNode>> {
        val scoped = candidates.filter { targetWindowId == null || it.windowId == targetWindowId }
        if (scoped.isEmpty()) return null to emptyList()
        val ordered = scoped.sortedBy { it.bounds.width().toLong() * it.bounds.height() }
        val chosen = ordered.first()
        val unrelated = ordered.drop(1).filter { !related(it.node, chosen.node) }
        return chosen to unrelated
    }

    private fun buildEffectProbe(
        action: TargetPolicy.Action,
        expected: AndroidUseMetadata,
        evidence: TargetObservationEvidence?,
        targetWindowId: Int?,
        targetWindowIds: List<Int>,
        targetNode: AccessibilityNodeInfo?,
        relatedNode: AccessibilityNodeInfo?,
        point: Pair<Int, Int>?,
        scrollNode: AccessibilityNodeInfo?,
    ): TargetEffectProbe {
        val containers = mutableListOf<TargetEffectContainer>()
        fun addContainer(node: AccessibilityNodeInfo) {
            if (containers.size >= 4 || containers.any { it.node == node }) return
            val fingerprint = containerFingerprint(node, screen) ?: return
            containers += TargetEffectContainer(
                node, containerKey(node, screen.screenWidth, screen.screenHeight), fingerprint,
            )
        }
        if (action == TargetPolicy.Action.SCROLL) {
            scrollNode?.let(::addContainer)
        } else {
            evidence?.scrollContainers?.forEach { addContainer(it.node) }
            screen.scrollEvidence?.node?.let(::addContainer)
        }
        var ancestor = relatedNode ?: targetNode
        var depth = 0
        while (ancestor != null && depth++ < 6) {
            if (ancestor.isScrollable && ancestor.isEnabled) addContainer(ancestor)
            ancestor = ancestor.parent
        }
        val target = targetNode?.let { node ->
            val locator = ScreenReader.locatorOf(node, screen.screenWidth, screen.screenHeight)
            if (locator == null) null else TargetEffectNode(
                node, locator, stateSignature(node), objectContext(node, screen.screenWidth, screen.screenHeight),
            )
        }
        return TargetEffectProbe(
            action = action,
            expected = expected,
            targetWindowId = targetWindowId,
            targetWindowIds = targetWindowIds,
            target = target,
            relatedNode = relatedNode,
            point = point,
            containers = containers,
        )
    }

    /** Recheck the already verified target immediately before the actual event; never a full-tree read. */
    internal fun recheckProbe(probe: TargetEffectProbe, admission: PhoneCallAdmission?, dispatch: PhoneDispatch?): Boolean {
        if (probe.action == TargetPolicy.Action.BACK) return true
        val permitted = runCatching { dispatch?.check(); true }.getOrDefault(false)
        if (admission?.androidUse != true || !admission.valid() || !permitted) return false
        val windows = screen.windows()
        val scope = if (screen.hasDisplay) {
            AndroidUseWindows.readScope(windows, probe.expected, screen.displayId, screen.screenWidth, screen.screenHeight)
        } else AndroidUseWindows.ReadScope.Refused("phone_screen_changed")
        val scopeOk = scope as? AndroidUseWindows.ReadScope.Ok ?: return false
        if (scopeOk.target.id != probe.targetWindowId) return false
        val target = probe.target
        if (target != null) {
            if (!target.node.refresh() || !target.node.isVisibleToUser) return false
            val locator = ScreenReader.locatorOf(target.node, screen.screenWidth, screen.screenHeight) ?: return false
            if (!sameTargetSemantics(
                    target.locator, target.state, target.context,
                    locator, stateSignature(target.node),
                    objectContext(target.node, screen.screenWidth, screen.screenHeight),
                )
            ) return false
        }
        for (container in probe.containers) {
            val fingerprint = containerFingerprint(container.node, screen) ?: return false
            if (fingerprint != container.fingerprint) return false
        }
        val point = probe.point
        if (point != null) {
            val relatedNode = probe.relatedNode ?: return false
            val session = CheckSession(screen, System.nanoTime() + VERIFY_BUDGET_NS)
            val scan = session.scanPoint(
                point.first, point.second, windows, probe.targetWindowId, probe.targetWindowIds, false,
            )
            if (scan.failed || session.timedOut || session.expired()) return false
            if (scan.clickables.any { !related(it, relatedNode) }) return false
        }
        return true
    }

    /** Only a change tied to the verified target/containers can confirm an action effect. */
    internal fun evaluateEffect(probe: TargetEffectProbe): TargetPolicy.Effect {
        var targetChanged = false
        val target = probe.target
        if (target != null) {
            if (!target.node.refresh()) {
                targetChanged = true
            } else if (target.node.isVisibleToUser) {
                val locator = ScreenReader.locatorOf(target.node, screen.screenWidth, screen.screenHeight)
                if (locator == null) {
                    targetChanged = true
                } else if (!sameTargetSemantics(
                        target.locator, target.state, target.context,
                        locator, stateSignature(target.node),
                        objectContext(target.node, screen.screenWidth, screen.screenHeight),
                    )
                ) {
                    targetChanged = true
                }
            }
        }
        var containerChanged = false
        var containerAvailable = probe.containers.isNotEmpty()
        for (container in probe.containers) {
            val fingerprint = containerFingerprint(container.node, screen)
            if (fingerprint == null) {
                if (probe.action == TargetPolicy.Action.SCROLL) containerAvailable = false
                else if (target != null) containerChanged = true
            } else if (fingerprint != container.fingerprint) {
                containerChanged = true
            }
        }
        return classifyTargetEffect(
            probe.action, targetChanged, containerChanged, containerAvailable,
            hasEvidence = target != null || probe.containers.isNotEmpty(),
        )
    }

    private fun pointInside(x: Int, y: Int, expected: AndroidUseMetadata): Boolean =
        x >= expected.bounds.x && y >= expected.bounds.y &&
            x < expected.bounds.x + expected.bounds.width &&
            y < expected.bounds.y + expected.bounds.height

    private fun related(a: AccessibilityNodeInfo, b: AccessibilityNodeInfo): Boolean =
        isDescendant(a, b) || isDescendant(b, a)

    private fun isDescendant(child: AccessibilityNodeInfo, ancestor: AccessibilityNodeInfo): Boolean {
        var p: AccessibilityNodeInfo? = child
        var guard = 0
        while (p != null && guard++ < 256) {
            if (p == ancestor) return true
            p = p.parent
        }
        return false
    }
}

private val LOADING_LABEL = Regex("^(加载中?|正在加载|加载|请稍候|请稍等|等待中|正在处理|处理中|提交中|loading\\.{0,3}|progress|\\d{1,3}%|进度.*)$", RegexOption.IGNORE_CASE)

internal fun isDynamicNoise(className: String?, text: String?, description: String?): Boolean {
    val name = className.orEmpty()
    if (name.contains("Progress", ignoreCase = true) || name.contains("Spinner", ignoreCase = true) ||
        name.contains("Loading", ignoreCase = true)
    ) return true
    val labels = listOf(text.orEmpty().trim(), description.orEmpty().trim())
    return labels.any { label ->
        label.isNotEmpty() && (isCountdownLabel(label) || LOADING_LABEL.matches(label))
    }
}

private fun isDynamicNoiseNode(node: AccessibilityNodeInfo): Boolean =
    isDynamicNoise(node.className?.toString(), node.text?.toString(), node.contentDescription?.toString())

/** Bounded fingerprint of the target-associated container; progress/countdown noise is excluded. */
private fun containerFingerprint(root: AccessibilityNodeInfo, screen: AndroidScreen): String? {
    if (!root.refresh() || !root.isVisibleToUser) return null
    val lines = mutableListOf<String>()
    val visited = intArrayOf(0)
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (++visited[0] > 160 || depth > 12) return
        if (!node.isVisibleToUser) return
        if (node != root && isDynamicNoiseNode(node)) return
        val rect = clippedBounds(node, screen.screenWidth, screen.screenHeight)
        if (rect.isEmpty) return
        val text = node.text?.toString()?.trim().orEmpty()
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        lines += "${node.className}|${node.viewIdResourceName.orEmpty()}|${text}\u001f${description}\u001f" +
            "${stateSignature(node)}|${rect.left},${rect.top},${rect.right},${rect.bottom}"
        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            visit(child, depth + 1)
        }
    }
    visit(root, 0)
    return lines.joinToString("\n")
}

internal fun targetRequestSource(
    action: TargetPolicy.Action, ref: String?, snapshotId: String?, x: Int?, y: Int?,
): String? = when (action) {
    TargetPolicy.Action.ELEMENT, TargetPolicy.Action.SET_VALUE ->
        if (!ref.isNullOrBlank() && !snapshotId.isNullOrBlank()) "element" else null
    TargetPolicy.Action.DOUBLE -> when {
        !ref.isNullOrBlank() && !snapshotId.isNullOrBlank() -> "element"
        x != null && y != null -> "coordinate"
        else -> null
    }
    TargetPolicy.Action.COORDINATE -> if (x != null && y != null) "coordinate" else null
    TargetPolicy.Action.SCROLL -> when {
        !ref.isNullOrBlank() && !snapshotId.isNullOrBlank() -> "element"
        x != null && y != null -> "coordinate"
        else -> "container"
    }
    TargetPolicy.Action.BACK -> "none"
}

internal fun scrollContainerBasisAllows(
    basis: TargetPolicy.Basis, originalKey: String?, liveKey: String?, previousKey: String?,
    previousValid: Boolean, previousStale: Boolean,
): Boolean {
    if (previousStale || originalKey == null || liveKey == null || originalKey != liveKey) return false
    return when (basis) {
        TargetPolicy.Basis.AFTER_SCROLL -> previousValid && previousKey == liveKey
        TargetPolicy.Basis.AFTER_ELEMENT -> if (previousValid) previousKey == liveKey else true
        else -> true
    }
}

internal fun sameTargetSemantics(
    original: ElementLocator, originalState: String, originalContext: String,
    current: ElementLocator, currentState: String, currentContext: String,
): Boolean {
    if (original.role != current.role || original.resourceId != current.resourceId) return false
    if (!sameName(original.name, current.name)) return false
    if (originalState != currentState || originalContext != currentContext) return false
    return original.name.isNotBlank() || !original.resourceId.isNullOrBlank()
}

private fun locatorCompatible(original: ElementLocator, current: ElementLocator): Boolean =
    original.role == current.role && original.resourceId == current.resourceId &&
        sameName(original.name, current.name)

private fun sameName(original: String, current: String): Boolean {
    if (original == current) return true
    return countdownName(original) && countdownName(current) &&
        stripDigits(original) == stripDigits(current)
}

private fun countdownName(name: String): Boolean =
    Regex("^(跳过|倒计时|剩余|等待|稍候|加载中?)\\s*\\d+\\s*(秒|s|S)?$").matches(name.trim())

private fun isCountdownLabel(label: String): Boolean {
    val value = label.trim()
    if (value.isEmpty()) return false
    if (Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?$").matches(value)) return true
    return countdownName(value)
}

private fun stripDigits(name: String): String = name.filterNot { it.isDigit() || it.isWhitespace() }

private fun stateSignature(node: AccessibilityNodeInfo): String = listOf(
    node.isEnabled, node.isCheckable, node.isChecked, node.isSelected, node.isFocused,
    node.isScrollable, node.isClickable, node.isPassword, ScreenReader.canSetText(node),
).joinToString(",")

private fun objectContext(node: AccessibilityNodeInfo, width: Int, height: Int): String {
    var parent: AccessibilityNodeInfo? = node.parent
    var depth = 0
    while (parent != null && depth < 4) {
        if (parent.isScrollable) break
        val labels = mutableListOf<String>()
        val visited = intArrayOf(0)
        if (!collectLabels(parent, node, labels, depth = 0, visited = visited)) return ""
        val meaningful = labels.map { it.trim() }.filter { it.isNotEmpty() && !isCountdownLabel(it) }
            .distinct()
        if (meaningful.isNotEmpty()) return meaningful.joinToString("\u001f")
        parent = parent.parent
        depth++
    }
    return ""
}

private fun collectLabels(
    current: AccessibilityNodeInfo, exclude: AccessibilityNodeInfo,
    out: MutableList<String>, depth: Int, visited: IntArray,
): Boolean {
    if (depth > 8 || ++visited[0] > 80) return false
    if (current == exclude) return true
    if (!current.isVisibleToUser) return true
    val text = current.text?.toString()?.trim().orEmpty()
    val desc = current.contentDescription?.toString()?.trim().orEmpty()
    val label = text.ifEmpty { desc }
    if (label.isNotEmpty()) {
        if (out.size >= 16) return false
        out += label
    }
    for (i in 0 until current.childCount) {
        val child = current.getChild(i) ?: continue
        if (!collectLabels(child, exclude, out, depth + 1, visited)) return false
    }
    return true
}

private fun clippedBounds(node: AccessibilityNodeInfo, width: Int, height: Int): Rect =
    Rect().also { node.getBoundsInScreen(it) }.also { it.intersect(0, 0, width, height) }

private fun containerKey(node: AccessibilityNodeInfo, width: Int, height: Int): String =
    "${node.windowId}|${node.viewIdResourceName.orEmpty()}|${node.className}|" +
        clippedBounds(node, width, height).flattenToString()

private fun evidenceScope(admission: PhoneCallAdmission?, expected: AndroidUseMetadata): String = listOf(
    expected.packageName, expected.user, expected.displayId, expected.displayInstance,
    expected.windowId, expected.generation, admission?.cuaApplicationId,
).joinToString("|")

private const val MAX_LOCAL_NODES = 512
private const val MAX_LOCAL_DEPTH = 80
private const val VERIFY_BUDGET_NS = 250_000_000L
internal const val TARGET_EFFECT_SETTLE_NS = 250_000_000L

/** Extract the policy decision from device facts; kept separate so unit tests exercise the mapping. */
internal fun targetDecision(
    authorized: Boolean,
    sameScope: Boolean,
    stable: Boolean,
    usable: Boolean,
    unoccluded: Boolean,
    sameMeaning: Boolean,
    unique: Boolean,
    sameContainer: Boolean,
    samePoint: Boolean,
    editable: Boolean,
    basis: TargetPolicy.Basis,
    action: TargetPolicy.Action,
): TargetPolicy.Decision = TargetPolicy.check(
    basis,
    action,
    TargetPolicy.Facts(
        authorized = authorized,
        sameScope = sameScope,
        stable = stable,
        usable = usable,
        unoccluded = unoccluded,
        sameMeaning = sameMeaning,
        unique = unique,
        sameContainer = sameContainer,
        samePoint = samePoint,
        editable = editable,
    ),
)

internal fun targetFailureCode(
    authorized: Boolean,
    sameScope: Boolean,
    scopeCode: String?,
    basis: TargetPolicy.Basis,
    decision: TargetPolicy.Decision,
    action: TargetPolicy.Action,
    sameMeaning: Boolean,
    unique: Boolean,
    stable: Boolean,
    usable: Boolean,
    sameContainer: Boolean,
    samePoint: Boolean,
    editable: Boolean,
): String = when {
    !authorized -> "phone_permission_changed"
    !sameScope -> if (scopeCode == "phone_target_changed") "phone_target_changed" else "phone_screen_changed"
    basis == TargetPolicy.Basis.UNCERTAIN -> "phone_execution_unconfirmed"
    decision == TargetPolicy.Decision.OBSERVE -> "ref_expired"
    else -> "ref_expired"
}
