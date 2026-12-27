package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.PromptResult
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/** Quem mostra o diálogo "este app quer usar X" (a tela do app em execução). */
interface PermissionPrompter {
    suspend fun ask(app: AppEntity, perm: QuilPermission, declared: Boolean): PromptResult
}

/**
 * Porta de TODA permissão de um app em execução. Decide por estado:
 *  - permitida sempre (ou "só desta vez" nesta sessão) -> passa;
 *  - negada sempre (ou "só desta vez") -> barra sem perguntar;
 *  - sem decisão -> pergunta ao usuário (um diálogo por vez; chamadas simultâneas da mesma permissão
 *    compartilham a mesma pergunta).
 *
 * "Só desta vez" vale até o app ser fechado (a sessão é a vida do WebView).
 */
class PermissionGate(
    private val appId: String,
    private val registry: AppRegistry,
    private val repo: AppRepository,
    private val prompter: PermissionPrompter,
    private val scope: CoroutineScope,
    /** Para o registro de atividade: cada decisão do usuário no diálogo. */
    private val onDecision: (QuilPermission, PromptResult) -> Unit = { _, _ -> },
) {
    private val allowedNow = ConcurrentHashMap.newKeySet<String>()
    private val deniedNow = ConcurrentHashMap.newKeySet<String>()
    private val pending = HashMap<String, CompletableDeferred<Boolean>>() // só na thread principal
    private val dialogs = Mutex()

    fun peek(p: QuilPermission): PermState {
        // V5 §54: no processo selado a rede não existe (o kernel recusa); o que a exigiria fica negado, sem perguntar.
        if (NetSeal.sealed && Isolation.deniedWhenSealed(p)) return PermState.DENY
        val app = registry.get(appId) ?: return PermState.DENY
        // A decisão PERMANENTE (Detalhes ou "sempre" do diálogo) manda: se o usuário mudou de ideia com o app aberto,
        // uma resposta antiga "só desta vez" não pode contradizê-la. As temporárias só valem enquanto estiver em "perguntar".
        val saved = app.stateOf(p)
        if (saved != PermState.ASK) return saved
        if (p.id in allowedNow) return PermState.ALLOW
        if (p.id in deniedNow) return PermState.DENY
        return PermState.ASK
    }

    /** Só a decisão PERMANENTE (ignora "só desta vez"): para recursos que exigem a permissão em Permitir. */
    fun saved(p: QuilPermission): PermState = registry.get(appId)?.stateOf(p) ?: PermState.DENY

    suspend fun check(p: QuilPermission): Boolean {
        val ok = when (peek(p)) {
            PermState.ALLOW -> true
            PermState.DENY -> false
            PermState.ASK -> askUser(p)
        }
        // Registra o uso na chamada em andamento (revogar cancela a chamada).
        if (ok) currentCoroutineContext()[CallPermissions]?.used?.add(p)
        return ok
    }

    /** Para threads de E/S do WebView (shouldInterceptRequest): espera a resposta do usuário, no máximo [timeoutMs]. */
    fun checkBlocking(p: QuilPermission, timeoutMs: Long = 120_000): Boolean = when (peek(p)) {
        PermState.ALLOW -> true
        PermState.DENY -> false
        PermState.ASK -> runBlocking {
            try {
                withTimeout(timeoutMs) { askUser(p) }
            } catch (_: TimeoutCancellationException) {
                false
            }
        }
    }

    private suspend fun askUser(p: QuilPermission): Boolean = withContext(Dispatchers.Main.immediate) {
        pending[p.id]?.let { return@withContext it.await() }
        val d = CompletableDeferred<Boolean>()
        pending[p.id] = d
        scope.launch {
            try {
                dialogs.withLock {
                    val now = peek(p) // outra pergunta pode ter decidido enquanto esta esperava na fila
                    if (now != PermState.ASK) {
                        d.complete(now == PermState.ALLOW)
                        return@withLock
                    }
                    val app = registry.get(appId)
                    if (app == null) {
                        d.complete(false)
                        return@withLock
                    }
                    val result = prompter.ask(app, p, declared = p.id in app.declaredPermissions)
                    apply(p, result)
                    d.complete(result == PromptResult.ALLOW_ALWAYS || result == PromptResult.ALLOW_ONCE)
                }
            } catch (e: CancellationException) {
                d.complete(false)
                throw e
            } catch (_: Exception) {
                d.complete(false)
            } finally {
                pending.remove(p.id)
            }
        }
        d.await()
    }

    /** O usuário mudou o estado salvo (Detalhes): esquece respostas temporárias que contradigam a nova decisão. */
    fun forgetTemporary(p: QuilPermission) {
        allowedNow.remove(p.id)
        deniedNow.remove(p.id)
    }

    private suspend fun apply(p: QuilPermission, r: PromptResult) {
        onDecision(p, r)
        when (r) {
            PromptResult.ALLOW_ALWAYS -> { allowedNow += p.id; repo.setPermissionState(appId, p, PermState.ALLOW) }
            PromptResult.ALLOW_ONCE -> allowedNow += p.id
            PromptResult.DENY_ALWAYS -> { deniedNow += p.id; repo.setPermissionState(appId, p, PermState.DENY) }
            PromptResult.DENY_ONCE -> deniedNow += p.id
        }
    }
}
