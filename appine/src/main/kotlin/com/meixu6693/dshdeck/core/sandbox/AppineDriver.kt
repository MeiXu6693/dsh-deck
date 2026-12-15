package com.meixu6693.dshdeck.core.sandbox

import io.github.mthli.appine.Native

/** The fixed public Appine interface from the upstream library; tests inject a fake. */
interface AppineDriver {
    fun importRootfs(store: String, tarball: String)
    fun start(store: String, tier: Int, gpu: Boolean): Long
    /** Appine allocates PTY IDs starting at zero. Native.openConsole reports failure with -1. */
    fun openConsole(machine: Long, rows: Int, cols: Int): Int
    fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int
    fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int)
    fun writeSnapshotBatch(store: String, batch: Map<String, ByteArray>) {
        for ((path, data) in batch) writeFile(store, path, data, 384, true, 0, 0)
    }
    fun readFile(store: String, path: String): ByteArray?
    fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int): Int
    fun resize(machine: Long, console: Int, rows: Int, cols: Int)
    fun closeConsole(machine: Long, console: Int)
    fun read(machine: Long, console: Int, buffer: ByteArray): Int
    fun waitFor(machine: Long, pid: Int): Int
    fun stop(machine: Long)
}

/** Compare with the live store. A child process may have modified it since the previous snapshot. */
internal inline fun writeChangedFiles(
    batch: Map<String, ByteArray>,
    read: (String) -> ByteArray?,
    write: (String, ByteArray) -> Unit,
) {
    for ((path, data) in batch) {
        if (read(path)?.contentEquals(data) != true) write(path, data)
    }
}

object NativeAppineDriver : AppineDriver {
    override fun importRootfs(store: String, tarball: String) = Native.importRootfs(store, tarball)
    override fun start(store: String, tier: Int, gpu: Boolean): Long = Native.start(store, tier, gpu)
    override fun openConsole(machine: Long, rows: Int, cols: Int): Int = Native.openConsole(machine, rows, cols)
    override fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int =
        Native.spawn(machine, console, program, argv, env)
    override fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int) =
        Native.writeFile(store, path, data, mode, overwrite, uid, gid)
    override fun writeSnapshotBatch(store: String, batch: Map<String, ByteArray>) {
        Native.withStore(store) { session ->
            writeChangedFiles(batch, { Native.storeReadFile(session, it) }) { path, data ->
                Native.storeWriteFile(session, path, data, 384, true, 0, 0)
            }
        }
    }
    override fun readFile(store: String, path: String): ByteArray? = Native.readFile(store, path)
    override fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int): Int =
        Native.write(machine, console, input, offset, count)
    override fun resize(machine: Long, console: Int, rows: Int, cols: Int) = Native.resize(machine, console, rows, cols)
    override fun closeConsole(machine: Long, console: Int) = Native.closeConsole(machine, console)
    override fun read(machine: Long, console: Int, buffer: ByteArray): Int = Native.read(machine, console, buffer)
    override fun waitFor(machine: Long, pid: Int): Int = Native.waitFor(machine, pid)
    override fun stop(machine: Long) = Native.stop(machine)
}
