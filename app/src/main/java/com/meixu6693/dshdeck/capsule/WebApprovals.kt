package com.meixu6693.dshdeck.capsule

import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayPlacement
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.ButtonSize
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** Only the originating DSH page owns a decision. No stored grants, answers or timer overrides. */
internal object WebApprovals {
    private data class Request(val owner: Any, val token: String)
    private class Page(val host: String?, val cards: Map<Request, JSONObject>, val reply: (String) -> Unit)
    private val pages = mutableStateMapOf<Any, Page>()
    val waiting get() = pages.isNotEmpty()
    private var popup: OverlayWindow? = null
    private var touched = 0L

    fun update(owner: Any, host: String?, data: JSONObject, reply: (String) -> Unit) {
        if (data.opt("waiting") != true) return clear(owner)
        val rows = data.optJSONArray("cards")
        val cards = buildMap {
            for (index in 0 until (rows?.length() ?: 0)) {
                val card = rows?.optJSONObject(index) ?: continue
                val token = card.optString("token").takeIf { it.length in 1..128 } ?: continue
                if ((card.optJSONArray("questions")?.length() ?: 0) !in 1..128) continue
                put(Request(owner, token), card)
            }
        }
        pages[owner] = Page(host, cards, reply)
    }

    fun clear(owner: Any) {
        pages.remove(owner)
        if (!waiting) dismiss()
    }

    fun dismiss() {
        touched = 0L
        popup?.close()
        popup = null
    }

    fun open(): Boolean {
        if (!waiting) return false
        if (popup?.isOpen == true) return true
        val service = ScreenAccessibility.instance.value ?: return false
        val overlays = service.overlays()
        val window = overlays.open(OverlayPlacement(Gravity.CENTER), onOutside = ::dismiss, secure = true) {
            DeckTheme { Sheet() }
        } ?: return false
        popup = window
        window.onTouch { event ->
            val obscured = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            touched = if (event.flags and obscured == 0 && !overlays.sendingGesture) event.eventTime else 0L
        }
        return true
    }

    @Composable
    private fun Sheet() {
        val config = LocalConfiguration.current
        val colors = DeckTheme.colors
        val cards = pages.values.flatMap { it.cards.keys }
        var selected by remember { mutableStateOf(cards.singleOrNull()) }
        val request = selected
        val page = request?.let { pages[it.owner] }
        val card = request?.let { page?.cards?.get(it) }
        if (request != null && card == null) {
            LaunchedEffect(request) { dismiss() }
            return
        }
        Column(Modifier.width((config.screenWidthDp - 24).coerceIn(1, 368).dp)
            .heightIn(max = (config.screenHeightDp - 32).coerceIn(1, 610).dp)
            .clip(DeckShapes.Card).background(colors.surface).border(1.dp, colors.edge, DeckShapes.Card)
            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.deck_waiting), Modifier.weight(1f), fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, color = colors.ink)
                DeckButton(stringResource(R.string.deck_collapse), ::dismiss, kind = ButtonKind.Text, size = ButtonSize.Small)
            }
            if (request == null || page == null || card == null) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (cards.isEmpty()) Text(stringResource(R.string.deck_open_dsh), color = colors.ink2)
                    for (item in cards) {
                        val origin = pages[item.owner] ?: continue
                        val row = origin.cards[item] ?: continue
                        Column(Modifier.fillMaxWidth().clip(DeckShapes.Chip).background(colors.fill)
                            .clickable { selected = item }.padding(12.dp)) {
                            Source(origin, row)
                            Text(row.optJSONArray("questions")?.optJSONObject(0)?.optString("title").orEmpty(), color = colors.ink)
                        }
                    }
                }
            } else key(request) {
                Form(page, request, card)
            }
        }
    }

    @Composable
    private fun Source(page: Page, card: JSONObject) {
        val origin = page.host ?: stringResource(R.string.deck_local_dsh)
        Text(origin + " · " + card.optString("session"), color = DeckTheme.colors.ink2, fontSize = 13.sp)
    }

    @Composable
    private fun ColumnScope.Form(page: Page, request: Request, card: JSONObject) {
        val colors = DeckTheme.colors
        val questions = card.optJSONArray("questions") ?: return
        var answers by remember { mutableStateOf(List(questions.length()) { emptySet<Int>() }) }
        var persist by remember { mutableStateOf(false) }
        val until = card.optLong("until", 0L)
        val seconds by produceState(0L, until) {
            if (until > 0L) do {
                value = ((until - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000
                if (value > 0) delay(500)
            } while (value > 0)
        }
        // One scrolling surface lets a swipe continue from the explanation into any
        // options, including long rows and multi-question batches. Actions stay fixed.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Source(page, card)
            repeat(questions.length()) { index ->
                val q = questions.optJSONObject(index) ?: return@repeat
                Text(q.optString("title"), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = colors.ink)
                val detail = q.optString("detail")
                if (detail.isNotBlank()) Text(detail, fontSize = 14.sp, lineHeight = 21.sp, color = colors.ink2)
                val multi = q.optBoolean("multiple")
                val choices = q.optJSONArray("options")
                val count = choices?.length() ?: if (q.has("allow")) 2 else 0
                repeat(count) choice@{ pos ->
                    val option = choices?.optJSONObject(pos)
                    val label = if (choices != null) option?.optString("label") ?: return@choice
                        else if (pos == 0) q.optString("allow") else stringResource(R.string.deck_reject)
                    val chosen = answers[index]
                    val checked = pos in chosen
                    Row(Modifier.fillMaxWidth().clip(DeckShapes.Chip)
                        .background(if (checked) colors.accentSoft else colors.fill).clickable {
                            val updated = if (!multi) setOf(pos) else if (checked) chosen - pos else chosen + pos
                            answers = answers.toMutableList().apply { set(index, updated) }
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
                if (q.optBoolean("remember")) {
                    Row(Modifier.fillMaxWidth().clickable { persist = !persist }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(persist, null)
                        Text(stringResource(R.string.deck_remember_choice), Modifier.padding(start = 10.dp), color = colors.ink)
                    }
                }
            }
        }
        val label = if (until == 0L) stringResource(R.string.deck_reply)
            else stringResource(R.string.deck_reply_time, seconds)
        DeckButton(label, {
            if (touched == 0L || SystemClock.uptimeMillis() - touched !in 0L..1500L ||
                pages[request.owner]?.cards?.get(request) !== card || ScreenAccessibility.instance.value == null ||
                (until > 0L && System.currentTimeMillis() >= until)) return@DeckButton
            val choices = JSONArray()
            for (answer in answers) choices.put(JSONArray(answer.sorted()))
            val reply = JSONObject().put("token", request.token).put("choices", choices).put("remember", persist)
            dismiss()
            runCatching { page.reply(reply.toString()) }
        }, Modifier.fillMaxWidth(), enabled = answers.all { it.isNotEmpty() } && (until == 0L || seconds > 0L),
            size = ButtonSize.Medium)
    }
}
