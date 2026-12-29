package com.meixu6693.dshdeck.cap.phone.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.assistant.AssistantWindow
import com.meixu6693.dshdeck.core.cap.phone.GesturePacing
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.Verification
import com.meixu6693.dshdeck.harness.PhoneDispatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The interactive Web turn uses the usual ScreenPort, app approvals, tool runner and journal.
 * No shell, virtual display, clipboard, display screenshots or unscoped gesture fallback.
 */
internal class BasicScreen(
    private val service: ScreenAccessibility,
    private val generation: Long,
) : ScreenPort {
    private val app = service.application as DeckApp
    override val appAccess get() = app.appAccess
    private val ids = NodeIds(keep = 1)
    private var observed: AndroidUseMetadata? = null

    companion object {
        // AccessibilityWindowInfo has no public owner UID. A same-named app in another
        // enabled profile must never inherit this profile's signed DSH approval.
        fun singleProfile(context: Context): Boolean = runCatching {
            context.getSystemService(UserManager::class.java).userProfiles.singleOrNull() == Process.myUserHandle()
        }.getOrDefault(false)
    }

    fun connected() = ScreenAccessibility.instance.value === service && AssistantWindow.primaryUnlocked(app)

    private fun allowed(pkg: String) = pkg != app.packageName && !appAccess.sensitiveUi &&
        appAccess.current().denial(pkg) == null && !app.phone.smsLogin.isPrivate(pkg)

    private data class Window(val info: AccessibilityWindowInfo, val meta: AndroidUseMetadata)

    @Suppress("DEPRECATION")
    private fun window(): Window? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !connected() || !singleProfile(app)) return null
        val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val size = Point().also { display.getRealSize(it) }
        val windows = service.windowsOn(Display.DEFAULT_DISPLAY)
        val focus = windows.singleOrNull { it.isFocused } ?: return null
        if (focus.type != AccessibilityWindowInfo.TYPE_APPLICATION || !focus.isActive ||
            focus.displayId != Display.DEFAULT_DISPLAY || focus.isInPictureInPictureMode) return null
        val root = service.rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (root.windowId != focus.id || !allowed(pkg)) return null
        val target = AndroidUseWindows.resolve(windows, pkg, size.x, size.y)?.target ?: return null
        if (target.id != focus.id || target.packageName != pkg) return null
        val user = AppCopyReader.myUser
        return Window(focus, AndroidUseMetadata(pkg, user, Display.DEFAULT_DISPLAY, generation,
            "display:0:user:$user:window:${focus.id}", size.x, size.y, target.bounds ?: return null,
            "main:0:gen:$generation"))
    }

    fun metadata(): AndroidUseMetadata? = window()?.meta

    private fun checked(dispatch: PhoneDispatch): Window {
        val expected = dispatch.readTarget?.metadata ?: throw PhoneDispatch.Refused("phone_metadata_unavailable")
        val current = window() ?: throw PhoneDispatch.Refused("phone_metadata_unavailable")
        dispatch.checkTarget(current.meta.packageName, current.meta.user, requireForeground = true)
        // The harness adds a page epoch to the display generation before issuing the permit.
        if (current.meta.copy(generation = expected.generation) != expected) dispatch.check("phone_screen_changed")
        return current
    }

    private suspend fun read(register: Boolean): ScreenSnapshot = withContext(Dispatchers.IO) {
        val dispatch = PhoneDispatch.current()
        val expected = dispatch?.readTarget?.metadata
        // The launch tool can peek before a window has been authorized. Never expose its contents.
        if (dispatch == null || expected == null) {
            if (register) throw PhoneDispatch.Refused("phone_metadata_unavailable")
            return@withContext ScreenSnapshot(snapshotId(), null, emptyList(), 1, 1, hasWindow = false)
        }
        val before = checked(dispatch)
        val read = ScreenReader.read(listOf(before.info), expected.displayWidth, expected.displayHeight)
        if (read.passwordField || read.topPackage != expected.packageName ||
            read.entries.any { it.node.windowId != before.info.id || it.node.packageName?.toString() != expected.packageName }
        ) dispatch.check("phone_permission_denied")
        checked(dispatch)
        val snapshot = NodeSnapshot(snapshotId(), read.entries)
        if (register) {
            ids.put(snapshot)
            observed = expected
        }
        ScreenSnapshot(snapshot.id, expected.packageName, read.entries.map { it.element },
            expected.displayWidth, expected.displayHeight, windows = read.windows, androidUseWindow = expected)
    }

    override suspend fun snapshot() = read(true)
    override suspend fun peek() = read(false)
    // ScreenSession.captureWindow already checked the password-free tree through peek().
    // Keep the registered tree and reject any change of focus across the asynchronous capture.
    override suspend fun screenshotPng(): ByteArray? = withContext(Dispatchers.IO) {
        val dispatch = PhoneDispatch.current() ?: return@withContext null
        if (dispatch.readTarget?.admission?.captureOnly != true ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return@withContext null
        val window = checked(dispatch)
        val bytes = service.takeAppScreenshotPng(window.info.id) ?: return@withContext null
        checked(dispatch)
        read(register = false)
        bytes
    }
    override suspend fun listApps() = launchableApps(service.packageManager, service.packageName)
    override suspend fun waitStable(timeoutMs: Long) = true

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        val dispatch = PhoneDispatch.current() ?: return ActionResult.Failed("phone_permission_changed")
        dispatch.checkTarget(packageName, AppCopyReader.myUser, requireForeground = false)
        if (cold || !allowed(packageName) || !singleProfile(app)) return ActionResult.Failed("phone_permission_denied")
        ids.clear()
        observed = null
        return if (launchMainApp(service, packageName, dispatch::mark)) ActionResult.Ok()
        else ActionResult.Failed("app_not_found")
    }

    private fun byRef(ref: String?, id: String?) = if (ref == null || id == null) null
        else (ids.lookup(ref, id) as? NodeIds.Lookup.Current)?.entry

    // Resolve a point only to a control in the last authorized tree. Never send the point
    // to the display, where a newly opened app or system dialog could receive it.
    private fun at(x: Int, y: Int, scrolling: Boolean, endX: Int = x, endY: Int = y): NodeEntry? {
        val candidates = ids.current()?.entries ?: return null
        return candidates.asSequence().filter {
            if (scrolling) it.element.scrollable else it.element.clickable
        }.mapNotNull { entry ->
            val rect = Rect().also(entry.node::getBoundsInScreen)
            if (rect.contains(x, y) && rect.contains(endX, endY)) entry to rect.width().toLong() * rect.height() else null
        }.minByOrNull { it.second }?.first
    }

    private suspend fun perform(
        entry: NodeEntry?, action: Int, args: Bundle? = null,
    ): ActionResult = withContext(Dispatchers.IO) {
        val dispatch = PhoneDispatch.current() ?: throw PhoneDispatch.Refused("phone_permission_changed")
        val target = checked(dispatch)
        if (entry == null || dispatch.readTarget?.metadata != observed ||
            !entry.unchanged(target.meta.displayWidth, target.meta.displayHeight)
        ) return@withContext ActionResult.Failed("ref_expired")
        fun allowed(node: AccessibilityNodeInfo) = node.windowId == target.info.id &&
            node.packageName?.toString() == target.meta.packageName && !node.isPassword && node.isEnabled
        if (!allowed(entry.node)) return@withContext ActionResult.Failed("unsupported")
        val node = if (action == AccessibilityNodeInfo.ACTION_CLICK) {
            if (dispatch.readTarget?.admission?.nativeAction != null &&
                (!entry.element.clickable || !AndroidScreen.isClickableTarget(entry.node))
            ) return@withContext ActionResult.Failed("ref_expired")
            // Only a parent that was already clickable in the authorized tree may receive the tap.
            val candidate = AndroidScreen.ancestorOrSelf(entry.node) { AndroidScreen.isClickableTarget(it) }
                ?: return@withContext tapLabel(dispatch, target, entry)
            val control = ids.current()?.entries?.firstOrNull { it.element.clickable && it.node == candidate }
                ?: return@withContext ActionResult.Failed("unsupported")
            if (control !== entry && (!control.unchanged(target.meta.displayWidth, target.meta.displayHeight) ||
                    !Rect().also(control.node::getBoundsInScreen).contains(entry.element.centerX, entry.element.centerY))
            ) return@withContext ActionResult.Failed("ref_expired")
            if (!allowed(control.node) || !AndroidScreen.isClickableTarget(control.node))
                return@withContext ActionResult.Failed("unsupported")
            control.node
        } else {
            if (entry.node.actionList.none { it.id == action }) return@withContext ActionResult.Failed("unsupported")
            entry.node
        }
        checked(dispatch)
        dispatch.mark()
        if (!node.performAction(action, args)) return@withContext ActionResult.Failed("action_failed")
        ActionResult.Ok(verification = if (args != null) Verification.UNKNOWN else null)
    }

    // A custom view may expose a label without ACTION_CLICK. DSH owns the explicit
    // system-input decision. Never retry a dispatched action, or send a caller's raw point.
    private suspend fun tapLabel(dispatch: PhoneDispatch, target: Window, entry: NodeEntry): ActionResult {
        val route = dispatch.readTarget?.admission?.refSystemInput
            ?: return ActionResult.Failed("unsupported")
        val e = entry.element
        if (e.name.isBlank() || e.editable || e.secret || e.clickable || entry.node.isCheckable)
            return ActionResult.Failed("unsupported")
        val x = e.centerX
        val y = e.centerY
        val bounds = Rect().also(entry.node::getBoundsInScreen)
        val candidate = ClickFallback.Candidate(entry, bounds.left, bounds.top, bounds.right, bounds.bottom,
            e.name, entry.locator.resourceId, e.scrollable, entry.node.className?.toString() == "android.webkit.WebView")
        val meta = target.meta
        if (ClickFallback.pickTarget(x, y, meta.displayWidth, meta.displayHeight, listOf(candidate)) == null)
            return ActionResult.Failed("unsupported")
        dispatch.checkPoint(x, y)
        if (!route) return ActionResult.Failed("system_input_required")
        val accepted = service.taps(Display.DEFAULT_DISPLAY, x.toFloat(), y.toFloat(), 1, GesturePacing.TAP_MS, 0) {
            val current = checked(dispatch)
            if (current.info.id != target.info.id || !entry.unchanged(meta.displayWidth, meta.displayHeight) ||
                !entry.node.isEnabled || entry.node.isPassword || entry.node.isCheckable ||
                entry.node.packageName?.toString() != meta.packageName || entry.node.windowId != current.info.id ||
                Rect().also(entry.node::getBoundsInScreen) != bounds
            ) dispatch.check("phone_screen_changed")
            // The service has already made its own overlays touch-through. Reject a keyboard,
            // dialog or other app intersecting the tap, even when the main window retains focus.
            val covered = service.windowsOn(Display.DEFAULT_DISPLAY).any { window ->
                window.id != current.info.id && window.layer >= current.info.layer &&
                    Rect().also(window::getBoundsInScreen).contains(x, y) &&
                    !(window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                        window.root?.packageName?.toString() == app.packageName)
            }
            if (covered) dispatch.check("phone_screen_changed")
            dispatch.mark()
        }
        return if (accepted) ActionResult.Ok() else ActionResult.Failed("action_failed")
    }

    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
        val action = PhoneDispatch.current()?.readTarget?.admission?.nativeAction
        return perform(byRef(ref, snapshotId), action?.let(ScreenReader::controlAction) ?: AccessibilityNodeInfo.ACTION_CLICK)
    }

    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        val control = at(x, y, false) ?: return ActionResult.Failed("unsupported")
        return perform(control, AccessibilityNodeInfo.ACTION_CLICK)
    }

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
        val field = byRef(ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        if (!field.element.editable || field.element.secret) return ActionResult.Failed("not_editable")
        return perform(field, AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        })
    }

    override suspend fun clearText(ref: String?, snapshotId: String?) = typeText(ref, snapshotId, "")

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) =
        perform(byRef(ref, snapshotId), if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        val entry = at(x1, y1, true, x2, y2) ?: return ActionResult.Failed("not_scrollable")
        val action = when {
            y1 == y2 && x1 > x2 -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            y1 == y2 && x1 < x2 -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
            x1 == x2 && y1 > y2 -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            x1 == x2 && y1 < y2 -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            else -> return ActionResult.Failed("unsupported")
        }
        val id = if (x1 == x2 && entry.node.actionList.none { it.id == action.id }) {
            if (y1 > y2) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        } else action.id
        return perform(entry, id)
    }

    override suspend fun back(): ActionResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ActionResult.Failed("unsupported")
        val dispatch = PhoneDispatch.current() ?: return ActionResult.Failed("phone_permission_changed")
        val current = checked(dispatch)
        if (dispatch.readTarget?.metadata != observed) return ActionResult.Failed("phone_screen_changed")
        // Back has no display parameter. Only send it with exclusive, verified main focus.
        val all = service.windowsOnAllDisplays
        for (i in 0 until all.size()) {
            if (all.valueAt(i).any { it.isFocused && it.id != current.info.id })
                return ActionResult.Failed("phone_screen_changed")
        }
        checked(dispatch)
        dispatch.mark()
        return if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) ActionResult.Ok()
        else ActionResult.Failed("action_failed")
    }

    override suspend fun pressKey(keyCode: Int) = ActionResult.Failed("unsupported")
}
