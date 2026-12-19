package com.meixu6693.dshdeck.core.screen.uistate

import kotlin.math.hypot
import kotlin.math.min

/**
 * 给模型看的一屏:[elements] 的 ref 已换成模型编号,[snapshotId] 是这块屏的前缀加序号("p1"、"w2"…);
 * [port] 是端口原样的快照,[toPort] 是模型编号 → 端口编号。
 */
data class ModelSnapshot(
    val snapshotId: String,
    val port: ScreenSnapshot,
    val elements: List<UiElement>,
    val toPort: Map<String, String>,
) {
    /** 换成模型编号的快照;不可逆判定、坐标换算都用它。 */
    val screen: ScreenSnapshot by lazy {
        val refs = toPort.entries.associate { (model, original) -> original to model }
        port.copy(
            snapshotId = snapshotId,
            elements = elements,
            windows = port.windows.map { window -> window.copy(nodes = window.nodes.map { it.withRefs(refs) }) },
        )
    }
}

/** 编号解析不出来的原因;[wire] 写进工具结果的 `cause`。 */
enum class StaleCause(val wire: String) {
    /** snapshotId 不是这块屏发过的,或太旧已经不记得。 */
    SnapshotUnknown("snapshot_unknown"),
    /** 编号是给的那一屏之后才有的:新编号配了旧 snapshotId。 */
    RefNotInSnapshot("ref_not_in_snapshot"),
    /** 编号不在最新一屏里:元素没了,或编号写错。 */
    RefRetired("ref_retired"),
    /** 编号还在,但从模型看到的那一屏算起元素挪远了。 */
    ElementMoved("element_moved"),
}

sealed interface Resolved {
    /** [relocated]:模型给的是旧一屏的 snapshotId,编号在最新一屏里仍指同一元素。 */
    data class Current(val portRef: String, val portSnapshotId: String, val relocated: Boolean) : Resolved
    data class Stale(val cause: StaleCause) : Resolved
}

/** 沿用旧编号允许的最大中心位移:屏幕短边的这个比例(与端口找回的上限一致)。 */
const val STABLE_REF_MAX_SHIFT = RELOCATE_MAX_SHIFT

/** 旧 snapshotId 能翻译的最多几屏之前;更早的按过期处理。 */
private const val KEEP_CENTERS = 20

/**
 * 跨读屏的稳定元素编号。端口编号只在一次读屏内有效;这里让相邻两屏里没变的元素保持同一个模型编号,
 * 动作时再翻译回端口编号,端口照旧负责过期判断与找回。
 *
 * 沿用旧编号的条件不比端口的找回([relocate])宽:键(角色 + 名字 + 资源 ID)在新旧两屏里都唯一、
 * 前台 App 没换、遍历顺序里前一个有名字的元素(上下文)相同或页面整体没动且它还在原地、
 * 中心位移不超过短边的 [STABLE_REF_MAX_SHIFT];列表里的元素(落在可滚动容器里)还要页面没滚动、它没挪窝。
 * 列表里重复的同名元素(一排「关注」)永远拿新编号:滚动后同一位置已经是另一行。
 * 没名字也没资源 ID 的元素认不出是不是同一个,也拿新编号。编号任务内单调递增,退役的不再复用。
 *
 * snapshotId 是 [prefix] 加序号:每块屏一个前缀,看编号就知道是哪块屏的。
 */
class RefStabilizer(private val prefix: String = "s") {
    private var nextRef = 1
    private var count = 0
    var latest: ModelSnapshot? = null
        private set
    /** 最新一屏里每个编号首次出现在第几屏;编号一旦从某屏消失就不会再出现,所以它在 [born, 最新一屏] 里连续存在。 */
    private var born = mapOf<String, Int>()
    /** 最近 [KEEP_CENTERS] 屏里每个模型编号的中心;旧 snapshotId 翻译时限制累计位移。 */
    private val centers = LinkedHashMap<Int, Map<String, Pair<Int, Int>>>()

