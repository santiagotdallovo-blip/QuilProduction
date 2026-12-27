package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.Context
import android.net.VpnService
import com.santiovox.quilproduction.permissions.QuilPermission
import com.wireguard.android.backend.BackendException
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/**
 * O único túnel WireGuard do Quil. O Android permite uma VPN por vez no aparelho; o Quil permite um app dono por vez.
 * O túnel cai quando: o app pede, a permissão é revogada, o app é removido, o processo do Quil morre, o usuário
 * desconecta no Android ou (sem `keep`) o app é fechado.
 */
object VpnController {
    private class Owner(val appId: String, val tunnel: QuilTunnel, val allApps: Boolean, val onDown: () -> Unit)

    private class QuilTunnel(val onState: (Tunnel.State) -> Unit) : Tunnel {
        @Volatile
        var state: Tunnel.State = Tunnel.State.DOWN
        override fun getName() = "quil"
        override fun onStateChange(newState: Tunnel.State) {
            state = newState
            onState(newState)
        }
    }

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var backend: GoBackend? = null

    @Volatile
    private var owner: Owner? = null

    private fun backend(c: Context) = backend ?: GoBackend(c.applicationContext).also { backend = it }

    fun ownerOf(): String? = owner?.takeIf { it.tunnel.state == Tunnel.State.UP }?.appId

    suspend fun up(c: Context, appId: String, config: Config, allApps: Boolean, onDown: () -> Unit) = lock.withLock {
        val current = owner
        if (current != null && current.tunnel.state == Tunnel.State.UP && current.appId != appId) {
            throw BridgeException("busy", "Outro app do Quil está com a VPN ligada")
        }
        val tunnel = QuilTunnel { state -> if (state == Tunnel.State.DOWN) dropped(appId) }
        try {
            withContext(Dispatchers.IO) { backend(c).setState(tunnel, Tunnel.State.UP, config) }
        } catch (e: BackendException) {
            throw BridgeException("vpn_error", "Não foi possível ligar a VPN: ${e.reason}")
        } catch (e: Exception) {
            throw BridgeException("vpn_error", "Não foi possível ligar a VPN: ${e.message?.take(160)}")
        }
        owner = Owner(appId, tunnel, allApps, onDown)
    }

    /** O sistema derrubou o túnel (usuário desconectou, outra VPN assumiu). */
    private fun dropped(appId: String) {
        val o = owner ?: return
        if (o.appId != appId) return
        owner = null
        o.onDown()
    }

    suspend fun down(c: Context, appId: String): Boolean = lock.withLock {
        val o = owner ?: return@withLock false
        if (o.appId != appId) return@withLock false
        owner = null
        withContext(Dispatchers.IO) { runCatching { backend(c).setState(o.tunnel, Tunnel.State.DOWN, null) } }
        o.onDown()
        true
    }

    fun downAsync(c: Context, appId: String) {
        if (owner?.appId != appId) return
        val app = c.applicationContext
        scope.launch { down(app, appId) }
    }

    suspend fun status(c: Context, appId: String): JSONObject = lock.withLock {
        val o = owner
        val out = JSONObject().put("active", o != null && o.tunnel.state == Tunnel.State.UP && o.appId == appId)
            .put("busy", o != null && o.appId != appId)
        if (o != null && o.appId == appId) {
            out.put("allApps", o.allApps)
            withContext(Dispatchers.IO) { runCatching { backend(c).getStatistics(o.tunnel) }.getOrNull() }?.let { s ->
                val handshake = s.peers().mapNotNull { s.peer(it)?.latestHandshakeEpochMillis() }.maxOrNull() ?: 0L
                out.put("rxBytes", s.totalRx()).put("txBytes", s.totalTx()).put("lastHandshake", handshake)
            }
        }
        out
    }
}

/** `Quil.vpn`: liga uma VPN WireGuard com a configuração do app, depois do consentimento no Quil e no Android. */
object VpnModule {
    private fun parse(text: String): Config = try {
        Config.parse(text.byteInputStream())
    } catch (e: BadConfigException) {
        throw BridgeException("bad_args", "Configuração WireGuard inválida: ${e.section} ${e.location} ${e.reason}")
    } catch (e: Exception) {
        throw BridgeException("bad_args", "Configuração WireGuard inválida: ${e.message?.take(120)}")
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["vpn.keypair"] = BridgeMethod { _, _ ->
            val pair = KeyPair()
            JSONObject().put("privateKey", pair.privateKey.toBase64()).put("publicKey", pair.publicKey.toBase64())
        }
        m["vpn.start"] = BridgeMethod(QuilPermission.VPN) { ctx, p ->
            val context = ctx.services.context
            val host = ctx.services.host
            val allApps = p.optBoolean("allApps", false)
            val keep = p.optBoolean("keep", false)
            val config = parse(WireGuardConfig.scoped(p.optString("config"), context.packageName, allApps))
            val servers = config.peers.mapNotNull { it.endpoint.orElse(null)?.toString() }
            val routes = config.peers.flatMap { peer -> peer.allowedIps.map { it.toString() } }.distinct()
            val confirmed = host.confirm(
                "Ligar VPN para «${ctx.app.name}»?",
                "Servidor: ${servers.joinToString().ifEmpty { "(sem endereço)" }}\nRotas: ${routes.take(8).joinToString()}\n" +
                    (if (allApps) "TODO o tráfego deste aparelho (todos os aplicativos) que combine com as rotas passará por esse servidor."
                    else "Só o tráfego do próprio Quil passa pelo túnel.") +
                    "\n" + (if (keep) "A VPN continua ligada depois de fechar o app." else "A VPN desliga quando o app for fechado."),
                "Ligar VPN",
            )
            if (!confirmed) throw BridgeException("cancelled", "VPN não autorizada")
            val consent = withContext(Dispatchers.Main.immediate) {
                VpnService.prepare(context)?.let { host.startForResult(it) }
            }
            if (consent != null && consent.resultCode != Activity.RESULT_OK) throw BridgeException("cancelled", "VPN não autorizada no Android")
            val sid = ctx.streams.newId("vpn")
            val streams = ctx.streams
            val appId = ctx.app.id
            VpnController.up(context, appId, config, allApps) {
                if (streams.has(sid)) {
                    streams.emit(sid, "vpn.down")
                    streams.close(sid)
                }
            }
            streams.registerOrClose(sid, Closeable { if (!keep) VpnController.downAsync(context, appId) }, QuilPermission.VPN)
            ctx.audit("vpn", "ligada (${if (allApps) "todos os apps" else "só o Quil"}) ${servers.joinToString()}")
            VpnController.status(context, appId).put("sid", sid).put("servers", JSONArray(servers))
        }
        // Desligar e consultar não exigem permissão: desligar é sempre seguro.
        m["vpn.stop"] = BridgeMethod { ctx, _ ->
            JSONObject().put("stopped", VpnController.down(ctx.services.context, ctx.app.id))
        }
        m["vpn.status"] = BridgeMethod { ctx, _ -> VpnController.status(ctx.services.context, ctx.app.id) }
    }
}
