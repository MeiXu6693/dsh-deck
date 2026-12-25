package com.meixu6693.dshdeck.cap.phone.shell

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.meixu6693.dshdeck.core.device.shell.SuProbe
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** One duplex stream. The caller checks the first line against the approved uid before forwarding any input. */
internal class ShellTerminal : AutoCloseable {
    private val active = mutableSetOf<ParcelFileDescriptor>()

    @Synchronized fun open(su: String? = null): ParcelFileDescriptor {
        val command = "cd / && /system/bin/id -u && exec /system/bin/sh"
        val args = if (su == null) listOf("/system/bin/sh", "-c", command) else SuProbe.rootArgs(su, command)
        val pair = ParcelFileDescriptor.createSocketPair()
        val process = try {
            ProcessBuilder(args).redirectErrorStream(true).start()
        } catch (e: Exception) {
            pair.forEach { it.close() }
            throw e
        }
        val io = pair[0]
        active.add(io)
        fun stop() = synchronized(this) { if (active.remove(io)) disconnect(io) }
        thread(isDaemon = true, name = "Deck terminal input") {
            try {
                val input = FileInputStream(io.fileDescriptor)
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    process.outputStream.write(buffer, 0, n)
                    process.outputStream.flush()
                }
            } catch (_: Exception) {
                // Peer disconnected.
            } finally {
                stop()
                process.destroyForcibly()
            }
        }
        thread(isDaemon = true, name = "Deck terminal output") {
            try {
                process.inputStream.use { it.copyTo(FileOutputStream(io.fileDescriptor)) }
            } catch (_: Exception) {
                // Peer disconnected.
            } finally {
                stop()
            }
        }
        return pair[1]
    }

    @Synchronized override fun close() {
        active.forEach(::disconnect)
        active.clear()
    }

    private fun disconnect(io: ParcelFileDescriptor) {
        runCatching { Os.shutdown(io.fileDescriptor, OsConstants.SHUT_RDWR) }
        io.close()
    }
}
