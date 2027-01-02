package com.meixu6693.dshdeck.ui.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import com.meixu6693.dshdeck.R

/**
 * 全局通知样式：图标、分类、可见性、锁屏公开副本、按钮和频道创建都从这里出。
 * 业务只提供「标题 / 正文 / 动作」，不再各自拼一套 Builder——那样锁屏行为、按钮语义迟早走样。
 */
object DeckNotify {
    // Read the linked resource ID. A const alias can inline the compile-time placeholder (0).
    val ICON: Int get() = R.drawable.ic_notification

    /** 幂等建频道；重复调用只是更新已有频道的配置。 */
    fun channel(
        context: Context, id: String, name: Int,
        importance: Int = NotificationManager.IMPORTANCE_DEFAULT,
        configure: NotificationChannel.() -> Unit = {},
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(id, context.getString(name), importance).apply(configure))
    }

    /** 用户在系统里把这个频道关掉了。 */
    fun muted(context: Context, id: String): Boolean =
        context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE

    /** 统一底座：同一个图标、同样的「只提醒一次」、锁屏不外露内容（公开副本另给）。 */
    fun base(context: Context, channel: String, title: CharSequence, text: CharSequence): Notification.Builder =
        Notification.Builder(context, channel)
            .setSmallIcon(ICON)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)

    /** 展开后的大字正文。 */
    fun bigText(builder: Notification.Builder, detail: CharSequence): Notification.Builder =
        builder.setStyle(Notification.BigTextStyle().bigText(detail))

    /** 常驻服务通知：同一图标、不可划掉、不重复提醒、归到服务分类。 */
    fun service(context: Context, channel: String, title: CharSequence, text: CharSequence? = null): Notification.Builder =
        Notification.Builder(context, channel)
            .setSmallIcon(ICON)
            .setContentTitle(title)
            .apply { if (text != null) setContentText(text) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)

    /** 锁屏公开副本：只说「要同意哪一类操作」，对象和内容解锁后才看得到。 */
    fun publicVersion(context: Context, channel: String, title: CharSequence): Notification =
        Notification.Builder(context, channel)
            .setSmallIcon(ICON)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.confirmation_locked_hint))
            .build()

    /** 统一按钮：锁屏上点「同意」要先解锁。 */
    fun action(
        context: Context, service: Class<*>, action: String, title: Int,
        data: Uri, code: Int, approve: Boolean = false, extras: (Intent) -> Unit = {},
    ): Notification.Action {
        val intent = Intent(context, service).setAction(action).setData(data).also(extras)
        val pending = PendingIntent.getService(context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
        return Notification.Action.Builder(Icon.createWithResource(context, ICON), context.getString(title), pending)
            .apply { if (approve && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAuthenticationRequired(true) }
            .build()
    }
}