package app.hoshino.harness.phone

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** m2.24 通知监听：只在内存里保留当前通知，让 AI 经 phone_notifications 读取 / 清除 / 点开 / 回复。不落盘、不上传。 */
class HoshinoNotificationService : NotificationListenerService() {
    override fun onListenerConnected() { instance = this }
    override fun onNotificationPosted(sbn: StatusBarNotification) = app.hoshino.harness.workbench.LocalTriggers.posted(this, sbn)
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    fun snapshot(): Array<StatusBarNotification> = runCatching { activeNotifications }.getOrDefault(emptyArray())
    companion object { @Volatile var instance: HoshinoNotificationService? = null }
}
