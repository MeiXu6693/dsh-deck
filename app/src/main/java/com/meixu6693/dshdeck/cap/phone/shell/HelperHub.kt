package com.meixu6693.dshdeck.cap.phone.shell

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.system.OsConstants.EBADF
import android.system.OsConstants.EIO
import org.json.JSONObject
import android.system.OsConstants.EINVAL
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.core.device.shell.HandoffDiagnostics
import com.meixu6693.dshdeck.core.device.shell.HandoffNonces
import com.meixu6693.dshdeck.core.device.shell.HelperHandoff
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.core.device.shell.ShellTransport
import com.meixu6693.dshdeck.core.device.shell.HelperRestoreReport
import com.meixu6693.dshdeck.core.device.shell.NonceSlots
import com.meixu6693.dshdeck.core.device.shell.NonceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.meixu6693.dshdeck.shell.IDeckShell

/**
 * Deck 进程里内置助手 Binder 的落点。助手经 [HandoffProvider] 交来 Binder,在这里核对后收下;
 * 由 [com.meixu6693.dshdeck.cap.phone.PhoneServices] 建一份(助手只认一个进程里的一个落点),
 * [BuiltinShellConnection] 和看门狗都看它的 [shell]。
 */
class HelperHub internal constructor(
    context: Context,
    private val directoryStore: com.meixu6693.dshdeck.settings.DeviceDirectoryStore = com.meixu6693.dshdeck.settings.DeviceDirectoryStore.get(context),
    initialShell: IDeckShell? = null,
) {
    private val app = context.applicationContext

    private val _shell = MutableStateFlow<IDeckShell?>(initialShell)
    private var source = HelperSource.Legacy
    /** 助手 API 版本;旧版为 0。 */
    @Volatile private var helperApi = 0
    @Volatile internal var selectedTransport: () -> ShellTransport = { ShellTransport.Auto }

    @Volatile internal var sourceEnabled: (HelperSource) -> Boolean = { true }

    internal fun matchesTransport(shell: IDeckShell, transport: ShellTransport): Boolean =
        synchronized(deviceFilesLock) { _shell.value === shell && transport.accepts(source) }

    /** 当前助手从哪条通道来(设置页显示「通过 Shizuku/root/无线调试」用);没有助手为 null。 */
    fun currentSource(): HelperSource? = synchronized(deviceFilesLock) { _shell.value?.let { source } }

    fun sourceOf(shell: IDeckShell): HelperSource? = synchronized(deviceFilesLock) {
        source.takeIf { _shell.value === shell }
    }

    /** 当前助手的 API 版本;旧版助手或没有助手为 0。 */
    fun currentApi(): Int = helperApi
    /** 现在手里的助手接口;助手进程死了就变回 null。 */
    val shell: StateFlow<IDeckShell?> = _shell.asStateFlow()

    private val _restores = MutableStateFlow<HelperRestoreReport?>(null)
    /** 助手交接时报来的「Deck 被杀后由它拉起来」的记录(诊断信息用);没拉过为 null。 */
    val restores: StateFlow<HelperRestoreReport?> = _restores.asStateFlow()

    private val handoffDiagnostics = HandoffDiagnostics()

    /** 本次启动尝试的交接拒绝;不含口令、Binder、包路径或具体 UID。 */
    val lastHandoffRejection: String? get() = handoffDiagnostics.lastRejection

    /** 经助手代连本进程的 WebView 调试套接字;助手不在时抛 IOException,助手拒绝或连不上为 null。 */
    fun openDevtoolsSocket(endpoint: String): ParcelFileDescriptor? {
        val sh = shell.value ?: throw IOException("phone helper is not running")
        return sh.openDevtoolsSocket(endpoint)
    }

    private val deviceFilesLock = Any()
    private var deviceFilesSession = java.util.UUID.randomUUID().toString()
    private val detachScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val workspaceBindings = WorkspaceBindings()
    private var appliedSession: String? = null
    private var appliedSnapshot: com.meixu6693.dshdeck.settings.DeviceDirectoryAuthorizationSnapshot? = null
    private val syncedRevision = directoryStore.syncedRevision()

    private fun invalidateDeviceFilesLocked() {
        appliedSession = null
        appliedSnapshot = null
        directoryStore.clearSync()
    }

    /** Explicit synchronization always contacts the current helper. */
    fun syncDeviceFiles(): Boolean = synchronized(deviceFilesLock) {
        val sh = shell.value ?: run { invalidateDeviceFilesLocked(); return@synchronized false }
        val snapshot = try { directoryStore.authorizationSnapshot() } catch (_: Exception) {
            invalidateDeviceFilesLocked(); return@synchronized false
        }
        syncDeviceFilesLocked(sh, snapshot)
    }

    private fun syncDeviceFilesLocked(sh: IDeckShell, snapshot: com.meixu6693.dshdeck.settings.DeviceDirectoryAuthorizationSnapshot): Boolean {
        return try {
            val result = sh.setDeviceFilePolicy(1, deviceFilesSession, snapshot.revision, snapshot.directories.map { it.path }.toTypedArray(),
                BooleanArray(snapshot.directories.size) { true })
            val ok = result?.getString("status") == "ok" && result.getInt("protocol") == 1 &&
                result.getString("session") == deviceFilesSession && result.getLong("revision", -1) == snapshot.revision &&
                shell.value === sh && directoryStore.acknowledgeSynced(snapshot.revision)
            if (ok) {
                workspaceBindings.bind(deviceFilesSession, snapshot.revision)
                appliedSession = deviceFilesSession
                appliedSnapshot = snapshot
            } else invalidateDeviceFilesLocked()
            ok
        } catch (_: Exception) { invalidateDeviceFilesLocked(); false }
    }

    private inline fun deviceFileCall(
        sessionChecked: Boolean = false,
        retryUnsynced: Boolean = false,
        block: (IDeckShell, com.meixu6693.dshdeck.settings.DeviceDirectoryAuthorizationSnapshot) -> Bundle,
    ): Bundle = synchronized(deviceFilesLock) {
        val sh = shell.value ?: return@synchronized Bundle().apply { putString("status", "policy_unsynced") }
        val snapshot = try { directoryStore.authorizationSnapshot() } catch (_: Exception) {
            invalidateDeviceFilesLocked(); return@synchronized Bundle().apply { putString("status", "policy_unsynced") }
        }
        // Both workspace calls verify the session and revision again on the helper side.
        val confirmed = sessionChecked && appliedSession == deviceFilesSession &&
            appliedSnapshot === snapshot && syncedRevision.value == snapshot.revision
        if (!confirmed && !syncDeviceFilesLocked(sh, snapshot)) {
            return@synchronized Bundle().apply { putString("status", "policy_unsynced") }
        }
        var response = block(sh, snapshot)
        // The helper reports a policy mismatch before executing anything. Re-check the current
        // helper/session/grant and retry at most once; real file errors are never retried.
        if (retryUnsynced && response.getBoolean("unsynced")) {
            val revision = try { directoryStore.authorizationSnapshot().revision } catch (_: Exception) { null }
            if (shell.value === sh && revision == snapshot.revision && syncDeviceFilesLocked(sh, snapshot)) {
                response = block(sh, snapshot)
            }
        }
        val revision = try { directoryStore.authorizationSnapshot().revision } catch (_: Exception) { null }
        if (shell.value !== sh || revision != snapshot.revision) {
            response.getParcelable<ParcelFileDescriptor>("fd")?.close()
            invalidateDeviceFilesLocked()
            Bundle().apply { putString("status", "policy_changed") }
        } else response
    }

    private fun grants(snapshot: com.meixu6693.dshdeck.settings.DeviceDirectoryAuthorizationSnapshot): BooleanArray =
        snapshot.directories.map { it.writable }.toBooleanArray()

    /** 以助手的 shell 权限列目录;字段及错误见 IDeckShell.listFiles。 */
    fun listFiles(path: String, afterName: String?, limit: Int): Bundle = deviceFileCall { sh, _ -> sh.listFiles(path, afterName, limit) }

    fun searchFiles(path: String, name: String?, extension: String?, after: Long, before: Long, depth: Int, entries: Int, timeout: Int): Bundle =
        deviceFileCall { sh, _ -> sh.searchFiles(path, name, extension, after, before, depth, entries, timeout) }

    /** 成功时调用方须关闭返回的 fd。 */
    fun openFile(path: String): Bundle = deviceFileCall { sh, _ -> sh.openFile(path) }

    /** 交给助手的本进程令牌:Deck 进程一死,助手就从它的死亡通知得知,撤掉 Deck 留下的改动。 */
    private val token = Binder()

    internal fun workspaceFile(request: String): String = deviceFileCall(sessionChecked = true, retryUnsynced = true) { sh, snapshot ->
        // Write grants come only from the native settings, never from the guest.
        val command = JSONObject(request)
        val op = command.getString("op")
        val local = if (op == "release" || op == "sync" && command.has("handle")) command.getLong("handle") else null
        val wire = if (local != null) {
            val remote = workspaceBindings[local] ?: return@deviceFileCall Bundle().apply {
                putString("response", """{"error":$EBADF}""")
            }
            command.put("handle", remote).toString()
        } else request
        val result = sh.workspaceFile(deviceFilesSession, snapshot.revision, grants(snapshot), wire)
        if (!result.getBoolean("unsynced")) {
            if (op == "release" && local != null) workspaceBindings.release(local)
            if (op == "open") {
                val reply = JSONObject(result.getString("response") ?: error("Missing open response"))
                if (reply.has("handle")) {
                    reply.put("handle", workspaceBindings.open(reply.getLong("handle")))
                    result.putString("response", reply.toString())
                }
            }
        }
        result
    }.getString("response") ?: """{"error":5}"""

    /** Raw chunk I/O on a helper-owned handle. Rejects malformed frames without touching files. */
    internal fun workspaceIo(request: ByteArray): ByteArray {
        fun reply(error: Int, count: Int = 0, data: ByteArray? = null): ByteArray =
            ByteBuffer.allocate(8 + (data?.size ?: 0)).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(error).putInt(data?.size ?: count).also { if (data != null) it.put(data) }.array()

        if (request.size < 21) return reply(EINVAL)
        val buffer = ByteBuffer.wrap(request).order(ByteOrder.LITTLE_ENDIAN)
        val op = buffer.get().toInt()
        val handle = buffer.long
        val offset = buffer.long
        val size = buffer.int
        if (op != WorkspaceHandles.READ && op != WorkspaceHandles.WRITE) return reply(EINVAL)
        if (handle <= 0 || offset < 0 || size !in 0..65536) return reply(EINVAL)
        val data = if (op == WorkspaceHandles.WRITE) {
            if (request.size != 21 + size) return reply(EINVAL)
            request.copyOfRange(21, 21 + size)
        } else {
            if (request.size != 21) return reply(EINVAL)
            null
        }
        val result = deviceFileCall(sessionChecked = true, retryUnsynced = true) { sh, snapshot ->
            val remote = workspaceBindings[handle]
                ?: return@deviceFileCall Bundle().apply { putInt("error", EBADF) }
            sh.workspaceIo(deviceFilesSession, snapshot.revision, grants(snapshot), op, remote, offset, size, data)
        }
        if (result.getBoolean("unsynced") || result.containsKey("status")) return reply(EIO)
        val error = result.getInt("error", 0)
        if (error != 0) return reply(error)
        if (op == WorkspaceHandles.READ) {
            val bytes = result.getByteArray("data") ?: return reply(EIO)
            if (bytes.size > size) return reply(EIO)
            return reply(0, data = bytes)
        }
        val count = result.getInt("count", 0)
        if (count !in 0..size) return reply(EIO)
        return reply(0, count = count)
    }

    /** Release the workspace files of the current binding without touching a newer session. */
    fun releaseSession(shell: IDeckShell) {
        val session = synchronized(deviceFilesLock) {
            if (_shell.value !== shell) return
            val old = deviceFilesSession
            invalidateDeviceFilesLocked()
            deviceFilesSession = java.util.UUID.randomUUID().toString()
            old
        }
        runCatching { shell.releaseSession(session) }
    }

    /** The Web storage socket is gone: drop its helper handles and let the next use resync. */
    fun releaseFiles() {
        val (sh, session) = synchronized(deviceFilesLock) {
            val old = deviceFilesSession
            invalidateDeviceFilesLocked()
            deviceFilesSession = java.util.UUID.randomUUID().toString()
            _shell.value to old
        }
        if (sh != null) runCatching { sh.releaseFiles(session) }
    }
    private val nonces: HandoffNonces by lazy { HandoffNonces(PrefsNonceStore(app), SystemClock::elapsedRealtime, System::currentTimeMillis) }

    /** 经 adbd 起新助手前调:这个一次性口令经 exec 流的标准输入交给助手。 */
    fun issueLaunchNonce(source: HelperSource = HelperSource.Legacy): String {
        handoffDiagnostics.launchStarted()
        return nonces.issueLaunch(source)
    }

    /** 写进「用电脑启动」脚本的一次性口令(见 [HandoffNonces.usbNonce]);交接走的是同一个 [offer]。 */
    fun usbNonce(): String = nonces.usbNonce()

    /** 口令被整体作废的次数(见 [HandoffNonces.resets]):「用电脑启动」脚本跟着它重写。 */
    val nonceResets: StateFlow<Int> get() = nonces.resets

    /** 解除配对:口令全部作废(还活着的助手下次交接会被拒绝并退出),手里的接口也放掉。 */
    fun forget() {
        nonces.clear()
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            val previous = _shell.value
            if (previous != null) {
                val session = deviceFilesSession
                val snapshot = runCatching { directoryStore.authorizationSnapshot() }.getOrNull()
                if (snapshot != null) detachScope.launch {
                    runCatching {
                        previous.workspaceFile(session, snapshot.revision, BooleanArray(snapshot.directories.size),
                            """{"op":"resetdirs","path":"/"}""")
                    }
                }
            }
            _shell.value = null
            invalidateDeviceFilesLocked()
        }
    }

    @Synchronized
    fun forgetWireless(): IDeckShell? {
        nonces.clearSource(HelperSource.WirelessDebugging)
        return synchronized(deviceFilesLock) {
            val current = _shell.value?.takeIf { source == HelperSource.WirelessDebugging }
            if (current != null) {
                _shell.value = null
                invalidateDeviceFilesLocked()
            }
            current
        }
    }

    /**
     * 助手来交接。只收 shell(uid 2000)、自报 uid/pid 与调用方一致、跑的是当前这份 APK、口令对的;
     * 再调一次 Binder 确认它确实在来交接的这个进程里,最后才用掉口令并换发下一枚。
     */
    @Synchronized
    fun offer(extras: Bundle?, callingUid: Int, callingPid: Int): Bundle {
        val binder = extras?.getBinder(HelperHandoff.KEY_BINDER)
        HelperHandoff.check(
            callingUid, callingPid,
            reportedUid = extras?.getInt(HelperHandoff.KEY_UID, -1) ?: -1,
            reportedPid = extras?.getInt(HelperHandoff.KEY_PID, -1) ?: -1,
            helperApk = extras?.getString(HelperHandoff.KEY_APK),
            appApk = app.applicationInfo.sourceDir,
            hasBinder = binder != null,
        )?.let { return reject(callingUid, it) }
        val gate = nonces
        val nonce = extras?.getString(HelperHandoff.KEY_NONCE)
        // 口令不对就不碰对方给的 Binder
        val offeredSource = gate.sourceOf(nonce) ?: return reject(callingUid, HelperHandoff.Reject.BadNonce)
        if (!sourceEnabled(offeredSource) || !selectedTransport().accepts(offeredSource)) return reject(callingUid, HelperHandoff.Reject.WrongTransport)
        val shell = IDeckShell.Stub.asInterface(binder!!)
        val ids = runCatching { shell.identity() }.getOrNull()
        if (ids == null || ids.size < 2 || ids[0] != callingUid || ids[1] != callingPid) {
            return reject(callingUid, HelperHandoff.Reject.BinderElsewhere)
        }
        // 第 3 位是助手 API 版本;旧版助手没有它,记为 0,物理熄屏能力不可用
        helperApi = ids.getOrNull(2) ?: 0
        val next = gate.accept(nonce) ?: return reject(callingUid, HelperHandoff.Reject.BadNonce)
        try {
            binder.linkToDeath({ synchronized(deviceFilesLock) { if (_shell.compareAndSet(shell, null)) invalidateDeviceFilesLocked() } }, 0)
        } catch (e: Exception) {
            return reject(callingUid, HelperHandoff.Reject.NoBinder)
        }
        // 换了新的助手:旧的随后会被新的结束,它的死亡通知因为不是当前这个而被忽略
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            if (!sourceEnabled(offeredSource) || !selectedTransport().accepts(offeredSource)) return reject(callingUid, HelperHandoff.Reject.WrongTransport)
            invalidateDeviceFilesLocked()
            source = offeredSource
            deviceFilesSession = java.util.UUID.randomUUID().toString()
            _shell.value = shell
        }
        if (extras?.containsKey(HelperHandoff.KEY_RESTORED_AT) == true) {
            _restores.value = HelperRestoreReport(
                extras.getLong(HelperHandoff.KEY_RESTORED_AT), extras.getInt(HelperHandoff.KEY_RESTORES), extras.getLong(HelperHandoff.KEY_GAVE_UP_AT),
            )
        }
        Log.i(TAG, "helper pid $callingPid handed off")
        return Bundle().apply {
            putBoolean(HelperHandoff.KEY_ACCEPTED, true)
            putString(HelperHandoff.KEY_NEXT, next)
            putBinder(HelperHandoff.KEY_TOKEN, token)
        }
    }

    /**
     * Attach a helper binder obtained from Shizuku's UserService.
     * Verifies the remote identity runs as shell (2000) or root (0) and links death cleanup.
     */
    @Synchronized
    fun attachShizuku(binder: IBinder): IDeckShell? {
        val shell = IDeckShell.Stub.asInterface(binder) ?: return null
        val ids = runCatching { shell.identity() }.getOrNull()
        if (ids == null || ids.size < 2 || (ids[0] != HelperHandoff.SHELL_UID && ids[0] != 0)) {
            Log.w(TAG, "shizuku helper identity rejected: ${ids?.contentToString()}")
            return null
        }
        helperApi = ids.getOrNull(2) ?: 0
        try {
            binder.linkToDeath(
                {
                    synchronized(deviceFilesLock) {
                        if (_shell.compareAndSet(shell, null)) invalidateDeviceFilesLocked()
                    }
                },
                0,
            )
        } catch (_: Exception) {
            return null
        }
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            if (!sourceEnabled(HelperSource.Shizuku) || !selectedTransport().accepts(HelperSource.Shizuku)) return null
            invalidateDeviceFilesLocked()
            source = HelperSource.Shizuku
            deviceFilesSession = java.util.UUID.randomUUID().toString()
            _shell.value = shell
        }
        Log.i(TAG, "shizuku helper pid ${ids[1]} uid ${ids[0]} attached")
        return shell
    }

    /** Detach the Shizuku-backed helper and release any resources it held for Deck. */
    fun detachShizuku(shell: IDeckShell? = null) {
        val target = synchronized(deviceFilesLock) {
            val current = _shell.value
            if (shell == null || current === shell) {
                _shell.value = null
                invalidateDeviceFilesLocked()
                current
            } else {
                null
            }
        }
        if (target != null) {
            detachScope.launch { runCatching { target.releaseAll() } }
        }
    }

    private fun reject(callingUid: Int, why: HelperHandoff.Reject): Bundle {
        handoffDiagnostics.reject(why, callingUid)
        Log.w(TAG, "helper handoff rejected: ${handoffDiagnostics.lastRejection}")
        return Bundle().apply {
            putBoolean(HelperHandoff.KEY_ACCEPTED, false)
            putString(HelperHandoff.KEY_REASON, why.name)
        }
    }

    private companion object {
        const val TAG = "DeckHelperHub"
        const val PREFS = "builtin_helper"
    }

    private class PrefsNonceStore(context: Context) : NonceStore {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun load() = NonceSlots(
            prefs.getString("resume", null), prefs.getString("launch", null), prefs.getLong("launchAt", 0),
            prefs.getString("usb", null), prefs.getLong("usbAt", 0),
            source("launchSource"), source("resumeSource"),
        )

        private fun source(key: String): HelperSource =
            HelperSource.entries.firstOrNull { it.name == prefs.getString(key, null) } ?: HelperSource.Legacy
        // 同步写:助手拿到新口令后 Deck 可能马上被杀,新进程要认得它
        override fun save(slots: NonceSlots) {
            prefs.edit().putString("resume", slots.resume).putString("launch", slots.launch).putLong("launchAt", slots.launchAt)
                .putString("usb", slots.usb).putLong("usbAt", slots.usbAt)
                .putString("launchSource", slots.launchSource.name).putString("resumeSource", slots.resumeSource.name).commit()
        }
    }
}

/**
 * 内置助手交接 Binder 的入口。要对 shell 开放所以是 exported,清单里另要求 INTERACT_ACROSS_USERS_FULL
 * (shell 有,普通 App 没有),普通 App 连 provider 都拿不到;真正的把关在 [HelperHub.offer]。
 * 落点是 App 的那一份([PhoneServices.of]):App 对象在 provider 之前就构造好了,但交接调用可能早于或与 Application.onCreate 同时到达;
 * 安全靠 DeckApp.phone 与 [HelperHub] 里口令都是同步的 lazy(谁先到谁建、只建一次),[HelperHub.offer] 本身也加了锁,不依赖 onCreate 先跑完。
 */
open class HandoffProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != HelperHandoff.METHOD_ATTACH) return null
        val ctx = context ?: return null
        return PhoneServices.of(ctx).hub.offer(extras, Binder.getCallingUid(), Binder.getCallingPid())
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
