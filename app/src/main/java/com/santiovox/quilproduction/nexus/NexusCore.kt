package com.santiovox.quilproduction.nexus

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** Um arquivo do chamador emprestado à ferramenta durante UMA chamada. */
interface GrantReader {
    val name: String
    val size: Long
    val mime: String
    fun read(offset: Long, length: Int): ByteArray

    /** Copia o conteúdo para um arquivo temporário em [dir] (para quem só lê de arquivo, como o Tesseract). */
    fun materialize(dir: File): File
    fun close()
}

/** Tabela de empréstimos de arquivo: o handle só existe durante a chamada que o criou e só vale para ela. */
class GrantTable {
    private class Entry(val callId: String, val reader: GrantReader)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val random = SecureRandom()

    fun grant(callId: String, reader: GrantReader): String {
        val b = ByteArray(10)
        random.nextBytes(b)
        val handle = "nxh_" + b.joinToString("") { "%02x".format(it) }
        entries[handle] = Entry(callId, reader)
        return handle
    }

    fun resolve(callId: String, handle: String): GrantReader? = entries[handle]?.takeIf { it.callId == callId }?.reader

    /** Fim da chamada (ou revogação): nenhum handle dela vale mais. */
    fun release(callId: String) {
        for ((h, e) in entries) if (e.callId == callId) {
            entries.remove(h)
            runCatching { e.reader.close() }
        }
    }

    fun count() = entries.size
}

/** Uma chamada em andamento. */
class RunningCall(
    val id: String,
    val consumer: AppRef,
    val provider: AppRef,
    val tool: ToolContract,
    /** Apps que já estão na corrente de chamadas (de quem começou até quem chamou), sem o provedor. */
    val chain: List<String>,
    val startedAt: Long,
    val timeoutMs: Long,
    val grants: GrantTable,
    val progress: (Double, String) -> Unit,
    val binding: String,
) {
    @Volatile
    var cancelled: NexusException? = null
        private set
    internal var job: Deferred<*>? = null

    /** Interrompe a chamada: o executor é encerrado e o resultado, mesmo que chegue, não é entregue. */
    fun cancel(code: String, message: String) {
        if (cancelled == null) cancelled = NexusException(code, message)
        job?.cancel(CancellationException(message))
    }

    fun throwIfCancelled() {
        cancelled?.let { throw it }
    }
}

interface ToolRunner {
    /** Executa a ferramenta no runtime dela e devolve o JSON de saída. Cancelamento da corrotina = encerrar o processo. */
    suspend fun run(call: RunningCall, tool: ToolEntry, input: JSONObject): Any?
}

class ChoiceRequest(
    val consumer: AppRef,
    val toolId: String,
    val candidates: List<ToolEntry>,
    /** first_use | multiple | contract_changed | provider_gone */
    val reason: String,
    val consumerOffline: Boolean,
    val previous: Binding?,
    val measured: Map<String, Measured>,
)

class Choice(val providerId: String, val remember: Boolean, val acceptNetwork: Boolean)

/** Pergunta ao usuário qual provedor usar. null = cancelou. */
interface ToolChooser {
    suspend fun choose(req: ChoiceRequest): Choice?
}

class NexusBudget(
    val maxPerConsumer: Int = 2,
    val maxPerProvider: Int = 3,
    val maxGlobal: Int = 6,
    val maxPerMinute: Int = 40,
    val maxDepth: Int = NexusLimits.MAX_DEPTH,
)

class SelectRequest(
    val caller: AppRef,
    val chain: List<String>,
    val callerOffline: Boolean,
    val callerSealed: Boolean,
    val toolId: String,
    val providerId: String?,
    /** Identifica a página aberta: "só desta vez" vale até ela fechar. */
    val sessionKey: Any?,
    /** Em `nexus.choose`, o usuário pode ser perguntado mesmo já havendo escolha guardada. */
    val forceAsk: Boolean = false,
)

class Selection(val entry: ToolEntry, val binding: String, val networkAccepted: Boolean, val remembered: Boolean)

class InvokeRequest(
    val select: SelectRequest,
    val input: JSONObject,
    val grants: Map<String, GrantReader>,
    val timeoutMs: Long?,
    val callId: String?,
    val progress: (Double, String) -> Unit,
)

