package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

private class LocationStream(private val manager: LocationManager, private val listener: LocationListener) : Closeable {
    override fun close() {
        runCatching { manager.removeUpdates(listener) }
    }
}

/**
 * `Quil.location`: posição pelo LocationManager do Android (sem serviços do Google). Atualizações em segundo plano
 * só continuam com o Quil mantido vivo, e o Android pode reduzi-las; não há acesso à localização "o tempo todo".
 */
object LocationModule {
    private fun manager(ctx: BridgeContext) = ctx.services.context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private suspend fun ensure(ctx: BridgeContext) {
        val host = ctx.services.host
        if (!host.requestPermissions(QuilPermission.LOCATION.androidPermissions, false)) {
            host.notifyBlocked("O Android negou a localização. Libere em Configurações.", offerSettings = true)
            throw BridgeException("android_permission_denied", "Permissão de localização negada no Android")
        }
    }

    /** Provedores ligados, do melhor para o pior, conforme a precisão pedida. */
    private fun providers(m: LocationManager, fine: Boolean): List<String> {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            if (fine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (!fine) add(LocationManager.GPS_PROVIDER)
        }
        val all = m.allProviders
        return wanted.filter { it in all && runCatching { m.isProviderEnabled(it) }.getOrDefault(false) }
    }

    /** GNSS (V5 §22) precisa da localização PRECISA do Android. */
    suspend fun ensureFine(ctx: BridgeContext) {
        ensure(ctx)
        if (!ctx.services.host.requestPermissions(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION), true)) {
            throw BridgeException("android_permission_denied", "O GNSS precisa da localização precisa do Android")
        }
    }

    // V5 §22: precisões vertical, de velocidade e de direção (8.0+), relógio monotônico e idade da posição
    fun json(l: Location): JSONObject = JSONObject()
        .put("latitude", l.latitude).put("longitude", l.longitude)
        .put("accuracy", if (l.hasAccuracy()) l.accuracy.toDouble() else JSONObject.NULL)
        .put("altitude", if (l.hasAltitude()) l.altitude else JSONObject.NULL)
        .put("verticalAccuracy", if (l.hasVerticalAccuracy()) l.verticalAccuracyMeters.toDouble() else JSONObject.NULL)
        .put("speed", if (l.hasSpeed()) l.speed.toDouble() else JSONObject.NULL)
        .put("speedAccuracy", if (l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond.toDouble() else JSONObject.NULL)
        .put("bearing", if (l.hasBearing()) l.bearing.toDouble() else JSONObject.NULL)
        .put("bearingAccuracy", if (l.hasBearingAccuracy()) l.bearingAccuracyDegrees.toDouble() else JSONObject.NULL)
        .put("time", l.time).put("provider", l.provider)
        .put("elapsedRealtimeNanos", l.elapsedRealtimeNanos)
        .put("ageMs", (android.os.SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000)
        .put("mock", if (Build.VERSION.SDK_INT >= 31) l.isMock else @Suppress("DEPRECATION") l.isFromMockProvider)

    private fun toJson(l: Location) = json(l)

    @SuppressLint("MissingPermission") // ensure() pede a permissão antes
    fun register(m: MutableMap<String, BridgeMethod>) {
        m["location.status"] = BridgeMethod { ctx, _ ->
            val lm = manager(ctx)
            val providers = JSONArray()
            lm.getProviders(true).forEach { providers.put(it) }
            JSONObject().put("enabled", if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else providers.length() > 0).put("providers", providers)
        }

        m["location.get"] = BridgeMethod(QuilPermission.LOCATION) { ctx, p ->
            ensure(ctx)
            val lm = manager(ctx)
            val fine = p.optString("accuracy", "fine") != "coarse"
            val maxAge = p.optLong("maxAge", 0).coerceAtLeast(0)
            val timeout = p.optLong("timeout", 30_000).coerceIn(1_000, 120_000)
            val list = providers(lm, fine)
            if (list.isEmpty()) throw BridgeException("location_disabled", "A localização do aparelho está desligada")
            if (maxAge > 0) {
                val last = list.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
                if (last != null && System.currentTimeMillis() - last.time <= maxAge) return@BridgeMethod toJson(last)
            }
            // Pede a TODOS os provedores ligados e fica com o primeiro que responder (o "fused" de alguns aparelhos
            // e emuladores não liga o GPS sozinho).
            val result = CompletableDeferred<Location>()
            val location = withContext(Dispatchers.Main.immediate) {
                val listener = object : LocationListener {
                    override fun onLocationChanged(l: Location) { result.complete(l) }
                    override fun onProviderDisabled(provider: String) = Unit
                    override fun onProviderEnabled(provider: String) = Unit
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                }
                list.forEach { lm.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) }
                try { withTimeoutOrNull(timeout) { result.await() } } finally { lm.removeUpdates(listener) }
            } ?: throw BridgeException("timeout", "Não foi possível obter a posição a tempo")
            toJson(location)
        }

        m["location.watch"] = BridgeMethod(QuilPermission.LOCATION) { ctx, p ->
            ensure(ctx)
            val lm = manager(ctx)
            val fine = p.optString("accuracy", "fine") != "coarse"
            val interval = p.optLong("interval", 2_000).coerceIn(500, 3_600_000)
            val distance = p.optDouble("minDistance", 0.0).toFloat().coerceIn(0f, 100_000f)
            val available = providers(lm, fine)
            // Para acompanhar com precisão, o GPS é o provedor mais previsível; "provider" permite escolher.
            val wanted = p.optString("provider", "")
            val provider = available.firstOrNull { it == wanted }
                ?: (if (fine) available.firstOrNull { it == LocationManager.GPS_PROVIDER } else null)
                ?: available.firstOrNull() ?: throw BridgeException("location_disabled", "A localização do aparelho está desligada")
            val sid = ctx.streams.newId("loc")
            val hub = ctx.streams
            val listener = object : LocationListener {
                override fun onLocationChanged(l: Location) = hub.emit(sid, "location.update", toJson(l))
                override fun onProviderDisabled(provider: String) = hub.emit(sid, "location.disabled")
                override fun onProviderEnabled(provider: String) = Unit
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            withContext(Dispatchers.Main.immediate) { lm.requestLocationUpdates(provider, interval, distance, listener, Looper.getMainLooper()) }
            hub.registerOrClose(sid, LocationStream(lm, listener), QuilPermission.LOCATION)
            ctx.audit("location", "watch $provider ${interval}ms")
            JSONObject().put("sid", sid).put("provider", provider)
        }
    }
}
