package com.meixu6693.dshdeck.harness

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * DSH 数据页的本地缓存：进程内 Map 打头，磁盘兜底（filesDir/harness-cache/<key>.json）。
 *
 * 一次缓存写成 {"schema":1,"fetchedAt":毫秒,"payload":...}：页面先拿它渲染，再后台刷新；
 * 24h 内算新鲜，过期的缓存仍可作为刷新失败时的兜底（页面会显示“更新于 x 前”）。
 * 同一个 key 的并发读取由 Mutex 串行化：先进来的负责拉，后来的直接复用刚写回的结果。
 * 磁盘写走 tmp + rename，解析失败的文件立刻删除，绝不拿半截 JSON 渲染。
 */
internal object HarnessCatalogCache {
    const val SETTINGS_CATALOG = "settings-catalog"
    const val PLUGIN_LIST = "plugin-list"
    const val PLUGIN_MARKET = "plugin-market"
    const val MNEMON_CONFIG = "mnemon-config"
    const val CREDENTIALS = "credentials"

    /** 24h 后视为过期；过期数据仍可兜底展示，但只要页面在后台刷新就会更新。 */
    const val TTL_MILLIS = 24L * 60L * 60L * 1000L

    private const val SCHEMA = 1
    private const val DIRECTORY = "harness-cache"
    private const val PAYLOAD = "payload"

    private val json = Json
    private val entries = ConcurrentHashMap<String, HarnessCatalogEntry>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val generations = ConcurrentHashMap<String, Long>()

    @Volatile
    private var appContext: Context? = null

    /** 页面组合时调用一次；只保留 applicationContext，不持有 Activity。 */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /** 不读磁盘的即时快照：回到页面时先用它顶一帧。 */
    fun peek(key: String): HarnessCatalogEntry? = entries[key]

    /**
     * 最近一次已知快照（内存优先，其次磁盘）；过期也返回，由调用方决定是否展示。
     * 不拿单飞锁：另一页正在后台刷新时，首帧仍要能立刻从磁盘拿到旧数据。
     */
    suspend fun cached(key: String): HarnessCatalogEntry? {
        entries[key]?.let { return it }
        val disk = readDisk(key) ?: return null
        entries.putIfAbsent(key, disk)
        return entries[key] ?: disk
    }

    /**
     * 单飞加载。force=false 且缓存仍在 TTL 内时直接返回；否则调 loader 刷新。
     * 刷新失败时退回已有缓存，并把异常放进 [HarnessCatalogLoad.failure]；完全没有缓存才抛出。
     */
    suspend fun load(
        key: String,
        force: Boolean = false,
        loader: suspend () -> JsonElement,
    ): HarnessCatalogLoad {
        val startedGeneration = generations[key] ?: 0L
        return lockOf(key).withLock {
            val current = entries[key]
            val generation = generations[key] ?: 0L
            // 等锁期间别的调用刚刷新成功：直接复用，不再打一遍宿主。
            if (current != null && generation > startedGeneration) {
                return@withLock HarnessCatalogLoad(current)
            }
            val fallback = current ?: readDisk(key)?.also { entries[key] = it }
            if (!force && fallback != null && fallback.isFresh()) {
                return@withLock HarnessCatalogLoad(fallback)
            }
            try {
                val payload = loader()
                val entry = HarnessCatalogEntry(key, System.currentTimeMillis(), payload)
                entries[key] = entry
                generations[key] = generation + 1L
                writeDisk(entry)
                HarnessCatalogLoad(entry)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (fallback != null) HarnessCatalogLoad(fallback, failure) else throw failure
            }
        }
    }

    /** 写入成功后调用：清掉快照，下一次从宿主重新拉，避免拿旧 revision。 */
    suspend fun invalidate(key: String) {
        lockOf(key).withLock {
            entries.remove(key)
            generations.remove(key)
            withContext(Dispatchers.IO) {
                cacheFile(key)?.delete()
                tempFile(key)?.delete()
            }
        }
    }

