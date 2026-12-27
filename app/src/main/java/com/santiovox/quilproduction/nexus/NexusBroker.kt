package com.santiovox.quilproduction.nexus

import android.content.Context
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeContext
import com.santiovox.quilproduction.runtime.BridgeServices
import com.santiovox.quilproduction.runtime.PermissionGate
import com.santiovox.quilproduction.runtime.NetSeal
import com.santiovox.quilproduction.runtime.RunnerHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * O broker do Nexus de UM processo do Quil (o principal ou o `:selado`): liga o [NexusCore] ao Android.
 *
 * O catálogo NÃO vem de eventos em memória (cada processo teria o seu): é calculado dos apps no banco (o Room avisa os dois
 * processos) e dos arquivos do pacote, e as escolhas do usuário ficam em arquivos ([NexusStore]). Por isso a revogação é uma
 * REAVALIAÇÃO: a cada mudança, e a cada 700 ms enquanto uma chamada roda, o catálogo é refeito e cada chamada em andamento é
 * conferida de novo ([NexusCore.enforce]); a que deixou de ser autorizada é interrompida e o resultado dela, descartado.
 */
class NexusBroker(
    private val context: Context,
    private val repo: AppRepository,
    registry: AppRegistry,
    private val scope: CoroutineScope,
    servicesFor: (RunnerHost) -> BridgeServices,
    dir: File = File(context.filesDir, "nexus"),
) : NestedHost {
    val loader = NexusLoader { repo.wwwDir(it) }
    val store = NexusStore(dir)
    private val runner = AndroidToolRunner(context, repo, registry, loader, servicesFor).also { it.nested = this }
    val core = NexusCore({ current }, store, runner)

    @Volatile
    private var current: CatalogSnapshot = CatalogSnapshot.EMPTY

    /** Os apps com que [current] foi feito. Só muda junto com ele: é por ela que se sabe se o catálogo está em dia. */
    @Volatile
    private var apps: List<AppEntity>? = null
    private val turn = Mutex()

    @Volatile
    private var started = false
    private var hasPrevious = false

    @Volatile
    private var lastStamp = ""
    private val startLock = Mutex()
    private val flow = MutableStateFlow(CatalogSnapshot.EMPTY)
    private val listeners = CopyOnWriteArrayList<(CatalogSnapshot, List<CatalogChange>) -> Unit>()
    private val random = SecureRandom()

    private class Root(val chooser: ToolChooser, val sessionKey: Any?)

    private val roots = ConcurrentHashMap<String, Root>()
    private val childrenOf = ConcurrentHashMap<String, MutableSet<String>>()

    /** O catálogo de agora (para as telas). Só tem conteúdo depois de [ensureStarted]. */
    val catalog: StateFlow<CatalogSnapshot> get() = flow

    fun snapshot(): CatalogSnapshot = current

    fun newCallId(): String {
        val b = ByteArray(8)
        random.nextBytes(b)
        return "nxc_" + b.joinToString("") { "%02x".format(it) }
    }

    /** Avisa a cada mudança do catálogo (instalação, atualização, revogação, desligamento, remoção) com a lista do que mudou. */
    fun addListener(l: (CatalogSnapshot, List<CatalogChange>) -> Unit): Closeable {
        listeners += l
        return Closeable { listeners -= l }
    }

    suspend fun ensureStarted() {
        if (started) return
        startLock.withLock {
            if (started) return
            sync()
            started = true
            scope.launch(Dispatchers.Default) { repo.observeAll().collect { runCatching { sync() } } }
        }
    }

    /**
     * Garante o catálogo em dia: o que está no banco AGORA (o aviso do Room chega um instante depois da gravação, e uma chamada logo
     * após instalar, remover ou revogar não pode decidir com a foto velha) e o que outro processo gravou em escolhas e desligados.
     */
    suspend fun refresh() {
        ensureStarted()
        sync()
    }

    /** Um por vez, sempre com o que o banco diz depois de chegar a vez: quem volta daqui tem o catálogo pronto, mesmo que outro o estivesse refazendo. */
    private suspend fun sync() = turn.withLock {
        val latest = withContext(Dispatchers.IO) { repo.observeAll().first() }
        if (latest != apps || store.stateStamp() != lastStamp) withContext(Dispatchers.Default) { recompute(latest) }
    }

    @Synchronized
    private fun recompute(list: List<AppEntity>) {
        val stamp = store.stateStamp()
        val st = store.state()
        val snap = NexusCatalogBuilder.build(list, loader, st, System.currentTimeMillis(), runner::unavailable)
        val old = current
        if (!hasPrevious || old.hash != snap.hash) {
            val changes = if (hasPrevious) NexusCatalogBuilder.diff(old, snap) else emptyList()
            hasPrevious = true
            current = snap
            flow.value = snap
            for (l in listeners) runCatching { l(snap, changes) }
        }
        lastStamp = stamp
        apps = list
        core.enforce(current, st) { id -> list.firstOrNull { it.id == id }?.stateOf(QuilPermission.NEXUS) != PermState.DENY }
    }

    fun offlineOf(gate: PermissionGate): Boolean =
        gate.peek(QuilPermission.NETWORK_INTERNET) != PermState.ALLOW && gate.peek(QuilPermission.NETWORK_LOCAL) != PermState.ALLOW

    fun sealed(): Boolean = NetSeal.sealed

    // ------------------------------------------------------------------ chamadas

    suspend fun invoke(req: InvokeRequest, chooser: ToolChooser): InvokeResult {
        refresh()
        val id = req.callId ?: throw IllegalArgumentException("callId obrigatório")
        roots[id] = Root(chooser, req.select.sessionKey)
        val watcher = scope.launch(Dispatchers.Default) {
            while (true) {
                delay(WATCH_MS)
                runCatching { if (store.stateStamp() != lastStamp) sync() }
            }
        }
        try {
            return core.invoke(req, chooser)
        } finally {
            watcher.cancel()
            roots.remove(id)
            endNestedOf(id)
        }
    }

    /**
     * O app foi removido: as chamadas dele (como chamador ou como provedor) terminam com erro claro e as escolhas somem. O catálogo se
     * atualiza sozinho (o app saiu do banco), sem reiniciar nada.
     */
    fun forgetApp(appId: String) {
        core.cancelWhere("provider_gone", { c -> "«${if (c.provider.id == appId) c.provider.name else c.consumer.name}» foi removido durante a chamada" }) { it.provider.id == appId || it.consumer.id == appId }
        loader.forget(appId)
        store.forgetApp(appId)
    }

    suspend fun select(req: SelectRequest, chooser: ToolChooser): Selection {
        refresh()
        return core.select(req, chooser)
    }

    override suspend fun invokeNested(parent: RunningCall, caller: BridgeContext, params: JSONObject): JSONObject {
        val root = roots[parent.id] ?: throw NexusException("cancelled", "A chamada que iniciou esta já terminou")
        if (caller.gate.saved(QuilPermission.NEXUS) != PermState.ALLOW) {
            throw NexusException("permission_denied", "«${parent.provider.name}» não tem a permissão nexus em Permitir: uma ferramenta não chama outra sem ela")
        }
        val toolId = params.optString("tool", "")
        if (toolId.isEmpty()) throw NexusException("bad_args", "Informe tool")
        val input = params.optJSONObject("input") ?: JSONObject()
        val grants = LinkedHashMap<String, GrantReader>()
        params.optJSONObject("files")?.let { f ->
            for (k in f.keys()) grants[k] = parent.grants.resolve(parent.id, f.optString(k)) ?: throw NexusException("grant_invalid", "O arquivo de «$k» não foi emprestado a esta ferramenta")
        }
        val childId = newCallId()
        roots[childId] = root
        childrenOf.getOrPut(parent.id) { Collections.newSetFromMap(ConcurrentHashMap()) } += childId
        val req = InvokeRequest(
            SelectRequest(parent.provider, parent.chain, offlineOf(caller.gate), sealed(), toolId, params.optString("provider", "").ifEmpty { null }, root.sessionKey),
            input, grants, if (params.has("timeoutMs") && !params.isNull("timeoutMs")) params.optLong("timeoutMs") else null, childId, { _, _ -> },
        )
        try {
            return resultJson(core.invoke(req, root.chooser), childId)
        } finally {
            roots.remove(childId)
            childrenOf[parent.id]?.remove(childId)
        }
    }

    override fun endNested(parent: RunningCall) = endNestedOf(parent.id)

    private fun endNestedOf(parentId: String) {
        val ids = childrenOf.remove(parentId) ?: return
        core.cancelWhere("cancelled", { "A chamada que iniciou esta terminou" }) { it.id in ids }
    }

    fun resultJson(r: InvokeResult, callId: String): JSONObject = JSONObject()
        .put("output", r.output ?: JSONObject.NULL)
        .put("callId", callId)
        .put("provider", r.provider.toJson())
        .put("tool", JSONObject().put("id", r.tool.id).put("version", r.tool.version).put("title", r.tool.title))
        .put("ms", r.ms)
        .put("binding", r.binding)

    companion object {
        private const val WATCH_MS = 700L
    }
}
