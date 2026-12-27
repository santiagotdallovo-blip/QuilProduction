package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission

/**
 * V5 §54 — modo offline estrito por app.
 *
 * Um app em modo estrito abre no processo `:selado` ([NetSeal]), onde o kernel recusa qualquer socket de rede e
 * qualquer `connect()`: nem WebRTC, nem WebSocket, nem DNS saem, venham da página ou de código nativo. Sem o modo
 * estrito, "sem permissão de rede" no WebView NÃO é isolamento completo (WebRTC fura, medido) e o Quil diz isso.
 *
 * Política:
 * - apps importados a partir da V5 que não declaram nenhuma permissão de rede nascem estritos ([defaultForNewApp]);
 * - apps que já existiam continuam como estavam (o armazenamento web — localStorage/IndexedDB — fica numa pasta do
 *   WebView por processo; mudar de processo deixaria esses dados para trás); o usuário pode ligar em Detalhes;
 * - no processo selado as permissões de rede e as que levariam a página para outro processo (janela flutuante, tela
 *   inicial, widgets de outros apps, segundo plano) ficam negadas ([deniedWhenSealed]).
 *
 * A escolha fica em SharedPreferences gravadas só pelo processo principal (importação e Detalhes); o processo selado
 * nunca grava aqui.
 */
object Isolation {
    private const val PREFS = "isolation"

    val NETWORK = setOf(
        QuilPermission.NETWORK_INTERNET, QuilPermission.NETWORK_LOCAL, QuilPermission.NETWORK_LOOPBACK, QuilPermission.NETWORK_SERVER,
    )

    /** Recursos que rodariam a página ou o app fora do processo selado, ou que exigem rede por natureza. */
    private val INCOMPATIBLE_IDS = setOf("overlay", "launcher", "interface", "widgets.host", "background", "vpn")

    fun deniedWhenSealed(p: QuilPermission): Boolean = p in NETWORK || p.id in INCOMPATIBLE_IDS

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Modo estrito pedido para o app (e possível neste aparelho). */
    fun strict(c: Context, appId: String): Boolean = prefs(c).getBoolean("strict:$appId", false) && NetSeal.supported(c)

    /** O usuário (ou a importação) pediu o modo estrito, mesmo que o aparelho não o permita. */
    fun requested(c: Context, appId: String): Boolean = prefs(c).getBoolean("strict:$appId", false)

    /** Permissões declaradas que o modo estrito deixaria sem efeito (para mostrar ao usuário). */
    fun blockedBy(app: AppEntity): List<String> = app.declaredPermissions.filter { id ->
        QuilPermission.fromId(id)?.let { deniedWhenSealed(it) } ?: false
    }.sorted()

    /** Novos apps sem nenhuma permissão de rede nem recurso incompatível nascem estritos. Com o WebView antigo demais não: o processo sem rede só existe com ele, e o app nem abriria. */
    fun defaultForNewApp(app: AppEntity): Boolean = blockedBy(app).isEmpty() && NetSeal.supported() && WebViewFactory.unsupportedReason() == null

    fun setStrict(c: Context, appId: String, on: Boolean) {
        prefs(c).edit().putBoolean("strict:$appId", on).apply()
    }

    fun forget(c: Context, appId: String) {
        val was = requested(c, appId)
        prefs(c).edit().remove("strict:$appId").apply()
        if (was) SealedMaintenance.clearWebData(c, appId)
    }

    fun describe(c: Context, appId: String): org.json.JSONObject = org.json.JSONObject()
        .put("strictOffline", strict(c, appId))
        .put("sealedProcess", NetSeal.sealed)
        .put("networkGuarantee", if (NetSeal.sealed) "kernel" else "best_effort_webrtc_possible")
}

/**
 * Serviço que vive no processo `:selado`: apaga do armazenamento web DESSE processo os dados de um app removido (o
 * WebView de cada processo tem a própria pasta; o processo principal não alcança a do selado).
 */
class SealedMaintenance : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val appId = intent?.getStringExtra("appId")
        if (intent?.action == ACTION_CLEAR && appId != null && VirtualHost.isValidId(appId)) {
            if (runCatching { WebDataCleaner.web(applicationContext, appId) { stopSelf(startId) } }.isSuccess) return START_NOT_STICKY
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_CLEAR = "quil.sealed.CLEAR_WEB_DATA"

        fun clearWebData(c: Context, appId: String) {
            runCatching {
                c.startService(Intent(c, SealedMaintenance::class.java).setAction(ACTION_CLEAR).putExtra("appId", appId))
            }
        }
    }
}