    fun next(port: ScreenSnapshot): ModelSnapshot {
        val n = ++count
        val prev = latest?.takeIf { it.port.packageName == port.packageName }
        val shortSide = min(port.width, port.height)
        val before = prev?.let { locators(it.screen) }.orEmpty()
        val after = locators(port)
        val still by lazy { stationary(before, after, shortSide * SAME_SPOT_SHIFT) }
        val prevByKey = prev?.elements?.withIndex()
            ?.filter { it.value.identity == null }
            ?.groupBy { key(it.value) }.orEmpty()
        val newCount = port.elements.groupingBy(::key).eachCount()
        val matchedPrev = IntArray(port.elements.size) { -1 }
        val usedPrev = BooleanArray(prev?.elements?.size ?: 0)
        if (prev != null) {
            val pairs = ArrayList<Triple<Int, Int, Int>>() // score, new index, old index
            for (i in port.elements.indices) {
                val cur = port.elements[i]
                if (cur.identity == null) continue
                for (j in prev.elements.indices) {
                    val old = prev.elements[j]
                    if (old.identity == null) continue
                    identityScore(old, cur, shortSide)?.let { pairs += Triple(it, i, j) }
                }
            }
            fun uniqueBest(scores: List<Triple<Int, Int, Int>>, key: (Triple<Int, Int, Int>) -> Int): Map<Int, Int> {
                val grouped = scores.groupBy(key)
                val out = HashMap<Int, Int>()
                for ((id, list) in grouped) {
                    val sorted = list.sortedByDescending { it.first }
                    val top = sorted.first()
                    val second = sorted.getOrNull(1)
                    if (second == null || top.first - second.first >= IDENTITY_MARGIN) {
                        out[id] = if (key(top) == top.second) top.third else top.second
                    }
                }
                return out
            }
            val bestOldForNew = uniqueBest(pairs) { it.second } // new -> old
            val bestNewForOld = uniqueBest(pairs) { it.third } // old -> new
            for ((i, j) in bestOldForNew) {
                if (bestNewForOld[j] == i) {
                    matchedPrev[i] = j
                    usedPrev[j] = true
                }
            }
        }
        val toPort = LinkedHashMap<String, String>()
        val bornNow = HashMap<String, Int>()
        val elements = port.elements.mapIndexed { i, e ->
            val k = key(e)
            val old: UiElement? = when {
                matchedPrev[i] >= 0 -> prev!!.elements[matchedPrev[i]]
                e.identity != null -> null
                else -> prevByKey[k]?.singleOrNull()?.takeIf { (j, prevEl) ->
                    prevEl.identity == null && !usedPrev[j] && identifiable(e) && newCount[k] == 1 &&
                        relocate(before[j], before, after, shortSide) == Relocation.Found(i) &&
                        // 列表项会复用:只有页面没滚、它还在原地才算同一个
                        (!(before[j].inList || after[i].inList) || (still && shift(before[j], after[i]) <= shortSide * SAME_SPOT_SHIFT))
                }?.value
            }
            val ref = old?.ref ?: "@e${nextRef++}"
            bornNow[ref] = born[ref] ?: n
            toPort[ref] = e.ref
            e.copy(ref = ref)
        }
        born = bornNow
        centers[n] = elements.associate { it.ref to (it.centerX to it.centerY) }
        while (centers.size > KEEP_CENTERS) centers.remove(centers.keys.first())
        return ModelSnapshot("$prefix$n", port, elements, toPort).also { latest = it }
    }

