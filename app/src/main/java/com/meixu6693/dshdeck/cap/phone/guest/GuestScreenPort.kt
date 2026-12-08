package com.meixu6693.dshdeck.cap.phone.guest

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.meixu6693.dshdeck.cap.phone.a11y.PhoneOcr
import com.meixu6693.dshdeck.cap.phone.a11y.snapshotId
import com.meixu6693.dshdeck.core.device.guest.GuestCommand
import com.meixu6693.dshdeck.core.device.guest.GuestObservation
import com.meixu6693.dshdeck.core.device.guest.GuestOperation
import com.meixu6693.dshdeck.core.device.guest.GuestReply
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.VisibleTextLine
import java.io.Closeable
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class GuestScreenPort(
    private val slot: GuestConnections.Slot,
    private val runKey: String,
    private val selected: () -> Boolean,
    private val width: Int,
    private val height: Int,
) : ScreenPort, Closeable {
    /** Freeze the installation identity at task creation. A new pairing never takes over a live task. */
    private val instance = slot.identity()
    private val lock = Mutex()
    private var reference: Pair<GuestPeer, GuestObservation>? = null
    private var claimed = false
    @Volatile private var closed = false
    @Volatile private var opened = false
    val acquired: Boolean get() = opened

    private fun peer(): GuestPeer? {
        if (closed || !selected() || instance == null || slot.identity() != instance) return null
        val peer = slot.peer.value?.takeIf { it.instance == instance } ?: return null
        if (!claimed) claimed = slot.claim(runKey)
        return peer.takeIf { claimed }
    }

    private suspend fun request(peer: GuestPeer, command: GuestCommand): GuestReply =
        try { peer.request(command.copy(lease = runKey)) } catch (_: IOException) { GuestReply(error = UNAVAILABLE) }

    private suspend fun observe(peer: GuestPeer, operation: GuestOperation): GuestObservation? =
        request(peer, GuestCommand(operation)).screen

    fun peerAvailable(): Boolean = !closed && selected() && instance != null &&
        slot.identity() == instance && slot.peer.value?.instance == instance

    suspend fun connected(): Boolean = lock.withLock {
        val current = peer() ?: return false
        request(current, GuestCommand(GuestOperation.Probe)).error == null
    }

    override suspend fun snapshot(): ScreenSnapshot = observation(register = true)

    override suspend fun peek(): ScreenSnapshot = observation(register = false)

    private suspend fun observation(register: Boolean): ScreenSnapshot = lock.withLock {
        val current = peer()
        val operation = if (register) GuestOperation.Snapshot else GuestOperation.Peek
        val observed = current?.let { observe(it, operation) }
        if (register) reference = if (current != null && observed != null) current to observed else null
        observed?.snapshot() ?: ScreenSnapshot(snapshotId(), null, emptyList(), width, height, captureError = UNAVAILABLE)
    }

    override suspend fun isProtected(): Boolean = peek().protected

    suspend fun packages(): List<String?> {
        val current = peek()
        return current.windows.filter { it.type == "application" }.map { it.packageName }
            .ifEmpty { listOf(current.packageName) }
    }

    override suspend fun screenshotPng(): ByteArray? = lock.withLock {
        val current = peer() ?: return null
        val screen = observe(current, GuestOperation.Peek) ?: return null
        if (screen.protected || screen.packageName == null) return null
        request(current, GuestCommand(GuestOperation.Screenshot, expectedPackage = screen.packageName))
            .image?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
    }

    suspend fun preview(): Bitmap? = screenshotPng()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    override suspend fun readVisibleText(): List<VisibleTextLine>? = preview()?.let { PhoneOcr.read(it) }

    override suspend fun listApps(): List<Pair<String, String>> = lock.withLock {
        val current = peer() ?: return emptyList()
        request(current, GuestCommand(GuestOperation.Apps)).apps.map { it.packageName to it.label }
    }

    private suspend fun apply(command: GuestCommand): ActionResult = lock.withLock {
        val current = peer() ?: return ActionResult.Failed(UNAVAILABLE)
        var observed = reference?.takeIf { it.first === current }?.second
        if (observed == null && command.operation == GuestOperation.Open) observed = observe(current, GuestOperation.Snapshot)
        if (observed == null || (command.snapshot != null && command.snapshot != observed.id)) return ActionResult.Failed("ref_expired")
        if (observed.protected) return ActionResult.Failed("screen_protected")
        com.meixu6693.dshdeck.harness.PhoneDispatch.current()?.let { dispatch ->
            dispatch.checkTarget(
                if (command.operation == GuestOperation.Open) command.text else observed.packageName,
                null, requireForeground = command.operation != GuestOperation.Open,
            )
            dispatch.mark()
        }
        val reply = request(current, command.copy(snapshot = observed.id, expectedPackage = observed.packageName))
        reference = null
        reply.error?.let { return ActionResult.Failed(it) }
        if (command.operation == GuestOperation.Open) opened = true
        ActionResult.Ok(verification = reply.status, secret = reply.secret)
    }

    override suspend fun tapRef(ref: String, snapshotId: String) = apply(GuestCommand(GuestOperation.Tap, snapshot = snapshotId, ref = ref))
    override suspend fun tapXY(x: Int, y: Int) = apply(GuestCommand(GuestOperation.Tap, coordinates = listOf(x, y)))
    override suspend fun doubleTapRef(ref: String, snapshotId: String) = apply(GuestCommand(GuestOperation.DoubleTap, snapshot = snapshotId, ref = ref))
    override suspend fun doubleTapXY(x: Int, y: Int) = apply(GuestCommand(GuestOperation.DoubleTap, coordinates = listOf(x, y)))
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = apply(GuestCommand(GuestOperation.Type, snapshot = snapshotId, ref = ref, text = text))
    override suspend fun clearText(ref: String?, snapshotId: String?) = apply(GuestCommand(GuestOperation.Clear, snapshot = snapshotId, ref = ref))
    override suspend fun typeAt(x: Int, y: Int, text: String): ActionResult {
        val tap = tapXY(x, y)
        if (tap !is ActionResult.Ok) return tap
        snapshot()
        return typeText(null, null, text)
    }

    override suspend fun clearAt(x: Int, y: Int): ActionResult {
        val tap = tapXY(x, y)
        if (tap !is ActionResult.Ok) return tap
        snapshot()
        return clearText(null, null)
    }

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = apply(GuestCommand(GuestOperation.Scroll, snapshot = snapshotId, ref = ref, down = down))
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = apply(
        GuestCommand(GuestOperation.Swipe, coordinates = listOf(x1, y1, x2, y2), durationMs = durationMs),
    )
    override suspend fun back() = apply(GuestCommand(GuestOperation.Back))
    override suspend fun pressKey(keyCode: Int) =
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK) back() else ActionResult.Failed("unsupported")

    override suspend fun openApp(packageName: String, cold: Boolean) =
        apply(GuestCommand(GuestOperation.Open, text = packageName))

    override suspend fun waitStable(timeoutMs: Long): Boolean {
        val before = peek()
        if (before.captureError != null) return false
        delay(timeoutMs.coerceIn(0, 250))
        val after = peek()
        return after.captureError == null && before.elements == after.elements && before.packageName == after.packageName
    }

    suspend fun handOver(): Boolean = lock.withLock {
        val current = peer() ?: return false
        reference = null
        request(current, GuestCommand(GuestOperation.HandOver)).error == null
    }

    suspend fun handBack(): Boolean = lock.withLock {
        val current = peer() ?: return false
        reference = null
        val observed = observe(current, GuestOperation.HandBack) ?: return false
        reference = current to observed
        true
    }

    override fun close() {
        closed = true
        slot.release(runKey)
    }

    private companion object {
        const val UNAVAILABLE = "phone_unavailable"
    }
}
