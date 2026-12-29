package com.meixu6693.dshdeck.settings

import android.content.Context
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.net.ProxyAddress
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 网络代理,形如 `http://[用户:密码@]主机:端口`;空串表示不用,直连。
 * 地址里可能带账号密码,所以和服务商的 Key 一样经 [KeyCipher] 加密后单独存一个文件,不进明文的偏好设置,也不写进日志。
 * Deck 网络请求和 WebView 共享代理配置。首次安装按需传给安装命令，常规命令沿用用户环境。
 */
class NetProxyStore(
    private val dir: File,
    private val cipher: KeyCipher,
    /** 存了新值之后调(让已建好的连接按新设置重连)。 */
    private val onChange: () -> Unit = {},
) {
    private val file = File(dir, FILE)
    @Volatile private var cached: String? = null

    /** 存着的代理;没有、或解不开(换过机、密钥没了)时为空串。 */
    @Synchronized fun get(): String {
        cached?.let { return it }
        val stored = runCatching { if (file.isFile) String(cipher.decrypt(file.readBytes()), Charsets.UTF_8) else "" }.getOrDefault("")
        return stored.also { cached = it }
    }

    /** 存下 [proxy](去掉两头空白);空的就删掉文件。调用方先用 [valid] 核对过。 */
    fun set(proxy: String) {
        synchronized(this) {
            val v = proxy.trim()
            require(valid(v)) { "not a proxy address" }
            if (v.isEmpty()) file.delete() else write(v)
            cached = v
        }
        onChange()
    }

    private fun write(v: String) {
        dir.mkdirs()
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeBytes(cipher.encrypt(v.toByteArray(Charsets.UTF_8)))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private const val FILE = "net-proxy.bin"
        private const val KEY_ALIAS = "deck-net-proxy"

        /** 空串(不用),或带协议、主机、端口的代理地址(http、https、socks5、socks5h),后面不带路径。 */
        fun valid(proxy: String): Boolean = ProxyAddress.valid(proxy)

        /** 给人看的写法:不带账号密码(日志和界面均不可暴露凭据)。 */
        fun display(proxy: String): String = ProxyAddress.parse(proxy)?.display.orEmpty()

        @Volatile private var instance: NetProxyStore? = null

        /** 产品里的那一份;第一次取时把 [NetProxy.shared] 接上它。 */
        fun get(context: Context): NetProxyStore = instance ?: synchronized(this) {
            instance ?: NetProxyStore(
                File(context.applicationContext.filesDir, "settings"), KeystoreKeyCipher(KEY_ALIAS),
                onChange = { NetProxy.shared.changed(); WebProxy.apply() },
            ).also { store ->
                instance = store
                NetProxy.sharedSource = store::get
            }
        }
    }
}
