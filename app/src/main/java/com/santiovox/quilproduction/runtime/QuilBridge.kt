package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

class BridgeException(val code: String, message: String, val permission: String? = null) : Exception(message)

/** Serviços compartilhados pelas chamadas da ponte (um conjunto por WebView). */
class BridgeServices(
    val context: Context,
    val host: RunnerHost,
    val http: NativeHttp,
    val notifier: Notifier,
    val keeper: BackgroundKeeper,
    val repo: com.santiovox.quilproduction.data.AppRepository,
    /** Registro de atividade por app (Detalhes > Atividade). */
    val audit: AuditLog,
    /** Eventos para o depurador de apps. */
    val debug: DebugRecorder,
    /** Central Feedback e Erros (persistente). */
    val diagnostics: Diagnostics? = null,
)

class BridgeContext(
    val app: AppEntity,
    val services: BridgeServices,
    val files: FileSession,
    val gate: PermissionGate,
    val streams: StreamHub,
    val scope: CoroutineScope,
    /** Nomes de todos os métodos disponíveis (app.info devolve isto: o app e a LLM descobrem o que existe). */
    val methodNames: List<String> = emptyList(),
    /** V5: blocos binários que vieram junto da chamada (quadro ArrayBuffer); os parâmetros os citam como {"$bin": i}. */
    val attachments: List<ByteArray> = emptyList(),
    /** A resposta pode voltar como quadro binário (o WebView entende ArrayBuffer e o SDK pediu). */
    val binaryReply: Boolean = false,
) {
    /** Blocos binários da resposta, na ordem dos {"$bin": i} do resultado. */
    val replyBlobs = ArrayList<ByteArray>()

    /** Anota no registro de atividade deste app. NUNCA passe conteúdo sensível (o registro corta e mascara, por garantia). */
    fun audit(type: String, detail: String = "") = services.audit.log(app.id, type, detail)

    /** Bytes de um parâmetro: base64 (texto) ou {"$bin": i} (bloco do quadro binário). */
    fun bytes(value: Any?): ByteArray = BinaryFrame.resolve(value, attachments)

    /** Bytes para o resultado: bloco binário quando a resposta for um quadro, base64 quando não. */
    fun blob(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Any {
        if (!binaryReply) return android.util.Base64.encodeToString(data, offset, length, android.util.Base64.NO_WRAP)
        replyBlobs.add(if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length))
        return JSONObject().put(BinaryFrame.REF, replyBlobs.size - 1)
    }
}

/**
 * Um método do SDK. Se [permission] não for nulo, o dispatcher exige a decisão do usuário (permitida, ou pergunta ao
 * usar). Métodos que dependem do DESTINO (rede) ou do caminho (arquivos) chamam a porta [PermissionGate] eles
 * mesmos, depois de saber o que será acessado.
 */
class BridgeMethod(
    val permission: QuilPermission? = null,
    val handler: suspend (BridgeContext, JSONObject) -> JSONObject,
)

/**
 * Ponte `window.Quil` <-> Kotlin, via addWebMessageListener (NÃO addJavascriptInterface).
 *
 * Regras que não podem quebrar:
 *  1. O app de quem chama é o app DESTE WebView ([appId]); o JavaScript nunca informa quem ele é.
 *  2. A permissão é decidida AQUI, no Kotlin, a cada chamada (permitida / negada / pergunta ao usuário).
 *  3. A origem de cada mensagem é conferida de novo (além do allowedOriginRules do WebView).
 *  4. Handles e streams pertencem a este WebView; ao fechar o app (ou recarregar a página) tudo é fechado.
 */
