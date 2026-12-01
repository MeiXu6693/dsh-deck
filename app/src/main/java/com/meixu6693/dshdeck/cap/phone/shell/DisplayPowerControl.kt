package com.meixu6693.dshdeck.cap.phone.shell

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.Process
import android.util.Log
import java.lang.reflect.Method

/** 内置助手 API 版本:2 起提供物理屏电源接口。旧版助手没有 helperApi(),物理熄屏能力不可用。 */
internal const val HELPER_API = 2

/**
 * 物理显示屏电源:直接调 SurfaceControl.setDisplayPowerMode(token, OFF/NORMAL),不经过 PowerManager,
 * 因此不改变 isInteractive、不锁屏,任务照常在自己的虚拟屏上跑。参照 Extinguish 的做法:
 * token 先取 services.jar 里的 com.android.server.display.DisplayControl,失败退回
 * SurfaceControl.getInternalDisplayToken();只在内置助手进程(shell/root 身份)里用。
 */
internal class DisplayPowerControl {
    private val isPrivilegedHelper = Process.myUid().let { it == ShellContext.SHELL_UID || it == 0 }
    @Volatile private var token: IBinder? = null
    @Volatile private var logged = false

    private val surfaceControl: Class<*>? by lazy {
        runCatching { Class.forName("android.view.SurfaceControl") }.getOrNull()
    }

    private val setPowerMethod: Method? by lazy {
        val cls = surfaceControl ?: return@lazy null
        runCatching { cls.getMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType) }
            .recoverCatching {
                cls.getDeclaredMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }
            }
            .getOrNull()
    }

    private val offMode: Int by lazy { mode("POWER_MODE_OFF", 0) }
    private val normalMode: Int by lazy { mode("POWER_MODE_NORMAL", 2) }

    private fun mode(name: String, fallback: Int): Int =
        runCatching { surfaceControl?.getField(name)?.getInt(null) }.getOrNull() ?: fallback

    /** 只解析 token 和方法,不改变屏幕状态。0=不支持 1=可用。 */
    fun api(): Int {
        val missing = when {
            !isPrivilegedHelper -> "shell identity"
            setPowerMethod == null -> "setDisplayPowerMode"
            displayToken() == null -> "physical display token"
            else -> return 1
        }
        Log.w(TAG, "Display power unavailable: $missing")
        return 0
    }

    fun setPower(on: Boolean): Boolean {
        if (!isPrivilegedHelper) return false
        val method = setPowerMethod ?: return false
        val display = token ?: displayToken()?.also { token = it } ?: return false
        return try {
            method.invoke(null, display, if (on) normalMode else offMode)
            true
        } catch (t: Throwable) {
            token = null
            if (!logged) {
                logged = true
                Log.w(TAG, "setDisplayPower failed", t)
            }
            false
        }
    }

    private fun displayToken(): IBinder? = physicalToken() ?: internalToken()

    /** SurfaceFlinger 的内屏 token:老接口,多数系统仍保留。 */
    private fun internalToken(): IBinder? = runCatching {
        val cls = surfaceControl ?: return@runCatching null
        cls.getMethod("getInternalDisplayToken").invoke(null) as? IBinder
    }.getOrNull()

    /**
     * com.android.server.display.DisplayControl.getPhysicalDisplayToken(第一个物理屏)。
     * 这个类在 services.jar 里,按 Extinguish 的办法用 ClassLoaderFactory 加载并显式加载 android_servers。
     */
    private fun physicalToken(): IBinder? = runCatching {
        val cls = displayControlClass ?: return@runCatching null
        val ids = cls.getMethod("getPhysicalDisplayIds").invoke(null) as? LongArray ?: return@runCatching null
        val id = ids.firstOrNull() ?: return@runCatching null
        cls.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, id) as? IBinder
    }.getOrNull()

    // Physical display power without locking the device requires framework APIs.
    // Both entry points restrict this lookup to the shell or root helper process.
    private val displayControlClass: Class<*>? by lazy { loadDisplayControlClass() }

    @SuppressLint("BlockedPrivateApi")
    private fun loadDisplayControlClass(): Class<*>? = runCatching {
        val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
        val create = factory.getDeclaredMethod(
            "createClassLoader",
            String::class.java, String::class.java, String::class.java, ClassLoader::class.java,
            Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java,
        ).apply { isAccessible = true }
        val loader = create.invoke(
            null, "/system/framework/services.jar", null, null,
            ClassLoader.getSystemClassLoader(), 0, true, null,
        ) as ClassLoader
        val cls = loader.loadClass("com.android.server.display.DisplayControl")
        val load = Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
        load.isAccessible = true
        load.invoke(Runtime.getRuntime(), cls, "android_servers")
        cls
    }.onFailure { Log.w(TAG, "Could not load DisplayControl from services.jar", it) }.getOrNull()

    private companion object {
        const val TAG = "DeckDisplayPower"
    }
}
