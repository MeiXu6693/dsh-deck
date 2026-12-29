package com.meixu6693.dshdeck.capsule

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayHost
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayPlacement
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneControl
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.ButtonSize
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.webshell.PhonePreviewPopup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Only the originating DSH page owns a decision. No stored grants, answers or timer overrides. */
internal object WebApprovals {
    private sealed interface Choice
    private data class Request(val owner: Any, val token: String) : Choice
    private data class HandoffChoice(val call: PhoneControl.Handoff) : Choice
    private object OpenDsh : Choice
    private class Draft(count: Int) {
        val answers = mutableStateOf(List(count) { emptySet<Int>() })
        val custom = mutableStateOf(List(count) { "" })
        val engaged = mutableStateOf(false)
        val persist = mutableStateOf(false)
        var submittedAt by mutableIntStateOf(-1)
    }
    private data class Page(val host: String?, val cards: Map<Request, JSONObject>, val other: Boolean, val reply: (String) -> Unit)
    private val pages = mutableStateMapOf<Any, Page>()
    // In memory only, keyed by the original page and opaque pending token.
    private val drafts = mutableMapOf<Request, Draft>()
    private val arrival = linkedSetOf<Request>()
    val waiting get() = pages.isNotEmpty()
    private var popup: OverlayWindow? = null
    private var inPage: Pair<Any, ComponentDialog>? = null
    private val overlayTouch = Touch()
    private var editing = false
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val expire = Runnable { refresh() }

    fun update(owner: Any, host: String?, data: JSONObject, reply: (String) -> Unit) {
        if (data.opt("waiting") != true) return clearCards(owner)
        val rows = data.optJSONArray("cards")
        val cards = buildMap {
            for (index in 0 until (rows?.length() ?: 0)) {
                val card = rows?.optJSONObject(index) ?: continue
                val token = card.optString("token").takeIf { it.length in 1..128 } ?: continue
                if ((card.optJSONArray("questions")?.length() ?: 0) !in 1..128) continue
                put(Request(owner, token), card)
            }
        }
        val old = pages[owner]
        val other = data.optBoolean("other", cards.isEmpty())
        if (old == null || old.cards.keys != cards.keys) DeckLog.overlay("overlay pending count=${cards.size} other=$other")
        for ((key, card) in cards) {
            val previous = old?.cards?.get(key) ?: continue
            if (card.optBoolean("sending") && !previous.optBoolean("sending")) DeckLog.overlay("overlay received by DSH page")
            if (card.optInt("failures") > previous.optInt("failures")) DeckLog.overlay("overlay answer failed")
        }
        pages[owner] = Page(host, cards, other, reply)
        refresh()
    }

    fun clear(owner: Any) {
        inPage?.takeIf { it.first === owner }?.second?.dismiss()
        clearCards(owner)
    }

    private fun clearCards(owner: Any) {
        if (pages.remove(owner) == null) return
        DeckLog.overlay("overlay cleared")
        refresh()
    }

    // Drop only the expired presentation. DSH owns the answer, timeout and any hold.
    // Its page may be backgrounded when the Android indicator needs to go out.
    private fun refresh() {
        handler.removeCallbacks(expire)
        val now = System.currentTimeMillis()
        var next = Long.MAX_VALUE
        for ((owner, page) in pages.toMap()) {
            val live = page.cards.filterValues { card ->
                val until = card.optLong("until")
                if (until > now) next = minOf(next, until)
                until <= 0L || until > now
            }
            if (live.size == page.cards.size) continue
            DeckLog.overlay("overlay expired")
            if (live.isEmpty() && !page.other) pages.remove(owner)
            else pages[owner] = page.copy(cards = live)
        }
        val liveCards = pages.values.flatMapTo(linkedSetOf()) { it.cards.keys }
        drafts.keys.retainAll(liveCards)
        arrival.retainAll(liveCards)
        arrival.addAll(liveCards)
        if (next < Long.MAX_VALUE) handler.postDelayed(expire, next - now)
        if (!waiting && WebPhoneTurns.awaitingHandoff.value == null) dismiss()
    }

    fun dismiss() {
        editing = false
        overlayTouch.reset()
        popup?.close()
        popup = null
    }

    fun open(): Boolean {
        // The DSH pending entry mirrors this same wait. It can outlive the page.
        val handoff = WebPhoneTurns.awaitingHandoff.value
        if (!waiting && handoff == null) return false
        if (popup?.isOpen == true || inPage?.second?.isShowing == true) return true
        val service = ScreenAccessibility.instance.value ?: return false
        val overlays = service.overlays()
        // The keyboard is a separate Android window. Its taps must not discard an answer.
        val window = overlays.open(OverlayPlacement(Gravity.CENTER), onOutside = { if (!editing) dismiss() },
            filterObscuredTouches = true) {
            DeckTheme { Sheet(overlays) }
        } ?: return false
        popup = window
        window.onBack(::dismiss)
        DeckLog.overlay(if (handoff == null) "overlay opened" else "overlay handoff opened")
        window.onTouch { event -> overlayTouch.record(event, overlays.sendingGesture) }
        return true
    }