class InvokeResult(val output: Any?, val provider: AppRef, val tool: ToolContract, val callId: String, val ms: Long, val binding: String)

/**
 * O broker do Nexus (V5 F02), sem nada de Android: escolhe o provedor COM o usuário, confere versão, esquema, autorização,
 * rede, orçamento e ciclos, empresta arquivos por chamada, aplica prazo e cancelamento e entrega o resultado só se a chamada
 * continuar autorizada até o fim. Nunca repete uma chamada nem troca de provedor sozinho.
 */
class NexusCore(
    private val catalog: () -> CatalogSnapshot,
    val store: NexusStore,
    private val runner: ToolRunner,
    val budget: NexusBudget = NexusBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val running = ConcurrentHashMap<String, RunningCall>()
    /** Quem pode chamar, segundo a última conferência de [enforce]. */
    @Volatile private var mayCall: (String) -> Boolean = { true }
    private val rate = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val random = SecureRandom()
    private val sessions = WeakHashMap<Any, MutableMap<String, SessionGrant>>()

    private class SessionGrant(val provider: String, val contract: String, val networkAccepted: Boolean)

    fun active(): List<RunningCall> = running.values.toList()
    fun activeCount() = running.size

    private fun newCallId(): String {
        val b = ByteArray(8)
        random.nextBytes(b)
        return "nxc_" + b.joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------ escolha do provedor

    suspend fun select(req: SelectRequest, chooser: ToolChooser): Selection {
        val snap = catalog()
        val offered = snap.providersOf(req.toolId)
        val all = offered.filter { it.app.id != req.caller.id }
        if (all.isEmpty()) {
            if (offered.isNotEmpty() && req.chain.isNotEmpty()) {
                // uma ferramenta que chama a do próprio app: recursão, recusada já na primeira volta
                val path = (req.chain + req.caller.id).map { nameOf(snap, it) } + req.caller.name
                throw NexusException("cycle", "Ciclo de chamadas: ${path.joinToString(" → ")}")
            }
            if (offered.isNotEmpty()) {
                throw NexusException("no_provider", "Só «${req.caller.name}» oferece «${req.toolId}»: um app não usa as próprias ferramentas pelo Nexus", JSONObject().put("tool", req.toolId))
            }
            throw NexusException("no_provider", "Nenhum app oferece a ferramenta «${req.toolId}»", JSONObject().put("tool", req.toolId))
        }
        var active = all.filter { it.active }
        if (req.providerId != null) {
            val named = all.filter { it.app.id == req.providerId }
            if (named.isEmpty()) throw NexusException("provider_not_found", "O app ${req.providerId} não oferece a ferramenta «${req.toolId}»")
            active = active.filter { it.app.id == req.providerId }
            if (active.isEmpty()) {
                val e = named.first()
                throw NexusException("provider_unavailable", "«${e.app.name}» não pode executar «${req.toolId}» agora: ${e.reason ?: e.status.id}", JSONObject().put("status", e.status.id))
            }
        }
        if (active.isEmpty()) {
            val why = all.joinToString("; ") { "«${it.app.name}»: ${it.reason ?: it.status.id}" }
            throw NexusException("provider_unavailable", "Nenhum provedor de «${req.toolId}» pode executar agora ($why)")
        }
        val cyclic = active.filter { it.app.id in req.chain }
        var candidates = active.filter { it.app.id !in req.chain }
        if (candidates.isEmpty()) {
            throw NexusException("cycle", "Ciclo de chamadas: ${(req.chain + req.caller.id).map { nameOf(snap, it) }.plus(cyclic.first().app.name).joinToString(" → ")}")
        }
        if (req.callerSealed && candidates.any { it.contract.network }) {
            // modo offline estrito: nada que use a rede recebe os dados do app, nem por escolha guardada de antes (o app pode ter sido
            // posto em modo estrito depois) nem por escolha da sessão; e o diálogo nem oferece o que o Quil já sabe que recusaria
            val local = candidates.filter { !it.contract.network }
            if (local.isEmpty()) {
                throw NexusException("network_blocked", "«${req.caller.name}» está no modo offline estrito: «${req.toolId}» só é oferecida por apps que usam a rede (${candidates.joinToString { it.app.name }}) e eles não podem receber os dados dele")
            }
            candidates = local
        }
        if (req.chain.size + 1 >= budget.maxDepth) {
            throw NexusException("depth_exceeded", "Chamadas encadeadas demais (o limite é ${budget.maxDepth} apps na corrente)")
        }
        val binding = store.state().binding(req.caller.id, req.toolId)
        val sessionGrant = req.sessionKey?.let { k -> synchronized(sessions) { sessions[k]?.get(req.toolId) } }
        if (!req.forceAsk) {
            fun usable(provider: String, contract: String, network: Boolean): ToolEntry? {
                val e = candidates.firstOrNull { it.app.id == provider && it.contract.hash == contract } ?: return null
                if (e.contract.network && req.callerOffline && !network) return null
                return e
            }
            if (binding != null && (req.providerId == null || req.providerId == binding.provider)) {
                usable(binding.provider, binding.contract, binding.networkAccepted)?.let { return Selection(it, "persistent", binding.networkAccepted, true) }
            }
            if (sessionGrant != null && (req.providerId == null || req.providerId == sessionGrant.provider)) {
                usable(sessionGrant.provider, sessionGrant.contract, sessionGrant.networkAccepted)?.let { return Selection(it, "session", sessionGrant.networkAccepted, false) }
            }
        }
        val reason = when {
            binding != null && active.none { it.app.id == binding.provider } -> "provider_gone"
            binding != null && candidates.any { it.app.id == binding.provider && it.contract.hash != binding.contract } -> "contract_changed"
            candidates.size > 1 -> "multiple"
            else -> "first_use"
        }
        val measured = candidates.associate { it.app.id to store.measured(it.app.id, it.contract.id) }
        val choice = chooser.choose(ChoiceRequest(req.caller, req.toolId, candidates, reason, req.callerOffline, binding, measured))
            ?: throw NexusException("not_chosen", "O usuário não escolheu um provedor para «${req.toolId}»")
        val picked = candidates.firstOrNull { it.app.id == choice.providerId }
            ?: throw NexusException("provider_not_found", "O provedor escolhido já não está disponível")
        if (picked.contract.network && req.callerSealed) {
            throw NexusException("network_blocked", "«${req.caller.name}» está no modo offline estrito: uma ferramenta que usa a rede (${picked.app.name}) não pode receber os dados dele")
        }
        if (picked.contract.network && req.callerOffline && !choice.acceptNetwork) {
            throw NexusException("network_blocked", "«${picked.app.name}» usa a rede e «${req.caller.name}» não: sem o seu aceite explícito os dados não saem do aparelho")
        }
        val kind: String
        if (choice.remember) {
            store.update { it.setBinding(Binding(req.caller.id, req.caller.name, req.toolId, picked.app.id, picked.app.name, picked.contract.hash, picked.contract.version, choice.acceptNetwork, clock())) }
            kind = "persistent"
        } else {
            req.sessionKey?.let { k -> synchronized(sessions) { sessions.getOrPut(k) { HashMap() }[req.toolId] = SessionGrant(picked.app.id, picked.contract.hash, choice.acceptNetwork) } }
            kind = "session"
        }
        return Selection(picked, kind, choice.acceptNetwork, choice.remember)
    }

    private fun nameOf(s: CatalogSnapshot, id: String) = s.provider(id)?.app?.name ?: id

    fun forgetSession(key: Any) {
        synchronized(sessions) { sessions.remove(key) }
    }

    // ------------------------------------------------------------------ chamada

    private fun limit(consumer: String) {
        val now = clock()
        val q = rate.getOrPut(consumer) { ArrayDeque() }
        synchronized(q) {
            while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst()
            if (q.size >= budget.maxPerMinute) throw NexusException("rate_limited", "Chamadas demais em um minuto (o limite é ${budget.maxPerMinute} por app)")
            q.addLast(now)
        }
    }

    private fun admit(consumer: String, provider: String) {
        val live = running.values
        if (live.size >= budget.maxGlobal) throw NexusException("busy", "O Quil já está executando ${live.size} ferramentas de outros apps")
        if (live.count { it.consumer.id == consumer } >= budget.maxPerConsumer) throw NexusException("busy", "Este app já tem ${budget.maxPerConsumer} chamadas do Nexus em andamento")
        if (live.count { it.provider.id == provider } >= budget.maxPerProvider) throw NexusException("busy", "O provedor já está atendendo ${budget.maxPerProvider} chamadas")
    }

    suspend fun invoke(req: InvokeRequest, chooser: ToolChooser): InvokeResult {
        val started = clock()
        val inputText = req.input.toString()
        if (inputText.length > NexusLimits.MAX_INPUT_BYTES) throw NexusException("too_large", "A entrada passa de ${NexusLimits.MAX_INPUT_BYTES / 1024 / 1024} MB")
        if (req.grants.size > NexusLimits.MAX_GRANTS) throw NexusException("grant_invalid", "No máximo ${NexusLimits.MAX_GRANTS} arquivos por chamada")
        limit(req.select.caller.id)
        val sel = select(req.select, chooser)
        val entry = sel.entry
        val tool = entry.contract
        // o catálogo pode ter mudado enquanto o usuário escolhia
        val fresh = catalog().entry(entry.app.id, tool.id)
        if (fresh == null || !fresh.active || fresh.contract.hash != tool.hash) {
            throw NexusException("provider_unavailable", "«${entry.app.name}» mudou ou saiu enquanto você escolhia: tente de novo")
        }
        val schemaProps = tool.inputSchema.optJSONObject("properties")
        for (name in req.grants.keys) {
            if (schemaProps?.optJSONObject(name)?.optString("type") != "string") {
                throw NexusException("grant_invalid", "A ferramenta «${tool.id}» não tem o campo de texto «$name» no inputSchema para receber o arquivo")
            }
        }
        val callId = req.callId ?: newCallId()
        val grants = GrantTable()
        var call: RunningCall? = null
        var failure: String? = null
        var out: Any? = null
        try {
            val prepared = JSONObject(inputText)
            for ((name, reader) in req.grants) prepared.put(name, grants.grant(callId, reader))
            NexusSchema.validate(tool.inputSchema, prepared).takeIf { it.isNotEmpty() }?.let {
                throw NexusException("bad_input", "A entrada não confere com o contrato de «${tool.id}»: ${it.joinToString("; ")}", JSONObject().put("errors", org.json.JSONArray(it)))
            }
            admit(req.select.caller.id, entry.app.id)
            val timeout = minOf(tool.timeoutMs, req.timeoutMs?.coerceAtLeast(NexusLimits.MIN_TIMEOUT_MS) ?: tool.timeoutMs)
            val rc = RunningCall(callId, req.select.caller, entry.app, tool, req.select.chain + req.select.caller.id, started, timeout, grants, req.progress, sel.binding)
            if (running.putIfAbsent(callId, rc) != null) throw NexusException("busy", "Já existe uma chamada com o id $callId")
            call = rc
            // o que caiu entre a conferência e o registro não estava na lista que [enforce] percorreu
            revocationOf(rc, catalog(), store.state(), mayCall)?.let { throw NexusException(it.first, it.second) }
            out = coroutineScope {
                // a falha do executor volta como valor: não cancela o escopo (só o cancelamento de verdade o faz)
                val d: Deferred<Result<Any?>> = async {
                    try { Result.success(runner.run(rc, entry, prepared)) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) }
                }
                rc.job = d
                if (rc.cancelled != null) d.cancel()
                try {
                    withTimeout(timeout) { d.await() }.getOrThrow()
                } catch (e: TimeoutCancellationException) {
                    d.cancel()
                    throw NexusException("timeout", "«${tool.id}» passou do prazo (${timeout} ms) e foi encerrada")
                } catch (e: CancellationException) {
                    // cancelada de fora (revogação, remoção, parar), ou é a corrotina de quem chamou que está sendo cancelada?
                    d.cancel()
                    rc.cancelled?.let { if (currentCoroutineContext().isActive) throw it }
                    throw e
                }
            }
            rc.throwIfCancelled() // resultado tardio de uma chamada revogada: descartado
            if (out == null || out == JSONObject.NULL) throw NexusException("bad_output", "«${tool.id}» não devolveu resultado")
            val outText = Canonical.text(out)
            if (outText.length > NexusLimits.MAX_OUTPUT_BYTES) throw NexusException("bad_output", "A saída de «${tool.id}» passa de ${NexusLimits.MAX_OUTPUT_BYTES / 1024 / 1024} MB")
            NexusSchema.validate(tool.outputSchema, out).takeIf { it.isNotEmpty() }?.let {
                throw NexusException("bad_output", "«${entry.app.name}» devolveu algo fora do contrato de «${tool.id}»: ${it.joinToString("; ")}")
            }
            return InvokeResult(out, entry.app, tool, callId, clock() - started, sel.binding)
        } catch (e: NexusException) {
            failure = e.code
            throw e
        } catch (e: CancellationException) {
            failure = call?.cancelled?.code ?: "cancelled"
            throw e
        } catch (e: Throwable) {
            failure = "internal"
            throw e
        } finally {
            grants.release(callId)
            call?.let { running.remove(callId, it) }
            record(req, entry.app, tool, callId, started, failure, inputText.length.toLong(), if (failure == null) Canonical.text(out).length.toLong() else 0L)
        }
    }

    private fun record(req: InvokeRequest, provider: AppRef, tool: ToolContract, callId: String, started: Long, failure: String?, inBytes: Long, outBytes: Long) {
        store.addHistory(
            HistoryEntry(callId, started, req.select.caller.id, req.select.caller.name.take(80), provider.id, provider.name.take(80), tool.id, tool.version, failure == null, failure ?: "ok", clock() - started, inBytes, outBytes),
        )
    }

    // ------------------------------------------------------------------ cancelamento e revogação

    /** O próprio chamador cancela a sua chamada. */
    fun cancel(callId: String, consumerId: String): Boolean {
        val c = running[callId] ?: return false
        if (c.consumer.id != consumerId) return false
        c.cancel("cancelled", "Chamada cancelada por «${c.consumer.name}»")
        return true
    }

    /** Cancela tudo o que casar (o usuário revogou, o app saiu...). Devolve quantas. */
    fun cancelWhere(code: String, message: (RunningCall) -> String, match: (RunningCall) -> Boolean): Int {
        var n = 0
        for (c in running.values.toList()) if (match(c)) { c.cancel(code, message(c)); n++ }
        return n
    }

    /**
     * Confere cada chamada em andamento com o catálogo e o estado de agora e interrompe a que deixou de ser autorizada:
     * provedor removido, desligado, sem permissão, com contrato novo; escolha do usuário desfeita; chamador sem a permissão.
     */
    fun enforce(snapshot: CatalogSnapshot, state: NexusState, callerAllowed: (String) -> Boolean): Int {
        var n = 0
        mayCall = callerAllowed
        for (c in running.values.toList()) {
            val reason = revocationOf(c, snapshot, state, callerAllowed) ?: continue
            c.cancel(reason.first, reason.second)
            n++
        }
        return n
    }

    private fun revocationOf(c: RunningCall, s: CatalogSnapshot, state: NexusState, callerAllowed: (String) -> Boolean): Pair<String, String>? {
        val e = s.entry(c.provider.id, c.tool.id)
        val p = s.provider(c.provider.id)
        return when {
            !callerAllowed(c.consumer.id) -> "revoked" to "A permissão nexus de «${c.consumer.name}» foi revogada durante a chamada"
            p == null -> "provider_gone" to "«${c.provider.name}» foi removido durante a chamada"
            e == null -> "provider_gone" to "«${c.provider.name}» não oferece mais «${c.tool.id}»"
            e.status == ToolStatus.DISABLED -> "revoked" to "A ferramenta «${c.tool.id}» de «${c.provider.name}» foi desligada durante a chamada"
            e.status == ToolStatus.BLOCKED -> "revoked" to "«${c.provider.name}» perdeu uma permissão de «${c.tool.id}» durante a chamada: ${e.reason}"
            e.status == ToolStatus.INVALID -> "provider_unavailable" to "«${c.tool.id}» deixou de ser válida durante a chamada: ${e.reason}"
            e.contract.hash != c.tool.hash -> "contract_changed" to "O contrato de «${c.tool.id}» mudou durante a chamada"
            c.binding == "persistent" && state.binding(c.consumer.id, c.tool.id)?.provider != c.provider.id -> "revoked" to "O usuário desfez a escolha de «${c.provider.name}» para «${c.tool.id}» durante a chamada"
            else -> null
        }
    }
}
