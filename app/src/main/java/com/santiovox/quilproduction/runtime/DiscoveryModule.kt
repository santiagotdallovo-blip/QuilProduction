package com.santiovox.quilproduction.runtime

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.Closeable

private class NsdStream(private val stop: () -> Unit) : Closeable {
    override fun close() {
        runCatching(stop)
    }
}

/** `Quil.discovery`: descobrir e anunciar serviços na rede local por mDNS/DNS-SD (NsdManager). */
object DiscoveryModule {
    private val TYPE = Regex("_[A-Za-z0-9-]{1,62}\\._(tcp|udp)\\.?")

    private fun type(p: JSONObject): String {
        val t = p.optString("type", "_http._tcp")
        if (!TYPE.matches(t)) throw BridgeException("bad_args", "type no formato _servico._tcp ou _servico._udp")
        return t.trimEnd('.')
    }

    private fun attributes(info: NsdServiceInfo) = JSONObject().also { o ->
        info.attributes.forEach { (k, v) -> o.put(k, v?.toString(Charsets.UTF_8) ?: "") }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["discovery.browse"] = BridgeMethod(QuilPermission.NETWORK_LOCAL) { ctx, p ->
            val type = type(p)
            if (ctx.streams.countPrefix("nsd") >= 4) throw BridgeException("limit_reached", "Buscas demais (máx. 4)")
            val nsd = ctx.services.context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val sid = ctx.streams.newId("nsd")
            val hub = ctx.streams
            val main = Handler(Looper.getMainLooper())
            // O NsdManager resolve um serviço por vez: fila na thread principal.
            val queue = ArrayDeque<NsdServiceInfo>()
            var resolving = false
            var stopped = false
            fun resolveNext() {
                if (resolving || stopped) return
                val next = queue.removeFirstOrNull() ?: return
                resolving = true
                @Suppress("DEPRECATION")
                nsd.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                        main.post { resolving = false; resolveNext() }
                    }
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        main.post {
                            @Suppress("DEPRECATION")
                            val host = info.host?.hostAddress
                            hub.emit(
                                sid, "discovery.found",
                                JSONObject().put("name", info.serviceName).put("type", info.serviceType.trim('.')).put("host", host ?: "").put("port", info.port)
                                    .put("attributes", attributes(info)),
                            )
                            resolving = false
                            resolveNext()
                        }
                    }
                })
            }
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    hub.emit(sid, "discovery.error", JSONObject().put("code", errorCode))
                    hub.close(sid)
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String) = hub.emit(sid, "discovery.started")
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onServiceFound(info: NsdServiceInfo) { main.post { queue.addLast(info); resolveNext() } }
                override fun onServiceLost(info: NsdServiceInfo) = hub.emit(sid, "discovery.lost", JSONObject().put("name", info.serviceName))
            }
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            hub.registerOrClose(sid, NsdStream { stopped = true; nsd.stopServiceDiscovery(listener) }, QuilPermission.NETWORK_LOCAL)
            JSONObject().put("sid", sid)
        }

        m["discovery.advertise"] = BridgeMethod(QuilPermission.NETWORK_SERVER) { ctx, p ->
            NetAccess.need(ctx, QuilPermission.NETWORK_LOCAL)
            val type = type(p)
            val port = p.optInt("port", -1)
            if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
            val nsd = ctx.services.context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val info = NsdServiceInfo().apply {
                serviceName = p.optString("name", "").take(63).ifBlank { ctx.app.name.take(63) }
                serviceType = type
                setPort(port)
                p.optJSONObject("attributes")?.let { a -> a.keys().asSequence().take(10).forEach { k -> setAttribute(k.take(40), a.optString(k).take(200)) } }
            }
            val registered = CompletableDeferred<String?>()
            val listener = object : NsdManager.RegistrationListener {
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { registered.complete(null) }
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) { registered.complete(serviceInfo.serviceName) }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            }
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            val finalName = withTimeoutOrNull(10_000) { registered.await() } ?: run {
                runCatching { nsd.unregisterService(listener) }
                throw BridgeException("network_error", "Não foi possível anunciar o serviço")
            }
            val sid = ctx.streams.newId("nsda")
            ctx.streams.registerOrClose(sid, NsdStream { nsd.unregisterService(listener) }, QuilPermission.NETWORK_SERVER)
            ctx.audit("discovery", "advertise $type :$port")
            JSONObject().put("sid", sid).put("name", finalName)
        }
    }
}
