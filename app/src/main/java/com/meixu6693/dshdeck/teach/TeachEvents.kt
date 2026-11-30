package com.meixu6693.dshdeck.teach

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.core.learn.memory.SensitiveFilter
import com.meixu6693.dshdeck.core.learn.teach.TEACH_MAIN_DISPLAY
import com.meixu6693.dshdeck.core.learn.teach.TeachEventKind
import com.meixu6693.dshdeck.core.learn.teach.TeachObservation

/** 把一次无障碍事件抄成纯数据。不保留节点，也不在这里写日志。 */
object TeachEvents {
    /** Keep a few visible, non-input labels from the demonstrated app at the time the user stops. */
    @Suppress("DEPRECATION")
    fun finishingLabels(packageName: String): List<String> {
        val service = ScreenAccessibility.instance.value ?: return emptyList()
        val application = service.windowsOn(TEACH_MAIN_DISPLAY).firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (it.isFocused || it.isActive)
        } ?: return emptyList()
        val root = application.root ?: return emptyList()
        if (root.packageName?.toString() != packageName) {
            root.recycle()
            return emptyList()
        }
        val nodes = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        val labels = linkedSetOf<String>()
        var visited = 0
        try {
            while (nodes.isNotEmpty() && visited++ < 150 && labels.size < 16) {
                val node = nodes.removeFirst()
                try {
                    if (!node.isVisibleToUser || node.isPassword || node.isEditable) continue
                    if (!node.isClickable) {
                        val label = (node.text ?: node.contentDescription)?.toString()?.trim()
                        if (label != null && label.length in 1..80 && SensitiveFilter.hit(label) == null) labels += label
                    }
                    val children = minOf(node.childCount, 150 - nodes.size)
                    repeat(children) { index -> node.getChild(index)?.let(nodes::addLast) }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            nodes.forEach { it.recycle() }
        }
        return labels.toList()
    }

    fun capture(event: AccessibilityEvent, displayId: Int): TeachObservation? {
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> TeachEventKind.Click
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> TeachEventKind.LongClick
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> TeachEventKind.Text
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> TeachEventKind.Scroll
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> TeachEventKind.Window
            else -> return null
        }
        val source = try {
            event.source
        } catch (e: Exception) {
            null
        }
        return try {
            val password = event.isPassword || source?.isPassword == true
            val raw = if (password) null else event.text?.joinToString(" ")?.take(200)?.takeIf { it.isNotBlank() }
            TeachObservation(
                atMs = event.eventTime,
                kind = kind,
                packageName = event.packageName?.toString(),
                className = if (password) null else (source?.className ?: event.className)?.toString(),
                title = if (kind == TeachEventKind.Window) raw else null,
                text = raw,
                description = if (password) null else (source?.contentDescription ?: event.contentDescription)?.toString(),
                viewId = if (password) null else source?.viewIdResourceName,
                password = password,
                displayId = displayId,
            )
        } finally {
            try {
                source?.recycle()
            } catch (e: Exception) {
                // 节点已经回收
            }
        }
    }
}