    /** Resolve a model ref against the latest snapshot without any old snapshot age/shift gate. */
    fun resolveActive(ref: String): Resolved {
        val cur = latest ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        val portRef = cur.toPort[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        return Resolved.Current(portRef, cur.port.snapshotId, relocated = false)
    }

    fun resolve(ref: String, snapshotId: String): Resolved {
        val cur = latest ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        val n = snapshotId.removePrefix(prefix).takeIf { snapshotId.startsWith(prefix) }?.toIntOrNull()
            ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        if (n < 1 || n > count) return Resolved.Stale(StaleCause.SnapshotUnknown)
        // 太旧的一屏连当时有哪些编号都没留着:先报 snapshot_unknown,不能把未知/退役编号误报成 ref_retired。
        if (n != count && n !in centers) return Resolved.Stale(StaleCause.SnapshotUnknown)
        // 编号得真是那一屏里的,模型拼错的组合不放过
        val from = born[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        if (from > n) return Resolved.Stale(StaleCause.RefNotInSnapshot)
        val portRef = cur.toPort[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        if (n != count) {
            // 每屏之间都没挪远,累计起来也可能挪远了:从模型看到的那一屏算起
            val then = centers[n]?.get(ref) ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
            val now = centers[count]?.get(ref) ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
            val limit = min(cur.port.width, cur.port.height) * STABLE_REF_MAX_SHIFT
            if (hypot((then.first - now.first).toDouble(), (then.second - now.second).toDouble()) > limit) return Resolved.Stale(StaleCause.ElementMoved)
        }
        return Resolved.Current(portRef, cur.port.snapshotId, relocated = n != count)
    }

    private fun identifiable(e: UiElement) = e.name.isNotBlank() || !e.resourceId.isNullOrBlank()

    /**
     * Describer-based matching for Android elements. Unnamed controls must have
     * the same preceding-label context and structural path and stay close; named
     * controls also reject a changed context so a new dialog's "确定" does not
     * inherit the previous dialog's ref.
     */
    private fun identityScore(old: UiElement, cur: UiElement, shortSide: Int): Int? {
        val a = old.identity ?: return null
        val b = cur.identity ?: return null
        if (old.role != cur.role) return null
        val oldRid = old.resourceId?.trim().orEmpty()
        val newRid = cur.resourceId?.trim().orEmpty()
        if (oldRid.isNotEmpty() && newRid.isNotEmpty() && oldRid != newRid) return null
        val oldName = old.name.trim()
        val newName = cur.name.trim()
        if (oldName.isNotEmpty() && newName.isNotEmpty() &&
            oldName != newName && a.nameShape != b.nameShape
        ) return null
        if (a.context.isNotEmpty() && b.context.isNotEmpty() && a.context != b.context) return null
        val path = when {
            a.path.isNotEmpty() && a.path == b.path -> 30
            a.path.isNotEmpty() && b.path.isNotEmpty() && a.path.last() == b.path.last() -> 10
            else -> 0
        }
        val dist = hypot((old.centerX - cur.centerX).toDouble(), (old.centerY - cur.centerY).toDouble())
        val unnamed = oldName.isEmpty() && newName.isEmpty() && oldRid.isEmpty() && newRid.isEmpty()
        if (unnamed) {
            if (a.context.isEmpty() || b.context.isEmpty() || a.path.isEmpty() || path < 30) return null
            if (dist > shortSide * 0.15) return null
            return 70 + if (dist <= shortSide * SAME_SPOT_SHIFT) 10 else 0
        }
        var score = 10
        if (oldRid.isNotEmpty() && oldRid == newRid) score += 30
        if (oldName.isNotEmpty() && oldName == newName) score += 30
        else if (a.nameShape.isNotBlank() && a.nameShape == b.nameShape) score += 15
        if (a.context.isNotEmpty() && a.context == b.context) score += 20
        score += path
        if (dist > shortSide * 0.35) return null
        if (dist <= shortSide * SAME_SPOT_SHIFT) score += 15
        else if (dist <= shortSide * 0.15) score += 8
        return if (score >= IDENTITY_MATCH_MIN) score else null
    }

    private fun key(e: UiElement) = e.role + "\u0000" + e.name + "\u0000" + (e.resourceId ?: "")

    private fun shift(a: ElementLocator, b: ElementLocator) =
        hypot((a.centerX - b.centerX).toDouble(), (a.centerY - b.centerY).toDouble())

    private companion object {
        const val IDENTITY_MATCH_MIN = 55
        const val IDENTITY_MARGIN = 8
    }

    /**
     * 和端口读屏时一样的特征:上下文是遍历顺序里前一个有名字的元素;
     * 中心落在别的可滚动元素范围里的算在列表里(端口快照里没有父子关系,按范围推断)。
     */
    private fun locators(s: ScreenSnapshot): List<ElementLocator> {
        val panes = s.elements.filter { it.scrollable && it.bounds.size == 4 }
        var last: String? = null
        return s.elements.map { e ->
            val x = normalize(e.centerX, s.width); val y = normalize(e.centerY, s.height)
            val inList = panes.any { p -> p !== e && x in p.bounds[0]..p.bounds[2] && y in p.bounds[1]..p.bounds[3] }
            ElementLocator(e.role, e.name, e.resourceId, e.centerX, e.centerY, last, e.hint, inList)
                .also { if (e.name.isNotBlank()) last = e.name }
        }
    }
}