    suspend fun invalidateAll() {
        locks.keys.toList().forEach { key ->
            lockOf(key).withLock {
                entries.remove(key)
                generations.remove(key)
            }
        }
        entries.clear()
        generations.clear()
        withContext(Dispatchers.IO) {
            cacheDir()?.listFiles()?.forEach { file ->
                if (file.name.endsWith(".json") || file.name.endsWith(".json.tmp")) file.delete()
            }
        }
    }

    private fun lockOf(key: String): Mutex = locks.computeIfAbsent(key) { Mutex() }

    private fun cacheDir(): File? = appContext?.let { File(it.filesDir, DIRECTORY) }

    private fun cacheFile(key: String): File? = cacheDir()?.let { File(it, key + ".json") }

    private fun tempFile(key: String): File? = cacheDir()?.let { File(it, key + ".json.tmp") }

    private suspend fun readDisk(key: String): HarnessCatalogEntry? = withContext(Dispatchers.IO) {
        val file = cacheFile(key) ?: return@withContext null
        if (!file.isFile) return@withContext null
        try {
            val root = json.parseToJsonElement(file.readText()) as? JsonObject
                ?: throw IOException("catalog cache is not a JSON object")
            if (root.wireInt("schema") != SCHEMA) throw IOException("catalog cache schema mismatch")
            val fetchedAt = (root["fetchedAt"] as? JsonPrimitive)?.longOrNull
                ?: throw IOException("catalog cache has no fetchedAt")
            val payload = root[PAYLOAD]
            if (payload == null || payload is JsonNull) throw IOException("catalog cache has no payload")
            HarnessCatalogEntry(key, fetchedAt, payload)
        } catch (failure: Exception) {
            // 损坏、半截或 schema 不符：删掉重来，不让旧格式污染页面。
            file.delete()
            null
        }
    }

    private suspend fun writeDisk(entry: HarnessCatalogEntry) = withContext(Dispatchers.IO) {
        val directory = cacheDir() ?: return@withContext
        val target = File(directory, entry.key + ".json")
        val temp = File(directory, entry.key + ".json.tmp")
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@withContext
            val body = buildJsonObject {
                put("schema", SCHEMA)
                put("fetchedAt", entry.fetchedAt)
                put(PAYLOAD, entry.payload)
            }.toString()
            temp.writeText(body)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    return@withContext
                }
            }
        } catch (failure: Exception) {
            // 磁盘不可写时保留内存缓存，页面照常工作；下次刷新再试。
            temp.delete()
        }
    }
}

/** 一份数据页快照：[payload] 保持宿主返回的 JSON，解析交给各页自己的 catalog 类型。 */
internal data class HarnessCatalogEntry(
    val key: String,
    val fetchedAt: Long,
    val payload: JsonElement,
) {
    fun isFresh(now: Long = System.currentTimeMillis()): Boolean =
        now - fetchedAt <= HarnessCatalogCache.TTL_MILLIS
}

/** [failure] 非空表示这次刷新失败、返回的是缓存兜底。 */
internal data class HarnessCatalogLoad(
    val entry: HarnessCatalogEntry,
    val failure: Throwable? = null,
)

/**
 * 数据页顶部的缓存状态条：“更新于 5 分钟前 · 正在刷新…”。
 * [onRefresh] 为空时只展示状态；有值时右侧给出刷新按钮（下拉刷新不可用时的手动入口）。
 */
@Composable


/** 缓存时间的中文相对描述；超过一天按天计。 */
internal fun harnessCatalogAgeLabel(fetchedAt: Long, now: Long = System.currentTimeMillis()): String {
    val elapsed = (now - fetchedAt).coerceAtLeast(0L)
    val minutes = elapsed / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> "刚刚"
        minutes < 60L -> "$minutes 分钟前"
        hours < 24L -> "$hours 小时前"
        else -> "$days 天前"
    }
}