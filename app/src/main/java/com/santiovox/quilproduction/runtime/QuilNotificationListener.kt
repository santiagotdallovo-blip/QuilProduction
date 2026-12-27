package com.santiovox.quilproduction.runtime

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Acesso a notificações (acesso especial que o USUÁRIO liga para o Quil). Serve a dois recursos, cada um com a
 * permissão do Quil para o app: `notifications.read` (ler e dispensar notificações de outros apps) e `controlcenter`
 * (sessões de mídia de outros apps, que o Android só entrega a quem tem este acesso).
 *
 * As notificações do próprio Quil (de outros apps do Quil) nunca são entregues: um app do Quil não lê outro.
 */
class QuilNotificationListener : NotificationListenerService() {
    companion object {
        @Volatile
        var instance: QuilNotificationListener? = null
            private set

        /** (tipo "posted" | "removed", notificação) */
        val subscribers = CopyOnWriteArrayList<(String, StatusBarNotification) -> Unit>()

        fun component(c: Context) = ComponentName(c, QuilNotificationListener::class.java)

        fun visible(c: Context, sbn: StatusBarNotification) = sbn.packageName != c.packageName

        fun json(c: Context, sbn: StatusBarNotification): JSONObject {
            val n = sbn.notification
            val e = n.extras
            val label = runCatching {
                val pm = c.packageManager
                @Suppress("DEPRECATION") // a versão com flags é do Android 13+; o Quil vai até o 8
                pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
            }.getOrElse { sbn.packageName }
            return JSONObject()
                .put("key", sbn.key)
                .put("package", sbn.packageName)
                .put("app", label)
                .put("title", e?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: JSONObject.NULL)
                .put("text", e?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: JSONObject.NULL)
                .put("subText", e?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: JSONObject.NULL)
                .put("bigText", e?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: JSONObject.NULL)
                .put("postTime", sbn.postTime)
                .put("ongoing", sbn.isOngoing)
                .put("clearable", sbn.isClearable)
                .put("category", n.category ?: JSONObject.NULL)
                .put("group", sbn.groupKey ?: JSONObject.NULL)
                .put("media", e?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true)
        }
    }

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (visible(this, sbn)) subscribers.forEach { runCatching { it("posted", sbn) } }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (visible(this, sbn)) subscribers.forEach { runCatching { it("removed", sbn) } }
    }
}
