package com.meixu6693.dshdeck.cap.phone.guest

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityService
import com.meixu6693.dshdeck.cap.phone.a11y.NodeEntry
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenRead
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenReader
import com.meixu6693.dshdeck.cap.phone.a11y.launchableApps
import com.meixu6693.dshdeck.cap.phone.a11y.snapshotId
import com.meixu6693.dshdeck.core.device.guest.GuestApp
import com.meixu6693.dshdeck.core.device.guest.GuestCommand
import com.meixu6693.dshdeck.core.device.guest.GuestObservation
import com.meixu6693.dshdeck.core.device.guest.GuestOperation
import com.meixu6693.dshdeck.core.device.guest.GuestReply
import com.meixu6693.dshdeck.core.screen.uistate.DOUBLE_TAP_GAP_MS
import com.meixu6693.dshdeck.core.screen.uistate.Verification
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Executes only typed screen operations on Android's main display inside the selected container. */
internal class GuestDevice {
    private data class Observed(
        val id: String, val at: Long, val window: Long, val screen: ScreenRead, val width: Int, val height: Int,
    )
    private var observation: Observed? = null
    private var handedOver = false
    private var secureWindow: Long? = null
    private var lease: String? = null

    fun reconnect() { observation = null }

    suspend fun execute(command: GuestCommand): GuestReply = withContext(Dispatchers.Main.immediate) {
        val a11y = ScreenAccessibility.instance.value ?: return@withContext error("phone_unavailable")
        if (command.lease.isNullOrBlank()) return@withContext error("phone_unavailable")
        if (command.lease != lease) {
            observation = null
            handedOver = false
            lease = command.lease
        }
        when (command.operation) {
            GuestOperation.Probe -> GuestReply()
            GuestOperation.Apps -> GuestReply(apps = launchableApps(a11y.packageManager, a11y.packageName).map { GuestApp(it.first, it.second) })
            GuestOperation.Snapshot, GuestOperation.Peek -> observe(a11y, register = command.operation == GuestOperation.Snapshot)
            GuestOperation.Screenshot -> picture(a11y, command.expectedPackage)
            GuestOperation.HandOver -> {
                observation = null
                handedOver = true
                GuestReply()
            }
            GuestOperation.HandBack -> {
                handedOver = false
                observe(a11y, register = true)
            }
            else -> act(a11y, command)
        }
    }

    private fun read(a11y: ScreenAccessibility, id: String): Observed {
        val wm = a11y.getSystemService(WindowManager::class.java)
        @Suppress("DEPRECATION")
        val metrics = android.util.DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        val window = ScreenAccessibility.windowGeneration()
        val screen = ScreenReader.read(a11y.windowsOn(Display.DEFAULT_DISPLAY), metrics.widthPixels, metrics.heightPixels)
        return Observed(id, SystemClock.elapsedRealtime(), window, screen, metrics.widthPixels, metrics.heightPixels)
    }

    private fun protected(a11y: ScreenAccessibility, state: Observed): Boolean =
        state.screen.passwordField || secureWindow == state.window || state.screen.topPackage == a11y.packageName

    private fun observe(a11y: ScreenAccessibility, register: Boolean): GuestReply {
        val state = read(a11y, snapshotId())
        if (state.window != ScreenAccessibility.windowGeneration()) return error("screen_changed")
        if (register) observation = state
        val isProtected = protected(a11y, state)
        return GuestReply(screen = GuestObservation(
            state.id, state.screen.topPackage,
            if (isProtected) emptyList() else state.screen.entries.map(NodeEntry::element),
            if (isProtected) emptyList() else state.screen.windows,
            state.width, state.height, state.screen.anyAppWindow, isProtected,
        ))
    }

