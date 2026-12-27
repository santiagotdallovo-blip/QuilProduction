package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/** Um app disponível para receber mensagens: existe enquanto o canal dele estiver aberto. */
class IpcEndpoint(
    val appId: String,
    val manifestId: String,
    val name: String,
    val sid: String,
    val hub: StreamHub,
    val gate: PermissionGate,
)

/** Registro dos apps abertos que querem conversar. Tudo acontece dentro do processo do Quil. */
object IpcBus {
    private val endpoints = ConcurrentHashMap<String, IpcEndpoint>() // chave: sid

    fun add(e: IpcEndpoint) {
        endpoints[e.sid] = e
    }

    fun remove(sid: String) {
        endpoints.remove(sid)
    }

    /** Só quem ainda tem a permissão aparece e recebe. */
    fun active(): List<IpcEndpoint> = endpoints.values.filter { it.gate.peek(QuilPermission.IPC) == PermState.ALLOW }

    /** [to] = id interno ou manifestId. Devolve em quantos canais entregou. */
    fun send(from: AppIdentity, to: String, data: Any): Int {
        val targets = active().filter { (it.appId == to || it.manifestId == to) && it.appId != from.id }
        for (t in targets) {
            t.hub.emit(
                t.sid, "ipc.message",
                JSONObject().put("from", JSONObject().put("id", from.id).put("manifestId", from.manifestId).put("name", from.name)).put("data", data),
            )
        }
        return targets.size
    }
}

class AppIdentity(val id: String, val manifestId: String, val name: String)

private class IpcStream(private val sid: String) : Closeable {
    override fun close() = IpcBus.remove(sid)
}

/**
 * `Quil.ipc`: apps do Quil abertos ao mesmo tempo trocam mensagens. Os dois precisam da permissão `ipc`; a identidade
 * do remetente é preenchida pelo Kotlin (um app não se passa por outro).
 */
object IpcModule {
    private const val MAX_MESSAGE_CHARS = 256 * 1024

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["ipc.listen"] = BridgeMethod(QuilPermission.IPC) { ctx, _ ->
            if (ctx.streams.countPrefix("ipc") >= 1) throw BridgeException("busy", "Este app já está ouvindo")
            val sid = ctx.streams.newId("ipc")
            val endpoint = IpcEndpoint(ctx.app.id, ctx.app.manifestId, ctx.app.name, sid, ctx.streams, ctx.gate)
            ctx.streams.registerOrClose(sid, IpcStream(sid), QuilPermission.IPC)
            IpcBus.add(endpoint)
            JSONObject().put("sid", sid)
        }
        m["ipc.peers"] = BridgeMethod(QuilPermission.IPC) { ctx, _ ->
            val arr = JSONArray()
            IpcBus.active().filter { it.appId != ctx.app.id }.distinctBy { it.appId }
                .forEach { arr.put(JSONObject().put("id", it.appId).put("manifestId", it.manifestId).put("name", it.name)) }
            JSONObject().put("peers", arr)
        }
        m["ipc.send"] = BridgeMethod(QuilPermission.IPC) { ctx, p ->
            val to = p.optString("to", "")
            if (to.isEmpty()) throw BridgeException("bad_args", "Informe to (id ou manifestId do destino)")
            val data = p.opt("data") ?: JSONObject.NULL
            if (data.toString().length > MAX_MESSAGE_CHARS) throw BridgeException("too_large", "Mensagem maior que 256 KB")
            val n = IpcBus.send(AppIdentity(ctx.app.id, ctx.app.manifestId, ctx.app.name), to, data)
            JSONObject().put("delivered", n)
        }
    }
}
