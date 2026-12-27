package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import android.location.OnNmeaMessageListener
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/**
 * `Quil.gnss` (V5 §22): o receptor GNSS pelo LocationManager do Android, sem serviços do Google.
 * - [info]: capacidades declaradas pelo aparelho (medições brutas, mensagens de navegação...), modelo e ano do
 *   hardware — o que o Android informa, não o que o app deseja;
 * - watch: satélites por constelação (GPS, GLONASS, Galileo, BeiDou, QZSS, NavIC, SBAS) com C/N0, elevação, azimute,
 *   uso no fix e frequência da portadora; NMEA e medições brutas opcionais. Mantém o GPS ligado enquanto aberto.
 * Nada é estimado aqui: são os valores do receptor; o que o aparelho não fornece vem `null`.
 */
object GnssModule {
    private fun lm(ctx: BridgeContext) = ctx.services.context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    fun constellation(t: Int): String = when (t) {
        GnssStatus.CONSTELLATION_GPS -> "GPS"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS"
        7 /* IRNSS */ -> "NavIC"
        else -> "desconhecida"
    }

    fun statusJson(s: GnssStatus): JSONObject {
        val sats = JSONArray()
        var used = 0
        val by = JSONObject()
        for (i in 0 until s.satelliteCount) {
            val name = constellation(s.getConstellationType(i))
            if (s.usedInFix(i)) used++
            by.put(name, by.optInt(name) + 1)
            sats.put(JSONObject()
                .put("svid", s.getSvid(i)).put("constellation", name)
                .put("cn0DbHz", s.getCn0DbHz(i).toDouble()).put("elevation", s.getElevationDegrees(i).toDouble()).put("azimuth", s.getAzimuthDegrees(i).toDouble())
                .put("usedInFix", s.usedInFix(i)).put("almanac", s.hasAlmanacData(i)).put("ephemeris", s.hasEphemerisData(i))
                .put("carrierHz", if (s.hasCarrierFrequencyHz(i)) s.getCarrierFrequencyHz(i).toDouble() else JSONObject.NULL))
        }
        return JSONObject().put("inView", s.satelliteCount).put("usedInFix", used).put("byConstellation", by).put("satellites", sats)
    }

    private fun measurementsJson(e: GnssMeasurementsEvent): JSONObject {
        val c = e.clock
        val list = JSONArray()
        for (m in e.measurements.take(80)) {
            list.put(JSONObject()
                .put("svid", m.svid).put("constellation", constellation(m.constellationType)).put("cn0DbHz", m.cn0DbHz)
                .put("state", m.state).put("receivedSvTimeNanos", m.receivedSvTimeNanos).put("receivedSvTimeUncertaintyNanos", m.receivedSvTimeUncertaintyNanos)
                .put("pseudorangeRateMps", m.pseudorangeRateMetersPerSecond).put("pseudorangeRateUncertaintyMps", m.pseudorangeRateUncertaintyMetersPerSecond)
                .put("accumulatedDeltaRangeMeters", m.accumulatedDeltaRangeMeters).put("accumulatedDeltaRangeState", m.accumulatedDeltaRangeState)
                .put("carrierHz", if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else JSONObject.NULL)
                .put("multipath", m.multipathIndicator).put("timeOffsetNanos", m.timeOffsetNanos))
        }
        return JSONObject()
            .put("clock", JSONObject().put("timeNanos", c.timeNanos).put("fullBiasNanos", if (c.hasFullBiasNanos()) c.fullBiasNanos else JSONObject.NULL)
                .put("biasNanos", if (c.hasBiasNanos()) c.biasNanos else JSONObject.NULL).put("driftNanosPerSecond", if (c.hasDriftNanosPerSecond()) c.driftNanosPerSecond else JSONObject.NULL)
                .put("hardwareClockDiscontinuityCount", c.hardwareClockDiscontinuityCount))
            .put("measurements", list)
    }

