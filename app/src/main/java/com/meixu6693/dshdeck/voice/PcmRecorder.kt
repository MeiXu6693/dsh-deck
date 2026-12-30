package com.meixu6693.dshdeck.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 为一次语音审阅录制有时限的 16 kHz 单声道 PCM，录满 [maxMs] 时自动释放麦克风。
 * 调用方负责权限检查。录音期间按 [chunkMs] 分块读取，最后一块的系统静音状态由 [silenced] 提供。
 */
internal class PcmRecorder(
    private val maxMs: Int = 60_000,
    internal val inputSource: Int = MediaRecorder.AudioSource.MIC,
    chunkMs: Int = 50,
) {
    @Volatile var level = 0f
        private set
    @Volatile var silenced = false
        private set
    internal val chunkSamples: Int = Wav.RATE * chunkMs / 1000

    private val lock = Any()
    private var record: AudioRecord? = null
    private var job: Job? = null
    private var pcm = ShortArray(0)
    private var size = 0

    @SuppressLint("MissingPermission") // 权限由调用方在 start 之前检查
    fun start(scope: CoroutineScope): Boolean {
        synchronized(lock) {
            if (record != null) return false
            val minBuf = AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) return false
            val chunk = chunkSamples
            val rec = try {
                AudioRecord(
                    inputSource, Wav.RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, chunk * 2 * 4),
                )
            } catch (_: SecurityException) {
                return false
            } catch (_: IllegalArgumentException) {
                return false
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return false
            }
            try {
                rec.startRecording()
            } catch (_: IllegalStateException) {
                rec.release()
                return false
            }
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release()
                return false
            }
            pcm = ShortArray(Wav.RATE * maxMs / 1000)
            size = 0
            level = 0f
            silenced = false
            record = rec
            job = scope.launch(Dispatchers.IO) {
                try {
                    readLoop(rec, chunk)
                } catch (_: IllegalStateException) {
                    // 录音设备可能在取消或切换音频输入时失效。
                    synchronized(lock) { if (record === rec) size = 0 }
                } finally {
                    synchronized(lock) {
                        if (record === rec) {
                            record = null
                            release(rec)
                        }
                    }
                }
            }
            return true
        }
    }

    private fun readLoop(rec: AudioRecord, chunk: Int) {
        val buf = ShortArray(chunk)
        while (true) {
            val n = rec.read(buf, 0, chunk)
            if (n <= 0) break
            var sum = 0.0
            for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
            val rms = (sqrt(sum / n) / 8000.0).coerceIn(0.0, 1.0).toFloat()
            val full = synchronized(lock) {
                if (record !== rec) return // 已被 stop/cancel
                level = rms
                // API 29 起;配置偶尔取不到时保留上次的值
                rec.activeRecordingConfiguration?.let { silenced = it.isClientSilenced }
                val take = minOf(n, pcm.size - size)
                System.arraycopy(buf, 0, pcm, size, take)
                size += take
                size == pcm.size
            }
            if (full) break
        }
    }

    /** 停止并返回到目前为止录到的全部 PCM;没在录(含已自动停止)也安全。 */
    suspend fun stop(): ShortArray {
        val (rec, j) = synchronized(lock) {
            val r = record
            record = null
            if (r != null) release(r)
            r to job.also { job = null }
        }
        // 等读循环退出,保证之后取到的 PCM 不再变
        if (rec != null) j?.join()
        return synchronized(lock) {
            val out = if (size == pcm.size) pcm else pcm.copyOf(size)
            pcm = ShortArray(0)
            size = 0
            out
        }
    }

    /** 放弃这次录音,丢掉已录内容;可重复调用。 */
    fun cancel() {
        synchronized(lock) {
            record?.let { release(it) }
            record = null
            job?.cancel()
            job = null
            pcm = ShortArray(0)
            size = 0
        }
    }

    private fun release(rec: AudioRecord) {
        level = 0f
        try { rec.stop() } catch (_: IllegalStateException) {}
        rec.release()
    }
}
