package com.meixu6693.dshdeck.about

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Network
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.net.NetProxy
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class DownloadPhase { Idle, Downloading, Paused, Ready, Failed }

data class ApkDownloadState(
    val phase: DownloadPhase = DownloadPhase.Idle,
    val bytes: Long = 0,
    val total: Long = -1,
    val source: String = "",
    val bytesPerSecond: Long = 0,
) {
    val detail: String get() = buildList {
        if (source.isNotEmpty()) add(source)
        if (bytesPerSecond > 0) {
            add("${bytesPerSecond / 1024} KiB/s")
            if (total > bytes) add("预计剩余 ${1 + (total - bytes - 1) / bytesPerSecond} 秒")
        }
    }.joinToString(" · ")

    val percent: Int? get() = if (total > 0) ((bytes.toDouble() / total) * 100).toInt().coerceIn(0, 100) else null
}

/** 只有 DownloadManager 需要外部目录。Deck 自行下载的文件与 update_files.xml 共用内部目录。 */
internal class ApkUpdateFiles(private val filesDir: File, private val downloads: () -> File?) {
    fun directory(viaApp: Boolean): File? =
        if (viaApp) filesDir.resolve("apk-updates") else downloads()?.resolve("updates")

    private fun isUpdate(name: String) = name.startsWith("update-") && name.endsWith(".apk") && '/' !in name

    fun recorded(viaApp: Boolean, name: String): File? =
        if (isUpdate(name)) directory(viaApp)?.resolve(name) else null

    fun prepare(viaApp: Boolean, resume: File?): File {
        val folder = checkNotNull(directory(viaApp)) { "外部存储暂不可用，请检查后重试" }
        require(resume == null || viaApp && resume.parentFile == folder)
        check(folder.mkdirs() || folder.isDirectory) { "无法创建更新目录，请检查存储空间" }
        val keep = resume?.let { ProxiedApkDownload.partial(it) }
        folder.listFiles()?.forEach { if (it != keep && isUpdate(it.name)) it.delete() }
        return resume ?: File(folder, "update-${UUID.randomUUID()}.apk")
    }
}

/**
 * 手动直连下载交给系统，保存任务编号，进程重启后仍能查询、取消或安装。
 * 镜像、代理或绑定 Wi-Fi 时由 Deck 自行下载。方法在 IO 线程调用。
 */
