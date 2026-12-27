package com.santiovox.quilproduction.nexus

import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeContext
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.BridgeMethod
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * `Quil.nexus` (V5 F01/F02): um app executa a ferramenta que OUTRO app declarou em `quil.exports.json`, com o usuário escolhendo
 * quem atende. A identidade do chamador vem do Kotlin; o provedor roda com a identidade e as permissões dele, sem tela; o
 * chamador só recebe o resultado, nunca os arquivos nem as permissões do provedor.
 */
object NexusModule {
    private val CALL_ID = Regex("[A-Za-z0-9_-]{6,40}")
    private val random = SecureRandom()

    private fun broker(ctx: BridgeContext): NexusBroker = (ctx.services.context.applicationContext as QuilApp).container.nexus

    private fun me(ctx: BridgeContext) = NexusCatalogBuilder.ref(ctx.app)

    private fun chooser(ctx: BridgeContext) = object : ToolChooser {
        override suspend fun choose(req: ChoiceRequest): Choice? = ctx.services.host.chooseTool(req)
    }

    private fun fail(e: NexusException): Nothing = throw BridgeException(e.code, e.message ?: e.code)

    private fun toolArg(p: JSONObject): String {
        val t = p.optString("tool", "")
        if (t.isEmpty() || t.length > 80) throw BridgeException("bad_args", "Informe tool (o id da ferramenta, ex.: \"imagem.ocr\")")
        return t
    }

    private fun providerArg(p: JSONObject): String? = p.optString("provider", "").ifEmpty { null }

    private fun selectRequest(ctx: BridgeContext, b: NexusBroker, toolId: String, provider: String?, forceAsk: Boolean) =
        SelectRequest(me(ctx), emptyList(), b.offlineOf(ctx.gate), b.sealed(), toolId, provider, ctx.streams, forceAsk)