class QuilBridge(
    private val appId: String,
    appName: String,
    private val registry: AppRegistry,
    private val services: BridgeServices,
    val gate: PermissionGate,
    private val methods: Map<String, BridgeMethod> = BridgeMethods.build(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** Permissão revogada com o app aberto (a tela recarrega a página se a permissão valia para a própria página). */
    private val onRevoked: (QuilPermission) -> Unit = {},
) : WebViewCompat.WebMessageListener {

    /** Para onde vai uma resposta: o quadro da página que chamou. */
    interface Reply { fun text(s: String); fun bytes(b: ByteArray); val binary: Boolean }

    // Só chamado com binary, que exige WEB_MESSAGE_ARRAY_BUFFER (binarySupported).
    @SuppressLint("RequiresFeature")
    private class WebViewReply(private val proxy: JavaScriptReplyProxy) : Reply {
        override val binary get() = binarySupported
        override fun text(s: String) = proxy.postMessage(s)
        override fun bytes(b: ByteArray) = proxy.postMessage(b)
    }

    private val files = FileSession(services.context, appName)
    private val main = Handler(Looper.getMainLooper())
    private val methodNames = methods.keys.sorted()

    @Volatile
    private var proxy: Reply? = null
    private val streams = StreamHub(::postEvent, binarySink = ::postBytes)
    /** Bytes de eventos esperando a vez na thread principal (ver [postBytes]). */
    private val queued = java.util.concurrent.atomic.AtomicLong()
    private val warned = HashSet<String>()
    private var inFlight = 0
    /** Bytes de quadros binários em chamadas ainda em andamento (só na thread principal). */
    private var inFlightBytes = 0L
    /** Chamadas em andamento e o que cada uma usou (só na thread principal): revogar cancela as que usaram. */
    private class Running(val id: Long, val replyProxy: Reply, val usage: CallPermissions)

    private val running = LinkedHashMap<kotlinx.coroutines.Job, Running>()

    init {
        OpenApps.enter(services.context, appId)
        scope.launch { watchRevocations() }
    }

    /**
     * Revogação efetiva: se o usuário muda a decisão com o app aberto (Detalhes ou diálogo), as respostas temporárias são
     * esquecidas e tudo o que estava aberto por causa daquela permissão é fechado na hora.
     */
    private suspend fun watchRevocations() {
        var last: Map<QuilPermission, PermState>? = null
        services.repo.observe(appId).collect { app ->
            if (app == null) return@collect
            registry.refresh(app) // antes de qualquer decisão: a porta, os cabeçalhos da página e o recarregamento leem do registro
            val now = QuilPermission.entries.associateWith { app.stateOf(it) }
            val before = last
            last = now
            if (before == null) return@collect
            for ((p, state) in now) {
                val old = before.getValue(p)
                if (old == state) continue
                gate.forgetTemporary(p)
                services.audit.log(appId, "permission", "${p.id}: ${old.name.lowercase()} → ${state.name.lowercase()}")
                if (isRevocation(old, state)) revoke(p)
            }
        }
    }

    // Efeitos que não dependem do app aberto (Termux, segundo plano, agendamentos) são do [Revocation.applyOffline].
    private fun revoke(p: QuilPermission) {
        // Chamadas em andamento que usaram a permissão são interrompidas: o resultado não chega ao app.
        val interrupted = running.filter { p in it.value.usage.used && it.value.usage.revoked == null }.keys.toList()
        interrupted.forEach { job ->
            val call = running[job] ?: return@forEach
            call.usage.revoked = p
            // A recusa chega na hora: o app não espera a operação (que pode estar presa na rede) terminar.
            reply(call.replyProxy, revokedResponse(call.id, p))
            job.cancel(CancellationException("revogada: ${p.id}"))
        }
        // Fechar pode bloquear (soquete com escrita pendente): fora da thread principal.
        scope.launch(Dispatchers.IO) {
            val closed = streams.closeByPermission(p)
            val handles = files.closeByPermission(p)
            if (closed + handles + interrupted.size > 0) {
                services.audit.log(appId, "revoked", "${p.id}: $closed canal(is), $handles arquivo(s), ${interrupted.size} chamada(s)")
            }
        }
        onRevoked(p)
    }

    // O listener só existe se WebViewFactory já confirmou WEB_MESSAGE_LISTENER (unsupportedReason()).
    @SuppressLint("RequiresFeature")
    override fun onPostMessage(
        view: WebView,
        message: WebMessageCompat,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (!VirtualHost.isAppOrigin(appId, sourceOrigin)) return
        when (message.type) {
            WebMessageCompat.TYPE_STRING -> receive(message.data ?: return, null, isMainFrame, WebViewReply(replyProxy))
            // o WebView já entrega o array inteiro; OutOfMemoryError aqui também é recusa, não queda do Quil
            WebMessageCompat.TYPE_ARRAY_BUFFER -> receive(null, try { message.arrayBuffer } catch (_: Throwable) { return }, isMainFrame, WebViewReply(replyProxy))
        }
    }

    /** Uma mensagem de uma página DESTE app (quem chama já conferiu a origem). Na thread principal. */
    fun receive(text: String?, bytes: ByteArray?, isMainFrame: Boolean, replyProxy: Reply) {
        val req: JSONObject
        var attachments: List<ByteArray> = emptyList()
        var frameBytes = 0L
        when {
            text != null -> {
                if (text.length > MAX_MESSAGE_CHARS || !JsonDepth.ok(text)) return
                // Throwable: um JSON patológico não pode derrubar o processo principal (todos os apps)
                req = try { JSONObject(text) } catch (_: Throwable) { return }
            }
            // V5: quadro binário (dados grandes sem base64). Só existe se o motor troca ArrayBuffer com a ponte.
            bytes != null -> {
                if (bytes.size > BinaryFrame.MAX_FRAME_BYTES || inFlightBytes + bytes.size > MAX_IN_FLIGHT_BYTES) {
                    val id = BinaryFrame.peekId(bytes)
                    if (id >= 0) reply(replyProxy, errorResponse(id, "too_large", "Dados demais em andamento nesta página"))
                    return
                }
                val frame = try { BinaryFrame.decode(bytes) } catch (_: Throwable) { return }
                req = frame.header
                attachments = frame.blocks
                frameBytes = bytes.size.toLong()
            }
            else -> return
        }
        if (isMainFrame) {
            if (turns.spoke(req.optString("g", "").take(40))) streams.closeAll()
            proxy = replyProxy // eventos (WebSocket, servidor, sensores) voltam pelo quadro principal
        }

        val id = req.optLong("id", -1L)
        if (id < 0) return
        val name = req.optString("m", "")
        val params = req.optJSONObject("p") ?: JSONObject()
        val binaryReply = req.optBoolean("rb", false) && replyProxy.binary

        if (inFlight >= MAX_IN_FLIGHT) {
            reply(replyProxy, errorResponse(id, "busy", "Chamadas simultâneas demais"))
            return
        }
        inFlight++
        inFlightBytes += frameBytes
        val started = System.currentTimeMillis()
        val usage = CallPermissions()
        // LAZY: entra em [running] antes de começar, mesmo se terminar sem suspender.
        val job = scope.launch(usage, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var internal: Exception? = null
            var blobs: List<ByteArray> = emptyList()
            val response = try {
                val app = registry.get(appId) ?: throw BridgeException("app_not_found", "App não encontrado")
                val method = methods[name] ?: throw BridgeException("unknown_method", "Método desconhecido: $name")
                method.permission?.let { requirePermission(app, it) }
                val ctx = BridgeContext(app, services, files, gate, streams, scope, methodNames, attachments, binaryReply)
                val result = method.handler(ctx, params)
                blobs = ctx.replyBlobs
                JSONObject().put("id", id).put("ok", true).put("result", result)
            } catch (e: CancellationException) {
                throw e // revogação: a recusa já foi enviada por revoke()
            } catch (e: BridgeException) {
                if (e.code == "permission_denied" || e.code == "network_blocked") services.audit.log(appId, "denied", "$name: ${e.permission ?: e.code}")
                errorResponse(id, e.code, e.message ?: "", e.permission)
            } catch (e: NetException) {
                errorResponse(id, e.code, e.message ?: "")
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) android.util.Log.w("QuilBridge", "falha em $name", e)
                services.audit.log(appId, "error", "$name: ${e.javaClass.simpleName}")
                val net = netFailure(e) // módulo que não tratou a queda da rede: o app precisa saber que pode tentar de novo
                if (net == null) internal = e
                errorResponse(id, net?.code ?: "internal", net?.message ?: "Erro interno")
            }
            // Revogada enquanto executava: o resultado não é entregue, mesmo que o método tenha engolido o cancelamento.
            val revoked = usage.revoked
            val ms = System.currentTimeMillis() - started
            val error = (revoked?.let { revokedResponse(id, it) } ?: response).optJSONObject("error")
            if (error == null) services.debug.add(appId, "call", "info", "$name ok $ms ms")
            else services.debug.add(appId, "call", "error", "$name falhou ($ms ms): ${error.optString("code")} ${error.optString("message")}")
            // Falhas de chamadas do SDK vão para a central Feedback e Erros (as da própria central não, para não entrar em laço)
            if (error != null && revoked == null && name.substringBefore('.') !in DIAGNOSTIC_NAMESPACES && error.optString("code") != "cancelled") {
                services.diagnostics?.record(
                    registry.get(appId), if (internal != null) "ERROR" else "WARNING", "sdk", "sdk",
                    "Quil.$name: ${error.optString("message")}", code = error.optString("code"), stack = internal?.stackTraceToString(),
                )
            }
            if (revoked == null) {
                if (blobs.isNotEmpty() && response.optBoolean("ok")) replyBinary(replyProxy, response, blobs) else reply(replyProxy, response)
            }
        }
        running[job] = Running(id, replyProxy, usage)
        job.invokeOnCompletion {
            main.post {
                running.remove(job)
                inFlight--
                inFlightBytes -= frameBytes
            }
        }
        job.start()
    }

    /** Barra a chamada se o usuário negou; pergunta se ainda não decidiu. */
    private suspend fun requirePermission(app: AppEntity, p: QuilPermission) {
        val before = gate.peek(p)
        if (gate.check(p)) return
        // Negado por decisão antiga (sem diálogo agora): avisa uma vez, para o usuário saber por que nada acontece.
        if (before == PermState.DENY && warned.add(p.id)) {
            services.host.notifyBlocked(
                "«${app.name}» tentou usar ${p.title}, mas você negou. Mude em Detalhes do app, no Quil.",
            )
        }
        throw BridgeException("permission_denied", "Permissão '${p.id}' negada", p.id)
    }

    private val turns = PageTurns()

    /** Página nova (recarregou/navegou): tudo o que a página ANTERIOR deixou aberto é fechado; o que a nova já abriu fica. */
    fun onNewPage() {
        if (turns.started()) streams.closeAll()
    }

    /** Chamado quando o WebView é destruído: cancela o que está em andamento e fecha tudo. */
    @Volatile private var closed = false
    fun close() {
        if (!closed) { closed = true; OpenApps.leave(appId) }
        scope.cancel()
        streams.closeAll()
        files.close()
        // Outra sessão deste app pode estar rodando sem tela (ex.: fechar a janela flutuante não a encerra).
        val app = services.context.applicationContext as? com.santiovox.quilproduction.QuilApp
        // O OverlayController solta a parte dele quando o último elemento sai: aqui a ilha com `persist` perderia a proteção do Android.
        if (app?.container?.retained?.isDetached(appId) != true) services.keeper.releaseApp(appId, keepOverlay = true)
    }

    // ---------------------------------------------------------------- respostas e eventos

    private fun reply(proxy: Reply, json: JSONObject) {
        try {
            proxy.text(json.toString())
        } catch (_: Exception) {
            // WebView já destruído: ninguém para receber a resposta.
        }
    }

    private fun replyBinary(proxy: Reply, json: JSONObject, blobs: List<ByteArray>) {
        try {
            proxy.bytes(BinaryFrame.encode(json, blobs))
        } catch (_: Exception) {
            // WebView já destruído
        }
    }

    private fun postEvent(json: JSONObject) {
        val text = json.toString()
        synchronized(batchLock) { lastBatch = null } // o que vier depois deste evento não pode passar na frente dele
        main.post {
            try {
                proxy?.text(text)
            } catch (_: Exception) {
                // sem quadro para receber
            }
        }
    }

    /** Evento com bytes, na mesma fila dos de texto (a ordem se mantém). Quem produz mais rápido do que a tela entrega espera aqui, em vez de encher a memória. */
    private fun postBytes(json: JSONObject, bytes: ByteArray, joins: Boolean): Boolean {
        if (proxy?.binary != true) return false
        if (Looper.myLooper() != Looper.getMainLooper()) { var waits = 0; while (queued.get() > MAX_QUEUED_BYTES && !closed && waits++ < 2_500) Thread.sleep(2) }
        val batch = Batch(json, if (joins) json.toString() else null)
        synchronized(batchLock) {
            queued.addAndGet(bytes.size.toLong())
            // a thread principal pode levar dezenas de milissegundos entre um desenho e outro: o que se acumula ali vai numa entrega só, e não numa espera por pedaço
            lastBatch?.let { if (it.key != null && it.key == batch.key && it.size + bytes.size <= MAX_BATCH_BYTES) { it.add(bytes); return true } }
            batch.add(bytes); lastBatch = batch
        }
        main.post {
            synchronized(batchLock) { if (lastBatch === batch) lastBatch = null }
            queued.addAndGet(-batch.size.toLong())
            try { proxy?.bytes(BinaryFrame.encode(batch.event, listOf(batch.joined()))) } catch (_: Exception) { /* sem quadro para receber */ }
        }
        return true
    }

    /** Pedaços seguidos da mesma corrente que ainda esperam a thread principal. Depois de sair de [lastBatch] ninguém mais mexe nele. */
    private class Batch(val event: JSONObject, val key: String?) {
        private val parts = ArrayList<ByteArray>(); var size = 0; private set
        fun add(b: ByteArray) { parts += b; size += b.size }
        fun joined(): ByteArray = parts.singleOrNull() ?: ByteArray(size).also { out -> var at = 0; for (p in parts) { p.copyInto(out, at); at += p.size } }
    }
    private val batchLock = Any()
    private var lastBatch: Batch? = null

    private fun revokedResponse(id: Long, p: QuilPermission) =
        errorResponse(id, "permission_denied", "Permissão '${p.id}' revogada durante a chamada", p.id)

    private fun errorResponse(id: Long, code: String, message: String, permission: String? = null) =
        JSONObject().put("id", id).put("ok", false).put(
            "error",
            JSONObject().put("code", code).put("message", message).apply { permission?.let { put("permission", it) } },
        )

    companion object {
        /** O WebView troca ArrayBuffer com a ponte (Chromium recente); sem isso tudo segue em base64. */
        val binarySupported: Boolean by lazy {
            runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER) }.getOrDefault(false)
        }
        private const val MAX_MESSAGE_CHARS = 4_000_000
        /** Teto de bytes binários presos em chamadas de uma página (64 chamadas × 160 MB derrubariam o processo). */
        private const val MAX_IN_FLIGHT_BYTES = 384L * 1024 * 1024
        private const val MAX_IN_FLIGHT = 64
        private const val MAX_QUEUED_BYTES = 8L * 1024 * 1024
        private const val MAX_BATCH_BYTES = 2 * 1024 * 1024
        private val DIAGNOSTIC_NAMESPACES = setOf("feedback", "errors", "logs", "diagnostics")
    }
}
