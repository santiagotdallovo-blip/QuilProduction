package com.santiovox.quilproduction

import android.Manifest
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * V5 §22 — `Quil.gnss` com o receptor do emulador (o GNSS simulado manda NMEA e o estado dos satélites). Mede o que
 * chega; não inventa satélites. No aparelho físico os números mudam (chip, céu).
 */
@RunWith(AndroidJUnit4::class)
class GnssTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun receiverStatusNmeaAndPrecisionFields() {
        val ui = quil.instrumentation.uiAutomation
        ui.grantRuntimePermission(quil.context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        ui.grantRuntimePermission(quil.context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        val app = quil.install("GNSS", listOf("location"))
        val s = quil.open(app)
        val r = s.obj(
            "const info = await Quil.gnss.info(); const st = []; const nmea = []; const locs = []; " +
                "const w = await Quil.gnss.watch({ onStatus: x => st.push(x), onNmea: x => nmea.push(x.message), onLocation: p => locs.push(p) }, { interval: 1000 }); " +
                "await new Promise(r => setTimeout(r, 12000)); await w.stop(); " +
                "const last = st[st.length - 1] || null; " +
                "return { info, statusCount: st.length, inView: last && last.inView, used: last && last.usedInFix, byConstellation: last && last.byConstellation, " +
                "sat: last && last.satellites[0], nmeaCount: nmea.length, nmeaKinds: [...new Set(nmea.map(m => m.slice(0, 6)))], loc: locs[locs.length - 1] || null };",
            60_000,
        )
        Log.i("GnssTest", "resultado: $r")
        assertTrue(r.toString(), r.getJSONObject("info").getBoolean("hasGps"))
        val loc = r.optJSONObject("loc")
        assertTrue("sem posição do GPS: $r", loc != null && loc.has("ageMs") && loc.has("verticalAccuracy"))
        assertTrue("sem satélites: $r", r.getInt("statusCount") > 0)
        org.junit.Assume.assumeTrue("o receptor simulado do emulador do Android 8/9 não manda NMEA", android.os.Build.VERSION.SDK_INT >= 29 || r.getInt("nmeaCount") > 0)
        assertTrue("nenhuma mensagem NMEA: $r", r.getInt("nmeaCount") > 0)
    }
}
