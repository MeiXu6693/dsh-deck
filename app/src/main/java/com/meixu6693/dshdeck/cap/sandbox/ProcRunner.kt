package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.net.LocalHosts
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import java.io.InputStream
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

/** Raw result of one captured process; [timedOut] is the host fallback limit only. */
internal class ProcOutcome(val exitCode: Int, val output: ByteArray, val droppedBytes: Long, val timedOut: Boolean, val durationMs: Long)

/** Shared constants and pure helpers used by the Appine execution adapter. */
object ProcRunner {
    const val OUTPUT_LIMIT = 1 shl 20
    const val READ_CHUNK = 64 * 1024
    const val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    /** Host, LAN and loopback addresses stay direct when a proxy is configured. */
    const val NO_PROXY = LocalHosts.NO_PROXY

    /**
     * 手机时区写成沙箱里的 TZ。地区名原样给出,由运行环境自带的 tzdata 解析;固定偏移换成 Etc/GMT 或 POSIX 形式。
     */
    internal fun timezone(zone: () -> ZoneId = ZoneId::systemDefault): String = AppineEnvironment.timezone(zone)

    /** Read to stream end; result is (kept, dropped). */
    internal fun collect(input: InputStream, limit: Int = OUTPUT_LIMIT): Pair<ByteArray, Long> =
        OutputCollector(limit).apply { drain(input) }.snapshot()
}

/** Keeps at most [limit] bytes and counts the rest while still draining the stream. */
internal class OutputCollector(private val limit: Int = ProcRunner.OUTPUT_LIMIT) {
    private val kept = java.io.ByteArrayOutputStream(minOf(limit, ProcRunner.READ_CHUNK))
    private var dropped = 0L

    fun drain(input: InputStream) {
        val buf = ByteArray(ProcRunner.READ_CHUNK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            synchronized(this) {
                val room = limit - kept.size()
                if (room > 0) kept.write(buf, 0, minOf(n, room))
                if (n > room) dropped += n - maxOf(room, 0)
            }
        }
    }

    @Synchronized fun snapshot(): Pair<ByteArray, Long> = kept.toByteArray() to dropped
}