    private suspend fun picture(a11y: ScreenAccessibility, expected: String?): GuestReply {
        val before = read(a11y, "")
        if (before.screen.topPackage == null || before.screen.topPackage != expected) return error("screen_changed")
        if (protected(a11y, before)) return error("screen_protected")
        return when (val shot = a11y.takeMainScreenshot()) {
            ScreenAccessibility.MainShot.Secure -> {
                secureWindow = before.window
                error("screen_protected")
            }
            is ScreenAccessibility.MainShot.Ok -> {
                val bitmap = shot.bitmap
                if (before.window != ScreenAccessibility.windowGeneration()) {
                    bitmap.recycle()
                    error("screen_changed")
                } else withContext(Dispatchers.Default) {
                    val scale = (1024f / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
                    val scaled = if (scale == 1f) bitmap else Bitmap.createScaledBitmap(bitmap,
                        (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true)
                    try {
                        val bytes = ByteArrayOutputStream().apply { scaled.compress(Bitmap.CompressFormat.PNG, 100, this) }
                        GuestReply(image = Base64.getEncoder().encodeToString(bytes.toByteArray()))
                    } finally {
                        if (scaled !== bitmap) scaled.recycle()
                        bitmap.recycle()
                    }
                }
            }
            is ScreenAccessibility.MainShot.Failed -> error("capture_unavailable")
        }
    }

    private suspend fun act(a11y: ScreenAccessibility, command: GuestCommand): GuestReply {
        if (handedOver) return error("waiting_for_user")
        val prior = observation ?: return error("ref_expired")
        if (command.snapshot != prior.id || SystemClock.elapsedRealtime() - prior.at > SNAPSHOT_TTL_MS) return error("ref_expired")
        val current = read(a11y, prior.id)
        if (current.screen.topPackage != prior.screen.topPackage || current.window != prior.window ||
            current.screen.hash != prior.screen.hash || current.window != ScreenAccessibility.windowGeneration()) return error("ref_expired")
        if (command.expectedPackage != current.screen.topPackage) return error("screen_changed")
        if (protected(a11y, current)) return error("screen_protected")
        val entry = command.ref?.let { ref -> current.screen.entries.firstOrNull { it.element.ref == ref } ?: return error("ref_expired") }
        observation = null
        return when (command.operation) {
            GuestOperation.Open -> open(a11y, command.text)
            GuestOperation.Back -> result(a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            GuestOperation.Tap, GuestOperation.DoubleTap -> tap(a11y, current, entry, command)
            GuestOperation.Swipe -> swipe(a11y, current, command.coordinates, command.durationMs)
            GuestOperation.Scroll -> {
                val action = if (command.down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                val scroll = entry ?: current.screen.entries.firstOrNull { it.element.scrollable }
                if (scroll?.node?.performAction(action) == true) GuestReply()
                else {
                    val top = current.height / 4
                    val bottom = current.height * 3 / 4
                    val y = if (command.down) bottom to top else top to bottom
                    swipe(a11y, current, listOf(current.width / 2, y.first, current.width / 2, y.second), 400)
                }
            }
            GuestOperation.Type, GuestOperation.Clear -> {
                val target = entry ?: current.screen.entries.firstOrNull { it.element.focused && it.element.editable }
                    ?: return error("no_input_focus")
                if (!target.element.editable || target.element.secret) return error("screen_protected")
                val text = if (command.operation == GuestOperation.Clear) "" else command.text ?: return error("invalid_input")
                if (text.length > 16_000) return error("invalid_input")
                val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                if (!target.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) error("input_failed")
                else GuestReply(status = if (!target.node.refresh()) Verification.UNKNOWN
                    else if (ScreenReader.fieldText(target.node, target.element.placeholder, text).orEmpty() == text) Verification.MATCH
                    else Verification.MISMATCH)
            }
            else -> error("unsupported")
        }
    }

    private fun open(a11y: ScreenAccessibility, packageName: String?): GuestReply {
        if (packageName == null || packageName == a11y.packageName || !PACKAGE.matches(packageName)) return error("app_not_found")
        val intent = a11y.packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return error("app_not_found")
        return runCatching { a11y.startActivity(intent); GuestReply() }.getOrElse { error("app_not_found") }
    }

    private suspend fun tap(a11y: ScreenAccessibility, state: Observed, entry: NodeEntry?, command: GuestCommand): GuestReply {
        val single = command.operation == GuestOperation.Tap
        if (single && entry?.node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return GuestReply()
        val point = entry?.element?.let { listOf(it.centerX, it.centerY) } ?: command.coordinates
        if (!valid(point, state, 2)) return error("invalid_coordinates")
        return result(a11y.taps(Display.DEFAULT_DISPLAY, point[0].toFloat(), point[1].toFloat(), if (single) 1 else 2, 45, DOUBLE_TAP_GAP_MS))
    }

    private suspend fun swipe(a11y: ScreenAccessibility, state: Observed, point: List<Int>, duration: Long): GuestReply {
        if (!valid(point, state, 4)) return error("invalid_coordinates")
        val path = Path().apply { moveTo(point[0].toFloat(), point[1].toFloat()); lineTo(point[2].toFloat(), point[3].toFloat()) }
        return result(a11y.gesture(Display.DEFAULT_DISPLAY, path, duration.coerceIn(100, 2_000)))
    }

    private fun valid(point: List<Int>, state: Observed, size: Int): Boolean =
        point.size == size && point.indices.all { point[it] in 0 until if (it % 2 == 0) state.width else state.height }

    private fun result(ok: Boolean) = if (ok) GuestReply() else error("action_failed")
    private fun error(code: String) = GuestReply(error = code)

    private companion object {
        val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+")
        const val SNAPSHOT_TTL_MS = 90_000L
    }
}