class ApkUpdater(
    private val context: Context,
    private val net: NetProxy = NetProxy.shared,
    /** 当前的镜像设置;下载开始时取一次,下载途中改开关或顺序不影响这一次。 */
    private val mirrorSettings: () -> MirrorSettings = { MirrorSettings.OFF },
) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("apk-update", Context.MODE_PRIVATE)
    private val files = ApkUpdateFiles(context.filesDir) { context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) }
    private val viaApp: Boolean get() = prefs.getBoolean("internal", false)
    private val file: File? get() = prefs.getString("file", null)?.let { files.recorded(viaApp, it) }

    init {
        // 旧版 viaApp 记录指向外部卷。只清理这一份及其断点，不让旧路径进入新安装流程。
        if (prefs.getBoolean("viaApp", false)) {
            file?.let {
                ProxiedApkDownload.partial(it).delete()
                it.delete()
            }
            prefs.edit().clear().apply()
        }
    }

    @Synchronized
    fun state(release: ReleaseInfo): ApkDownloadState =
        if (prefs.getString("url", null) != release.apkUrl) ApkDownloadState() else recorded()

    /** 记下的那个下载任务现在的状态;系统里查不到这个任务算失败。 */
    private fun recorded(): ApkDownloadState {
        if (viaApp) return file?.let(proxied::state) ?: ApkDownloadState(DownloadPhase.Failed)
        val id = prefs.getLong("id", -1)
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (cursor.moveToFirst()) {
                fun number(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
                val phase = when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING -> DownloadPhase.Downloading
                    DownloadManager.STATUS_PAUSED -> DownloadPhase.Paused
                    DownloadManager.STATUS_SUCCESSFUL -> if (file?.isFile == true) DownloadPhase.Ready else DownloadPhase.Failed
                    else -> DownloadPhase.Failed
                }
                return ApkDownloadState(phase, number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR), number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            }
        }
        return ApkDownloadState(DownloadPhase.Failed)
    }

    @Synchronized
    /** 自动下载传入当前 Wi-Fi，手动下载沿用系统默认网络。 */
    fun download(release: ReleaseInfo, wifi: Network? = null, switching: Boolean = false) {
        val official = requireNotNull(release.apkUrl)
        ApkIntegrity.requireOfficialUrl(official)
        if (!canSelfUpdate()) throw ApkRejected(ApkRejected.Reason.DifferentPackage)
        requireSelection(release, switching)
        val settings = mirrorSettings()
        val sources = MirrorRoute.candidates(official, settings)
        sources.forEach { ApkIntegrity.requireTrustedDownloadUrl(it, official, settings.mirrors) }
        val proxy = net.proxyFor(Uri.parse(official).host.orEmpty())
        // 下载的「身份」始终是官方地址:镜像开关或顺序变了,已经下好的同一份包不用重下。
        // 「暂停」不算在途:系统下载器有时会卡在暂停不自动恢复,再点下载就取消重下,给用户一个手动续上的口子。
        val pinnedSize = release.apkSize?.takeIf {
            it > 0 && ApkIntegrity.validDigest(release.apkDigest)
        }
        val sameAsset = prefs.getString("url", null) == official &&
            (!viaApp || prefs.getString("digest", null) == release.apkDigest &&
                prefs.getLong("size", -1) == (pinnedSize ?: -1L))
        if (sameAsset && state(release).phase in
            listOf(DownloadPhase.Downloading, DownloadPhase.Ready)) return
        val resume = file?.takeIf { viaApp && sameAsset && pinnedSize != null }
        // The engine APK is much larger. Keep it in private storage and resume only a
        // partial download pinned to the same source, digest and length.
        val inApp = release.variant == ApkVariant.Gecko || resume != null || wifi != null || proxy != null || sources.size > 1
        if (resume == null) cancel()
        val target = files.prepare(inApp, resume)
        if (inApp) {
            check(prefs.edit().putBoolean("internal", true).putString("url", official).putString("file", target.name)
                .putString("digest", release.apkDigest).putLong("size", pinnedSize ?: -1).commit()) { "could not save download" }
            proxied.start(sources, target, wifi, pinnedSize) {
                verifyApk(it, release, switching)
            }
            return
        }
        val url = official
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("Deck ${release.version}")
            .setMimeType("application/vnd.android.package-archive")
            // 只在下载中显示通知:完成后的通知一点就会绕过下面的校验直接打开安装包,所以不留。
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(target))
        val id = manager.enqueue(request)
        if (!prefs.edit().putLong("id", id).putString("url", url).putString("file", target.name).commit()) {
            manager.remove(id)
            error("could not save download")
        }
    }

    @Synchronized
    internal fun cancelIfCurrent(release: ReleaseInfo) {
        if (release.apkUrl != null && prefs.getString("url", null) == release.apkUrl) cancel()
    }

    @Synchronized
    fun cancel() {
        if (viaApp) {
            proxied.cancel()
            file?.let { ProxiedApkDownload.partial(it).delete() }
        }
        val id = prefs.getLong("id", -1)
        if (id != -1L) manager.remove(id)
        val target = file
        check(target == null || !target.exists() || target.delete())
        check(prefs.edit().clear().commit())
    }

    /** 已经装上(或装了更新的版本)后,下好的安装包没用了:启动时清掉。下载中、暂停、失败的留给关于页处理。 */
    @Synchronized
    fun dropInstalled() {
        if (!canSelfUpdate()) {
            if (file != null) cancel()
            return
        }
        val target = file ?: return
        if (recorded().phase != DownloadPhase.Ready) return
        val archive = archiveInfo(target, 0)
        val installed = installedInfo(0)
        if (archive != null && (archive.longVersionCode > installed.longVersionCode ||
                archive.longVersionCode == installed.longVersionCode && devChannel &&
                AppVersion.isNewer(archive.versionName.orEmpty(), BuildConfig.VERSION_NAME))) return
        cancel()
    }

    /**
     * 只接受本应用、更高版本、同一签名的完整附件;没通过就删掉文件并抛 [ApkRejected]。
     * 系统安装器之后还会再验签名并要求用户确认。
     */
    @Synchronized
    fun installIntent(release: ReleaseInfo, switching: Boolean = false): Intent {
        check(state(release).phase == DownloadPhase.Ready)
        ApkIntegrity.requireOfficialUrl(requireNotNull(release.apkUrl))
        val target = checkNotNull(file) { "更新包不可用，请检查存储后重试" }
        try {
            if (!canSelfUpdate()) throw ApkRejected(ApkRejected.Reason.DifferentPackage)
            verifyApk(target, release, switching)
        } catch (e: ApkRejected) {
            cancel()
            throw e
        }
        val uri = if (viaApp) {
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.updatefiles", target)
            } catch (_: IllegalArgumentException) {
                // FileProvider 的原始错误包含设备上的完整路径。
                error("无法将更新包交给系统安装器，请从 GitHub 发布页下载安装")
            }
        } else manager.getUriForDownloadedFile(prefs.getLong("id", -1)) ?: error("missing APK")
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Deck also accepts shared files. Send the verified APK only to the system installer.
        val pm = context.packageManager
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        val installer = pm.queryIntentActivities(intent, flags).firstOrNull {
            val pkg = it.activityInfo.packageName
            pkg != context.packageName && it.activityInfo.exported &&
                pm.checkPermission(android.Manifest.permission.INSTALL_PACKAGES, pkg) == PackageManager.PERMISSION_GRANTED
        }?.activityInfo ?: error("未找到系统安装器，请从发布页下载安装")
        return intent.setClassName(installer.packageName, installer.name)
    }

    private val devChannel get() = AppUpdateChannelRule.of(context.packageName, BuildConfig.BUILD_TYPE,
        BuildConfig.VERSION_NAME) == AppUpdateChannel.Dev

    private fun requireSelection(release: ReleaseInfo, switching: Boolean) =
        ApkIntegrity.requireSelection(release, ApkVariant.installed, BuildConfig.VERSION_NAME, devChannel, switching)

    private fun verifyApk(target: File, release: ReleaseInfo, switching: Boolean) {
        requireSelection(release, switching)
        ApkIntegrity.verify(target, release.apkSize, release.apkDigest)
        val archive = archiveInfo(target, SIGNING_FLAGS or PackageManager.GET_META_DATA)
            ?: throw ApkRejected(ApkRejected.Reason.Corrupt)
        val installed = installedInfo(SIGNING_FLAGS)
        ApkIntegrity.requireUpdateTarget(
            archive.packageName, context.packageName, archive.longVersionCode, installed.longVersionCode,
            allowSameVersionCode = devChannel && !switching && AppVersion.isNewer(release.version, BuildConfig.VERSION_NAME),
        )
        if (archive.versionName != release.version) throw ApkRejected(ApkRejected.Reason.Corrupt)
        ApkIntegrity.requireVariant(release, archive.applicationInfo?.metaData?.getString(ApkVariant.META_DATA),
            archive.longVersionCode, BuildConfig.VERSION_NAME, installed.longVersionCode)
        ApkIntegrity.requireSameSigner(installed.signers(), archive.signers(), archive.signerHistory())
    }

    /** 正式包和 dev 预发布包走各自的通道;调试/测试构建不能应用内覆盖自己。 */
    fun canSelfUpdate(): Boolean = ApkIntegrity.canSelfUpdate(
        context.packageName, BuildConfig.BUILD_TYPE, BuildConfig.VERSION_NAME,
    )

    @Suppress("DEPRECATION")
    private fun archiveInfo(target: File, flags: Int): PackageInfo? =
        context.packageManager.getPackageArchiveInfo(target.path, flags)

    @Suppress("DEPRECATION")
    private fun installedInfo(flags: Int): PackageInfo = context.packageManager.getPackageInfo(context.packageName, flags)

    /** 当前签名证书;个别系统读安装包时不给 signingInfo,退回旧字段 signatures。 */
    @Suppress("DEPRECATION")
    private fun PackageInfo.signers(): Set<String> =
        (signingInfo?.apkContentsSigners ?: signatures).orEmpty().map { ApkIntegrity.sha256(it.toByteArray()) }.toSet()

    /** 轮换过签名的包带着历史证书;多个签名者时没有历史。 */
    private fun PackageInfo.signerHistory(): Set<String> {
        val info = signingInfo ?: return emptySet()
        if (info.hasMultipleSigners()) return emptySet()
        return info.signingCertificateHistory.orEmpty().map { ApkIntegrity.sha256(it.toByteArray()) }.toSet()
    }

    private companion object {
        /** 进程内只下载一份更新。 */
        val proxied by lazy {
            ProxiedApkDownload(NetProxy.shared.client(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS)))
        }

        @Suppress("DEPRECATION")
        const val SIGNING_FLAGS = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    }
}
