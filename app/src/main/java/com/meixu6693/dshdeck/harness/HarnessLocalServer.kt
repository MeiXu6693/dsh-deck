package com.meixu6693.dshdeck.harness

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.Closeable
import java.io.File

/** A private filesystem socket that the Harness process can reach from its mounted config directory. */
internal class HarnessLocalServer(path: File) : Closeable {
    private val bound = LocalSocket()
    private val listener = try {
        bound.bind(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        LocalServerSocket(bound.fileDescriptor)
    } catch (failure: Exception) {
        bound.close()
        throw failure
    }

    fun accept(): LocalSocket = listener.accept()

    override fun close() = bound.close()
}