    private class Touch {
        private var at = 0L
        fun reset() { at = 0L }
        fun record(event: MotionEvent, automated: Boolean) {
            val obscured = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            at = if (event.flags and obscured == 0 && !automated) event.eventTime else 0L
        }
        fun consume(): Boolean {
            val time = at
            reset()
            return time != 0L && SystemClock.uptimeMillis() - time in 0L..1500L
        }
    }

    /** Both DSH pages can only show the current phone request. Confirmation stays on Android,
     * including when the user has turned off the floating window. */
    fun showHandoff(activity: ComponentActivity, owner: Any, request: PhoneControl.Handoff, owns: () -> Boolean): Boolean {
        fun active() = !activity.isFinishing && !activity.isDestroyed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && owns()
        if (!active() || WebPhoneTurns.handoffRun(request) == null) return false
        if (popup?.isOpen == true || inPage?.second?.isShowing == true) return true
        val touch = Touch()
        val dialog = object : ComponentDialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                touch.record(event, ScreenAccessibility.instance.value?.overlays()?.sendingGesture == true)
                return super.dispatchTouchEvent(event)
            }
        }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setContentView(ComposeView(activity).apply {
            filterTouchesWhenObscured = true
            setContent {
                DeckTheme {
                    val config = LocalConfiguration.current
                    Panel((config.screenHeightDp - 32).coerceAtLeast(1).dp, dialog::dismiss) {
                        Handoff(request, touch, ::active, dialog::dismiss, activity.lifecycleScope)
                    }
                }
            }
        })
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = dialog.dismiss()
        }
        dialog.setOnDismissListener {
            activity.lifecycle.removeObserver(observer)
            if (inPage?.second === dialog) inPage = null
        }
        dialog.show()
        inPage = owner to dialog
        activity.lifecycle.addObserver(observer)
        return true
    }

    @Composable
    private fun Panel(
        height: androidx.compose.ui.unit.Dp, close: () -> Unit, step: ((Int) -> Unit)? = null,
        body: @Composable ColumnScope.() -> Unit,
    ) {
        val colors = DeckTheme.colors
        val width = (LocalConfiguration.current.screenWidthDp - 24).coerceIn(1, 368).dp
        Column(Modifier.width(width).heightIn(max = minOf(610.dp, height))
            .clip(DeckShapes.Card).background(colors.surface).border(1.dp, colors.edge, DeckShapes.Card)
            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.deck_waiting), Modifier.weight(1f), fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (step != null) {
                    IconButton({ step(-1) }, Modifier.size(40.dp)) {
                        Icon(DeckIcons.Back, stringResource(R.string.deck_previous_request), tint = colors.ink)
                    }
                    IconButton({ step(1) }, Modifier.size(40.dp)) {
                        Icon(DeckIcons.Forward, stringResource(R.string.deck_next_request), tint = colors.ink)
                    }
                }
                DeckButton(stringResource(R.string.deck_collapse), close, kind = ButtonKind.Text, size = ButtonSize.Small)
            }
            body()
        }
    }

    @Composable
    private fun Sheet(overlays: OverlayHost) {
        val config = LocalConfiguration.current
        val colors = DeckTheme.colors
        val area = remember(overlays, config.screenHeightDp, config.screenWidthDp) { overlays.area() }
        val ime by remember(overlays) { overlays.imeTop() }.collectAsState(initial = null)
        val bottom = minOf(ime ?: area.height, area.height - area.insetBottom)
        val height = with(LocalDensity.current) { (bottom - area.insetTop).coerceAtLeast(1).toDp() }
        LaunchedEffect(bottom, area) {
            popup?.place(OverlayPlacement(Gravity.CENTER, y = (bottom + area.insetTop - area.height) / 2))
        }
        val live by WebPhoneTurns.awaitingHandoff.collectAsState()
        // Keep the selected token and arrival order even if DSH reorders the
        // list or publishes a new request while the keyboard is open.
        val available = buildSet<Choice> {
            for (request in arrival) if (pages[request.owner]?.cards?.containsKey(request) == true) add(request)
            live?.let { add(HandoffChoice(it)) }
            if (pages.values.any { it.other }) add(OpenDsh)
        }
        val order = remember { linkedSetOf<Choice>() }
        val items = order.filter { it in available } + available.filterNot { it in order }
        SideEffect { order.retainAll(available); order.addAll(available) }
        var selected by remember { mutableStateOf(items.firstOrNull()) }
        val item = selected
        val index = items.indexOf(item)
        if (item == null || index < 0) {
            // Never put a different decision under a finger after expiry or submission.
            LaunchedEffect(item) { dismiss() }
            return
        }
        val step: ((Int) -> Unit)? = if (items.size < 2) null else { direction ->
            overlayTouch.reset()
            selected = items[(index + direction + items.size) % items.size]
        }
        Panel(maxOf(1.dp, height - 16.dp), ::dismiss, step) {
            key(item) {
                when (item) {
                    is HandoffChoice -> Handoff(item.call, overlayTouch, { ScreenAccessibility.instance.value != null },
                        ::dismiss, rememberCoroutineScope())
                    OpenDsh -> Text(stringResource(R.string.deck_open_dsh), color = colors.ink2)
                    is Request -> {
                        val page = pages[item.owner]
                        val card = page?.cards?.get(item)
                        if (page != null && card != null) {
                            val draft = drafts.getOrPut(item) { Draft(card.getJSONArray("questions").length()) }
                            Form(page, item, card, draft)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ColumnScope.Handoff(
        request: PhoneControl.Handoff, touch: Touch, active: () -> Boolean, close: () -> Unit, scope: CoroutineScope,
    ) {
        val waiting by WebPhoneTurns.awaitingHandoff.collectAsState()
        if (waiting != request) {
            LaunchedEffect(request) { close() }
            return
        }
        val run = WebPhoneTurns.handoffRun(request)
        val colors = DeckTheme.colors
        if (run == null) {
            Text(stringResource(R.string.phone_handoff_not_waiting), color = colors.ink2)
            return
        }
        val state by run.state.collectAsState()
        val main = run.controllingMainScreen
        val moved = PhonePreviewPopup.handlingOnMain(run)
        val app = LocalContext.current.applicationContext
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableIntStateOf(0) }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            run.takeoverMessage(state)?.let { Text(it, color = colors.ink, fontSize = 16.sp, lineHeight = 23.sp) }
            Text(stringResource(when {
                moved -> R.string.deck_handoff_finish
                main -> R.string.deck_handoff_main
                else -> R.string.deck_handoff_preview
            }), color = colors.ink2)
            if (problem != 0) Text(stringResource(problem), color = colors.bad)
        }
        if (moved) return
        DeckButton(stringResource(if (main) R.string.action_hand_back else R.string.action_take_over), {
            if (busy) return@DeckButton
            if (!touch.consume()) {
                problem = R.string.deck_reply_obscured
                return@DeckButton
            }
            if (!active() || WebPhoneTurns.handoffRun(request) !== run ||
                PhonePreviewPopup.handlingOnMain(run)) {
                problem = R.string.phone_handoff_not_waiting
                return@DeckButton
            }
            busy = true
            scope.launch {
                val error = WebPhoneTurns.openHandoff(app, request.session, request.callId, main)
                if (error == null) close() else {
                    problem = error
                    busy = false
                }
            }
        }, Modifier.fillMaxWidth(), enabled = !busy, size = ButtonSize.Medium)
    }

    @Composable
    private fun Source(page: Page, card: JSONObject) {
        val origin = page.host ?: stringResource(R.string.deck_local_dsh)
        Text(origin + " · " + card.optString("session"), color = DeckTheme.colors.ink2, fontSize = 13.sp)
    }

    @Composable
    private fun ColumnScope.Form(page: Page, request: Request, card: JSONObject, draft: Draft) {
        val colors = DeckTheme.colors
        val questions = card.optJSONArray("questions") ?: return
        val failures = card.optInt("failures")
        val sending = draft.submittedAt == failures
        var problem by remember(failures) { mutableIntStateOf(if (failures > 0) R.string.deck_reply_failed else 0) }
        val busy = sending || card.optBoolean("sending")
        var answers by draft.answers
        var custom by draft.custom
        var engaged by draft.engaged
        var editor by remember { mutableIntStateOf(-1) }
        var persist by draft.persist
        val until = card.optLong("until")
        val seconds by produceState(0L, until) {
            if (until > 0L) do {
                value = ((until - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000
                if (value > 0) delay(500)
            } while (value > 0)
        }
        val window = popup
        DisposableEffect(window, editor >= 0) {
            editing = editor >= 0
            window?.setFocusable(editing)
            window?.onBack { if (editor >= 0) editor = -1 else dismiss() }
            onDispose {
                if (popup === window) editing = false
                window?.setFocusable(false)
            }
        }
        fun engage() {
            if (engaged) return
            engaged = true
            // Only notify DSH of the first edit. No draft content crosses the bridge.
            runCatching { page.reply(JSONObject().put("token", request.token).put("editing", true).toString()) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Source(page, card)
            repeat(questions.length()) { index ->
                val q = questions.optJSONObject(index) ?: return@repeat
                Text(q.optString("title"), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = colors.ink)
                val detail = q.optString("detail")
                if (detail.isNotBlank()) Text(detail, fontSize = 14.sp, lineHeight = 21.sp, color = colors.ink2)
                val multi = q.optBoolean("multiple")
                val writable = q.optBoolean("custom") && !q.has("allow")
                val choices = q.optJSONArray("options")
                val count = choices?.length() ?: if (q.has("allow")) 2 else 0
                repeat(count) choice@{ pos ->
                    val option = choices?.optJSONObject(pos)
                    val label = if (choices != null) option?.optString("label") ?: return@choice
                        else if (pos == 0) q.optString("allow") else stringResource(R.string.deck_reject)
                    val chosen = answers[index]
                    val checked = pos in chosen
                    Row(Modifier.fillMaxWidth().clip(DeckShapes.Chip)
                        .background(if (checked) colors.accentSoft else colors.fill).clickable(enabled = !busy) {
                            val updated = if (!multi) setOf(pos) else if (checked) chosen - pos else chosen + pos
                            answers = answers.toMutableList().apply { set(index, updated) }
                            if (writable) {
                                if (!multi) custom = custom.toMutableList().apply { set(index, "") }
                                engage()
                            }
                            editor = -1
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (multi) Checkbox(checked, null) else RadioButton(checked, null)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(label, fontSize = 15.sp, lineHeight = 21.sp, color = colors.ink)
                            option?.optString("detail")?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = colors.ink2, fontSize = 13.sp, lineHeight = 19.sp)
                            }
                        }
                    }
                }
                if (writable) {
                    val hint = stringResource(if (multi && count > 0) R.string.deck_answer_extra else R.string.deck_answer_hint)
                    if (editor == index) {
                        val focus = remember { FocusRequester() }
                        val keyboard = LocalSoftwareKeyboardController.current
                        DeckTextField(custom[index], { value ->
                            custom = custom.toMutableList().apply { set(index, value) }
                            if (!multi && value.isNotBlank()) answers = answers.toMutableList().apply { set(index, emptySet()) }
                            engage()
                        }, Modifier.focusRequester(focus), enabled = !busy, placeholder = { Text(hint) }, maxLines = 5)
                        LaunchedEffect(focus) {
                            focus.requestFocus()
                            keyboard?.show()
                        }
                    } else {
                        Text(custom[index].ifBlank { hint }, Modifier.fillMaxWidth().clip(DeckShapes.Button)
                            .background(colors.fill).clickable(enabled = !busy) { editor = index }
                            .padding(14.dp), color = if (custom[index].isBlank()) colors.ink3 else colors.ink)
                    }
                }
                if (q.optBoolean("remember")) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { persist = !persist }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(persist, null)
                        Text(stringResource(R.string.deck_remember_choice), Modifier.padding(start = 10.dp), color = colors.ink)
                    }
                }
            }
        }
        val ready = answers.indices.all { answers[it].isNotEmpty() || custom[it].isNotBlank() }
        if (problem != 0 && !busy) Text(stringResource(problem), color = colors.bad, fontSize = 13.sp)
        val label = when {
            card.optBoolean("sending") -> stringResource(R.string.deck_reply_waiting)
            sending -> stringResource(R.string.deck_reply_sending)
            !ready && questions.length() > 1 -> stringResource(R.string.deck_reply_incomplete)
            until > 0L -> stringResource(R.string.deck_reply_time, seconds)
            else -> stringResource(R.string.deck_reply)
        }
        DeckButton(label, {
            if (busy || !ready) return@DeckButton
            if (!overlayTouch.consume()) {
                problem = R.string.deck_reply_obscured
                DeckLog.overlay("overlay blocked touch")
                return@DeckButton
            }
            val live = pages[request.owner]
            val current = live?.cards?.get(request)
            if (live == null || current == null || current.optBoolean("sending") || ScreenAccessibility.instance.value == null ||
                current.optLong("until") in 1L..System.currentTimeMillis()) {
                problem = R.string.deck_reply_stale
                refresh()
                return@DeckButton
            }
            val choices = JSONArray()
            for (answer in answers) choices.put(JSONArray(answer.sorted()))
            val reply = JSONObject().put("token", request.token).put("choices", choices)
                .put("custom", JSONArray(custom)).put("remember", persist)
            editor = -1
            draft.submittedAt = failures
            problem = 0
            DeckLog.overlay("overlay submitting")
            // DSH removes the request on success. A rejected reply updates the same card.
            runCatching { live.reply(reply.toString()) }.onFailure {
                draft.submittedAt = -1
                problem = R.string.deck_reply_failed
                DeckLog.overlay("overlay delivery failed")
            }
        }, Modifier.fillMaxWidth(), enabled = !busy && ready && (until == 0L || seconds > 0L),
            size = ButtonSize.Medium)
    }
}
