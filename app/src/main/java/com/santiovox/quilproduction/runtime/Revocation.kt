package com.santiovox.quilproduction.runtime

import android.content.Context
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Permissões que a chamada em andamento usou: se uma delas for revogada, a chamada é cancelada e nada é entregue. */
class CallPermissions : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CallPermissions>

    val used: MutableSet<QuilPermission> = ConcurrentHashMap.newKeySet()

    /** Preenchido pelo [QuilBridge] quando uma permissão usada é revogada com a chamada em andamento. */
    @Volatile
    var revoked: QuilPermission? = null
}

/** A mudança tirou algo que o app tinha? (vira negado, ou deixa de estar permitido) */
fun isRevocation(old: PermState, new: PermState): Boolean = old != new && (new == PermState.DENY || old == PermState.ALLOW)

/**
 * Efeitos de uma revogação que NÃO dependem do app estar aberto (Detalhes com o app fechado, atualização com menos
 * permissões). O que vive dentro de um app aberto (canais, arquivos, chamadas) é tratado pelo [QuilBridge].
 */
object Revocation {
    fun applyOffline(context: Context, appId: String, p: QuilPermission, audit: (String) -> Unit) {
        val app = context.applicationContext
        val container = (app as com.santiovox.quilproduction.QuilApp).container
        fun step(what: String, block: () -> Unit) = runCatching(block).onFailure { audit("${p.id}: falha ao $what") }
        when (p) {
            QuilPermission.BACKGROUND -> step("encerrar segundo plano") {
                container.keeper.release(appId)
                container.keeper.releaseDownloads(appId)
            }
            QuilPermission.TERMUX -> step("encerrar o Linux nativo") { TermuxInternal.revoke(app, appId) }
            // O filtro de rede é instalado ao iniciar: quem já roda com rede precisa ser encerrado.
            QuilPermission.NETWORK_INTERNET -> step("encerrar programas com rede do Termux interno") { TermuxInternal.stopApp(appId, onlyNetworked = true) }
            QuilPermission.SCHEDULE -> step("cancelar agendamentos") { Scheduler.removeApp(app, appId) }
            QuilPermission.NOTIFICATIONS -> step("remover notificações") { container.notifier.cancelAll(appId) }
            QuilPermission.WIDGETS -> step("limpar widgets") { WidgetStore.clearApp(app, appId, unbind = false) }
            QuilPermission.WIDGETS_HOST -> step("esconder widgets de outros apps") { AppWidgetHosting.hideApp(appId) }
            QuilPermission.SCREEN_RECORD, QuilPermission.MICROPHONE -> step("parar a gravação") { ScreenRecordService.stopForApp(appId, "revoked") }
            QuilPermission.OVERLAY_ELEMENTS -> step("retirar os elementos da tela") { OverlayController.closeApp(app, appId) }
            QuilPermission.INTERFACE -> step("devolver a interface original") { Morph.forget(app, appId, "a permissão de ser a interface foi retirada", container.registry.get(appId)?.name.orEmpty()) }
            QuilPermission.TOUCH_OUTSIDE -> step("parar o roteiro de toques") { TouchRunner.stopApp(appId, "revoked") }
            QuilPermission.VPN -> step("desligar a VPN") { VpnController.downAsync(app, appId) }
            else -> Unit
        }
        for (effect in extraEffects) step("aplicar efeito") { effect(app, appId, p) }
    }

    /** Recursos que vivem fora do app (widgets, gravação, VPN) registram aqui o que fazer na revogação. */
    val extraEffects = java.util.concurrent.CopyOnWriteArrayList<(Context, String, QuilPermission) -> Unit>()
}
