package com.meixu6693.dshdeck.core.screen.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object ScreenText {
    /** 一行一个元素:`@e3 button "搜索" (500,50)`,中心点与点按坐标同为 0–999;超预算时截断并在末尾说明剩余数量。 */
    fun render(s: ScreenSnapshot, maxChars: Int = 6000): String {
        val lines = s.elements.filter { it.meaningful }.map { line(it, s) }
        val out = StringBuilder()
        var shown = 0
        for (l in lines) {
            val remaining = lines.size - shown - 1
            // 预留页脚空间,保证整体不超预算
            val reserve = if (remaining > 0) footer(remaining).length + 1 else 0
            if (out.length + l.length + 1 + reserve > maxChars) break
            out.append(l).append('\n')
            shown++
        }
        val hidden = lines.size - shown
        if (hidden > 0) out.append(footer(hidden))
        return out.toString().trimEnd('\n').let { if (it.length > maxChars) it.take(maxChars) else it }
    }

    private fun footer(n: Int) = "…$n more nodes not shown; scroll or narrow the range"

    private fun line(e: UiElement, s: ScreenSnapshot): String {
        val name = if (e.name.isBlank()) "" else " \"${e.name.replace('\n', ' ')}\""
        return "${e.ref} ${e.role}$name${if (e.hint) " hint" else ""} (${normalize(e.centerX, s.width)},${normalize(e.centerY, s.height)})"
    }
}

object ScreenJson {
    /**
     * observe 的元素数组;center 换成与 tap 坐标相同的 0–999(像素只在端口内部用);bounds 换成 size=[宽,高](同一网格,省两个冗余角坐标)。
     * 交互状态只从这一屏的快照输出:可点击、可编辑、聚焦、禁用、勾选/选中/展开,以及子节点的可点击祖先引用(同一快照)。
     * 返回数组与被截掉的元素数。
     */
    fun elements(s: ScreenSnapshot, maxElements: Int, explicitActions: Boolean = false): Pair<JsonArray, Int> {
        val all = s.elements.filter { it.meaningful }
        val actionable = actionableParents(s)
        val arr = buildJsonArray {
            for (e in all.take(maxElements)) add(buildJsonObject {
                put("ref", e.ref)
                put("role", e.role)
                put("name", e.name)
                put("center", buildJsonObject { put("x", normalize(e.centerX, s.width)); put("y", normalize(e.centerY, s.height)) })
                if (e.bounds.size == 4) put("size", JsonArray(listOf(JsonPrimitive(e.bounds[2] - e.bounds[0]), JsonPrimitive(e.bounds[3] - e.bounds[1]))))
                e.resourceId?.let { put("resourceId", it) }
                if (e.hint) put("hint", true)
                if (explicitActions || e.clickable) put("clickable", e.clickable)
                if (explicitActions || e.editable) put("editable", e.editable)
                if (explicitActions && e.longClickable) put("longClickable", true)
                if (explicitActions && e.contextClickable) put("contextClickable", true)
                if (e.focused) put("focused", true)
                if ("disabled" in e.states) put("enabled", false)
                if ("checked" in e.states) put("checked", true)
                if ("selected" in e.states) put("selected", true)
                if ("expanded" in e.states) put("expanded", true)
                actionable[e.ref]?.let { put("actionableParent", it) }
            })
        }
        return arr to (all.size - arr.size).coerceAtLeast(0)
    }

    /** 同一快照的窗口树里,没有可点击标记的节点若处在某个可点击且有 ref 的祖先内,给出该祖先 ref。 */
    private fun actionableParents(s: ScreenSnapshot): Map<String, String> {
        if (s.windows.isEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        fun walk(nodes: List<UiTreeNode>, clickableAncestor: String?) {
            for (node in nodes) {
                val ref = node.ref
                if (ref != null && !node.clickable && clickableAncestor != null) out[ref] = clickableAncestor
                val next = if (node.clickable && ref != null) ref else clickableAncestor
                if (node.children.isNotEmpty()) walk(node.children, next)
            }
        }
        for (window in s.windows) walk(window.nodes, null)
        return out
    }
}
