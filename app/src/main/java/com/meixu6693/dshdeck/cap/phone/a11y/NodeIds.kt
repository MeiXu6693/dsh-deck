package com.meixu6693.dshdeck.cap.phone.a11y

import android.view.accessibility.AccessibilityNodeInfo
import com.meixu6693.dshdeck.core.cap.phone.PHONE_SNAPSHOT_PREFIX
import com.meixu6693.dshdeck.core.screen.uistate.ElementLocator
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import java.util.UUID

/** 手机读屏的 snapshotId:手机的前缀加随机串(看编号就知道是手机的,和网页的分得开)。 */
internal fun snapshotId(): String = PHONE_SNAPSHOT_PREFIX + UUID.randomUUID()

/** 快照里的一个元素:交给模型的 [element]、认元素用的 [locator]、可直接操作的 [node]。 */
internal class NodeEntry(val element: UiElement, val locator: ElementLocator, val node: AccessibilityNodeInfo) {
    // A recycled list item can keep the same node id while changing its label and position.
    fun unchanged(width: Int, height: Int): Boolean =
        node.refresh() && ScreenReader.locatorOf(node, width, height) == locator.copy(context = null)
}

internal class NodeSnapshot(val id: String, val entries: List<NodeEntry>) {
    val locators: List<ElementLocator> get() = entries.map { it.locator }
}

/**
 * 编号登记表:每次快照重新编号(@e1 起),只认最近几次快照的编号。
 * 最新快照的编号可以直接用;更早的快照只拿来按原元素特征重新定位。
 */
internal class NodeIds(private val keep: Int = 4) {
    sealed interface Lookup {
        class Current(val entry: NodeEntry, val snapshot: NodeSnapshot) : Lookup
        class Old(val entry: NodeEntry, val snapshot: NodeSnapshot) : Lookup
        data object Unknown : Lookup
    }

    private val history = ArrayDeque<NodeSnapshot>()

    @Synchronized
    fun put(snapshot: NodeSnapshot) {
        history.addFirst(snapshot)
        while (history.size > keep) history.removeLast()
    }

    @Synchronized
    fun clear() { history.clear() }

    @Synchronized
    fun current(): NodeSnapshot? = history.firstOrNull()

    @Synchronized
    fun lookup(ref: String, snapshotId: String): Lookup {
        val i = history.indexOfFirst { it.id == snapshotId }
        if (i < 0) return Lookup.Unknown
        val snap = history[i]
        // Stable refs are model-visible opaque ids: the number in @eN is not
        // necessarily the element's position after refs are stabilized across
        // reads, so resolve by the exact ref string stored in this snapshot.
        val entry = snap.entries.firstOrNull { it.element.ref == ref } ?: return Lookup.Unknown
        return if (i == 0) Lookup.Current(entry, snap) else Lookup.Old(entry, snap)
    }
}