    fun register(m: MutableMap<String, BridgeMethod>) {
        // O que ESTE app oferece: o mesmo que o Quil leu do pacote (para o autor conferir o contrato rodando).
        m["nexus.exports"] = BridgeMethod { ctx, _ ->
            val b = broker(ctx)
            b.refresh()
            val provider = b.snapshot().provider(ctx.app.id)
            JSONObject()
                .put("declares", provider?.declares ?: false)
                .put("enabled", provider?.appEnabled ?: true)
                .put("tools", JSONArray((provider?.tools ?: emptyList()).map { it.toJson(withSchemas = true) }))
                .put("problems", JSONArray(provider?.problems ?: emptyList<String>()))
                .put("revision", b.snapshot().revision)
        }

        m["nexus.list"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val b = broker(ctx)
            b.refresh()
            val snap = b.snapshot()
            val only = p.optString("tool", "")
            val withSchemas = p.optBoolean("schemas", false)
            val st = b.store.state()
            val tools = snap.tools.filter { it.app.id != ctx.app.id && (only.isEmpty() || it.contract.id == only) && (!p.optBoolean("onlyReady", false) || it.active) }
            JSONObject().put("revision", snap.revision).put("generatedAt", snap.generatedAt)
                .put("tools", JSONArray(tools.map { it.toJson(withSchemas).put("chosen", st.binding(ctx.app.id, it.contract.id)?.provider == it.app.id) }))
        }

        m["nexus.inspect"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val b = broker(ctx)
            b.refresh()
            val toolId = toolArg(p)
            val wanted = providerArg(p)
            val entries = b.snapshot().providersOf(toolId).filter { it.app.id != ctx.app.id && (wanted == null || it.app.id == wanted) }
            val bound = b.store.state().binding(ctx.app.id, toolId)
            JSONObject().put("tool", toolId)
                .put("providers", JSONArray(entries.map { it.toJson(withSchemas = true).put("measured", b.store.measured(it.app.id, toolId).toJson()).put("chosen", bound?.provider == it.app.id) }))
                .put("binding", bound?.toJson() ?: JSONObject.NULL)
        }

        // Pergunta AGORA ao usuário qual app deve atender a ferramenta (mesmo que já haja escolha) e guarda a decisão.
        m["nexus.choose"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val b = broker(ctx)
            val sel = try { b.select(selectRequest(ctx, b, toolArg(p), providerArg(p), forceAsk = true), chooser(ctx)) } catch (e: NexusException) { fail(e) }
            ctx.audit("nexus", "escolheu ${sel.entry.app.name.take(60)} para «${sel.entry.contract.id}»")
            JSONObject().put("provider", sel.entry.app.toJson()).put("tool", JSONObject().put("id", sel.entry.contract.id).put("version", sel.entry.contract.version))
                .put("binding", sel.binding).put("remembered", sel.remembered).put("networkAccepted", sel.networkAccepted)
        }

        m["nexus.invoke"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val b = broker(ctx)
            val toolId = toolArg(p)
            val rawInput = if (p.has("input") && !p.isNull("input")) p.opt("input") else JSONObject()
            val input = rawInput as? JSONObject ?: throw BridgeException("bad_args", "input deve ser um objeto JSON")
            val clientId = p.optString("callId", "").ifEmpty { "c" + ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) } }
            if (!CALL_ID.matches(clientId)) throw BridgeException("bad_args", "callId: de 6 a 40 letras, números, _ ou -")
            val sid = "nx_$clientId"
            val grants = LinkedHashMap<String, GrantReader>()
            p.optJSONObject("files")?.let { f ->
                for (field in f.keys()) {
                    val handle = f.optString(field, "")
                    val info = ctx.files.info(handle) ?: throw BridgeException("grant_invalid", "O arquivo de «$field» não está aberto neste app (use Quil.files.pick antes)")
                    if (info.size > NexusLimits.MAX_GRANT_BYTES) throw BridgeException("too_large", "O arquivo de «$field» passa de ${NexusLimits.MAX_GRANT_BYTES / 1024 / 1024} MB")
                    grants[field] = FileSessionGrant(ctx.files, handle, info)
                }
            }
            val progress: (Double, String) -> Unit = { f, t -> ctx.streams.emit(sid, "nexus.progress", JSONObject().put("callId", clientId).put("fraction", f).put("text", t)) }
            val req = InvokeRequest(
                selectRequest(ctx, b, toolId, providerArg(p), forceAsk = false), input, grants,
                if (p.has("timeoutMs") && !p.isNull("timeoutMs")) p.optLong("timeoutMs") else null, ctx.app.id + ":" + clientId, progress,
            )
            ctx.audit("nexus", "chamou «$toolId»")
            val result = try { b.invoke(req, chooser(ctx)) } catch (e: NexusException) { fail(e) }
            b.resultJson(result, clientId)
        }

        m["nexus.cancel"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val id = p.optString("callId", "")
            if (!CALL_ID.matches(id)) throw BridgeException("bad_args", "Informe callId")
            JSONObject().put("cancelled", broker(ctx).core.cancel(ctx.app.id + ":" + id, ctx.app.id))
        }

        m["nexus.bindings"] = BridgeMethod(QuilPermission.NEXUS) { ctx, _ ->
            val b = broker(ctx)
            JSONObject().put("bindings", JSONArray(b.store.state().bindings.filter { it.consumer == ctx.app.id }.map { it.toJson() }))
        }

        m["nexus.unbind"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val b = broker(ctx)
            val toolId = toolArg(p)
            var removed = false
            b.store.update { removed = it.removeBinding(ctx.app.id, toolId) }
            b.refresh()
            if (removed) ctx.audit("nexus", "desfez a escolha de «$toolId»")
            JSONObject().put("removed", removed)
        }

        m["nexus.history"] = BridgeMethod(QuilPermission.NEXUS) { ctx, p ->
            val b = broker(ctx)
            val rows = b.store.history(ctx.app.id, providerArg(p), p.optString("tool", "").ifEmpty { null }, p.optInt("limit", 50).coerceIn(1, 200))
            JSONObject().put("calls", JSONArray(rows.map { it.toJson() }))
        }

        // Eventos {revision, changes[]} a cada mudança do catálogo (instalou, atualizou, revogou, desligou, removeu).
        m["nexus.watch"] = BridgeMethod(QuilPermission.NEXUS) { ctx, _ ->
            val b = broker(ctx)
            b.ensureStarted()
            if (ctx.streams.countPrefix("nxw") >= 2) throw BridgeException("busy", "Este app já observa o catálogo")
            val sid = ctx.streams.newId("nxw")
            val me = ctx.app.id
            val sub = b.addListener { snap, changes ->
                ctx.streams.emit(
                    sid, "nexus.catalog",
                    JSONObject().put("revision", snap.revision).put("generatedAt", snap.generatedAt)
                        .put("changes", JSONArray(changes.filter { it.appId != me }.map { it.toJson() })),
                )
            }
            ctx.streams.registerOrClose(sid, sub, QuilPermission.NEXUS)
            JSONObject().put("sid", sid).put("revision", b.snapshot().revision)
        }
    }
}