    @SuppressLint("MissingPermission") // LocationModule.ensure pede a permissão antes
    fun register(m: MutableMap<String, BridgeMethod>) {
        m["gnss.info"] = BridgeMethod { ctx, _ ->
            val l = lm(ctx)
            val pm = ctx.services.context.packageManager
            val caps = JSONObject()
            if (Build.VERSION.SDK_INT >= 31) {
                val g = l.gnssCapabilities
                // hasMeasurementCorrections e hasSatelliteBlocklist só existem a partir do Android 14 (API 34): no 12 e no 13 o valor é
                // desconhecido (null), não "false" (chamar o método ali daria NoSuchMethodError)
                caps.put("measurements", g.hasMeasurements()).put("navigationMessages", g.hasNavigationMessages())
                    .put("measurementCorrections", if (Build.VERSION.SDK_INT >= 34) g.hasMeasurementCorrections() else JSONObject.NULL)
                    .put("antennaInfo", g.hasAntennaInfo())
                    .put("satelliteBlocklist", if (Build.VERSION.SDK_INT >= 34) g.hasSatelliteBlocklist() else JSONObject.NULL)
            }
            JSONObject()
                .put("hasGps", pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LOCATION_GPS))
                .put("hardwareModel", if (Build.VERSION.SDK_INT >= 28) l.gnssHardwareModelName ?: JSONObject.NULL else JSONObject.NULL)
                .put("hardwareYear", if (Build.VERSION.SDK_INT >= 28) l.gnssYearOfHardware else JSONObject.NULL)
                .put("capabilities", if (caps.length() > 0) caps else JSONObject.NULL)
                .put("note", "Valores informados pelo Android; medições brutas e mensagens de navegação dependem do chip e do fabricante.")
        }

        m["gnss.watch"] = BridgeMethod(QuilPermission.LOCATION) { ctx, p ->
            LocationModule.ensureFine(ctx)
            val l = lm(ctx)
            if (!l.allProviders.contains(LocationManager.GPS_PROVIDER)) throw BridgeException("unsupported", "Este aparelho não tem GPS")
            if (!runCatching { l.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                throw BridgeException("location_disabled", "O GPS do aparelho está desligado")
            }
            val wantNmea = p.optBoolean("nmea", false)
            val wantRaw = p.optBoolean("measurements", false)
            val interval = p.optLong("interval", 1_000).coerceIn(1_000, 60_000)
            val sid = ctx.streams.newId("gnss")
            val hub = ctx.streams
            val main = Handler(Looper.getMainLooper())
            val status = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) = hub.emit(sid, "gnss.status", statusJson(status))
                override fun onFirstFix(ttffMillis: Int) = hub.emit(sid, "gnss.firstFix", JSONObject().put("ttffMs", ttffMillis))
                override fun onStopped() = hub.emit(sid, "gnss.stopped")
            }
            val nmea = OnNmeaMessageListener { message, timestamp -> hub.emit(sid, "gnss.nmea", JSONObject().put("message", message.trim()).put("timestamp", timestamp)) }
            val raw = object : GnssMeasurementsEvent.Callback() {
                override fun onGnssMeasurementsReceived(e: GnssMeasurementsEvent) = hub.emit(sid, "gnss.measurements", measurementsJson(e))
                override fun onStatusChanged(s: Int) = hub.emit(sid, "gnss.measurementsStatus", JSONObject().put("status", when (s) {
                    STATUS_READY -> "ready"; STATUS_NOT_SUPPORTED -> "not_supported"; STATUS_LOCATION_DISABLED -> "location_disabled"
                    3 /* STATUS_NOT_ALLOWED */ -> "not_allowed"; else -> "unknown"
                }))
            }
            // o GPS precisa estar pedindo posições para o receptor ficar ligado
            val keepOn = object : LocationListener {
                override fun onLocationChanged(loc: android.location.Location) = hub.emit(sid, "gnss.location", LocationModule.json(loc))
                override fun onProviderDisabled(provider: String) = hub.emit(sid, "gnss.disabled")
                override fun onProviderEnabled(provider: String) = Unit
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            var rawOk = false
            withContext(Dispatchers.Main.immediate) {
                l.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, 0f, keepOn, Looper.getMainLooper())
                l.registerGnssStatusCallback(status, main)
                if (wantNmea) l.addNmeaListener(nmea, main)
                if (wantRaw) rawOk = l.registerGnssMeasurementsCallback(raw, main)
            }
            hub.registerOrClose(sid, Closeable {
                runCatching { l.removeUpdates(keepOn) }
                runCatching { l.unregisterGnssStatusCallback(status) }
                if (wantNmea) runCatching { l.removeNmeaListener(nmea) }
                if (wantRaw) runCatching { l.unregisterGnssMeasurementsCallback(raw) }
            }, QuilPermission.LOCATION)
            ctx.audit("location", "gnss watch nmea=$wantNmea medições=$wantRaw")
            JSONObject().put("sid", sid).put("measurements", if (wantRaw) rawOk else JSONObject.NULL)
        }
    }
}
