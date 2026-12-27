package com.santiovox.quilproduction.runtime

import android.app.UiModeManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * `Quil.customization` (4.5.1): o tema do sistema para os apps seguirem — claro/escuro, tamanho da fonte, animações,
 * contraste, a paleta dinâmica do Material You (Android 12+) e as cores do papel de parede (8.1+), com papéis prontos
 * (primária, superfície...). Só leitura: o Android não deixa um app mudar o tema do sistema. Sem permissão (o Android
 * entrega essas cores a qualquer app).
 */
object CustomizationModule {
    private class Watch(val appId: String, val hub: StreamHub, val sid: String, val c: Context) : Closeable {
        @Volatile var last: String? = null
        var listener: Any? = null

        override fun close() {
            watches.remove(sid)
            if (Build.VERSION.SDK_INT >= 27) (listener as? WallpaperManager.OnColorsChangedListener)?.let {
                runCatching { WallpaperManager.getInstance(c).removeOnColorsChangedListener(it) }
            }
        }
    }

    private val watches = ConcurrentHashMap<String, Watch>()

    private fun hex(color: Int) = String.format("#%06X", 0xFFFFFF and color)

    private val TONES = intArrayOf(0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000)

    /** Paleta dinâmica do sistema (Material You): 5 famílias × 13 tons, como no Android. */
    private fun palette(c: Context): JSONObject? {
        if (Build.VERSION.SDK_INT < 31) return null
        val ids = mapOf(
            "accent1" to intArrayOf(
                android.R.color.system_accent1_0, android.R.color.system_accent1_10, android.R.color.system_accent1_50, android.R.color.system_accent1_100,
                android.R.color.system_accent1_200, android.R.color.system_accent1_300, android.R.color.system_accent1_400, android.R.color.system_accent1_500,
                android.R.color.system_accent1_600, android.R.color.system_accent1_700, android.R.color.system_accent1_800, android.R.color.system_accent1_900,
                android.R.color.system_accent1_1000,
            ),
            "accent2" to intArrayOf(
                android.R.color.system_accent2_0, android.R.color.system_accent2_10, android.R.color.system_accent2_50, android.R.color.system_accent2_100,
                android.R.color.system_accent2_200, android.R.color.system_accent2_300, android.R.color.system_accent2_400, android.R.color.system_accent2_500,
                android.R.color.system_accent2_600, android.R.color.system_accent2_700, android.R.color.system_accent2_800, android.R.color.system_accent2_900,
                android.R.color.system_accent2_1000,
            ),
            "accent3" to intArrayOf(
                android.R.color.system_accent3_0, android.R.color.system_accent3_10, android.R.color.system_accent3_50, android.R.color.system_accent3_100,
                android.R.color.system_accent3_200, android.R.color.system_accent3_300, android.R.color.system_accent3_400, android.R.color.system_accent3_500,
                android.R.color.system_accent3_600, android.R.color.system_accent3_700, android.R.color.system_accent3_800, android.R.color.system_accent3_900,
                android.R.color.system_accent3_1000,
            ),
            "neutral1" to intArrayOf(
                android.R.color.system_neutral1_0, android.R.color.system_neutral1_10, android.R.color.system_neutral1_50, android.R.color.system_neutral1_100,
                android.R.color.system_neutral1_200, android.R.color.system_neutral1_300, android.R.color.system_neutral1_400, android.R.color.system_neutral1_500,
                android.R.color.system_neutral1_600, android.R.color.system_neutral1_700, android.R.color.system_neutral1_800, android.R.color.system_neutral1_900,
                android.R.color.system_neutral1_1000,
            ),
            "neutral2" to intArrayOf(
                android.R.color.system_neutral2_0, android.R.color.system_neutral2_10, android.R.color.system_neutral2_50, android.R.color.system_neutral2_100,
                android.R.color.system_neutral2_200, android.R.color.system_neutral2_300, android.R.color.system_neutral2_400, android.R.color.system_neutral2_500,
                android.R.color.system_neutral2_600, android.R.color.system_neutral2_700, android.R.color.system_neutral2_800, android.R.color.system_neutral2_900,
                android.R.color.system_neutral2_1000,
            ),
        )
        val out = JSONObject()
        for ((name, list) in ids) {
            val fam = JSONObject()
            list.forEachIndexed { i, id -> fam.put(TONES[i].toString(), hex(c.getColor(id))) }
            out.put(name, fam)
        }
        return out
    }

    private fun wallpaperColors(c: Context): JSONObject? {
        if (Build.VERSION.SDK_INT < 27) return null
        val wc: WallpaperColors = runCatching { WallpaperManager.getInstance(c).getWallpaperColors(WallpaperManager.FLAG_SYSTEM) }.getOrNull() ?: return null
        val o = JSONObject().put("primary", hex(wc.primaryColor.toArgb()))
            .put("secondary", wc.secondaryColor?.let { hex(it.toArgb()) } ?: JSONObject.NULL)
            .put("tertiary", wc.tertiaryColor?.let { hex(it.toArgb()) } ?: JSONObject.NULL)
        if (Build.VERSION.SDK_INT >= 31) {
            val hints = wc.colorHints
            o.put("supportsDarkText", hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0)
                .put("supportsDarkTheme", hints and WallpaperColors.HINT_SUPPORTS_DARK_THEME != 0)
        }
        return o
    }

    fun theme(c: Context): JSONObject {
        val conf = c.resources.configuration
        val dark = conf.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val anim = runCatching { Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE) }.getOrDefault(1f)
        val pal = palette(c)
        val wall = wallpaperColors(c)
        // Papéis no esquema do Material 3 (claro/escuro) a partir da paleta do sistema; sem ela, da cor do papel de parede.
        val roles = JSONObject()
        val source: String
        if (pal != null) {
            source = "system"
            fun t(f: String, light: Int, darkTone: Int) = pal.getJSONObject(f).getString((if (dark) darkTone else light).toString())
            roles.put("primary", t("accent1", 600, 200)).put("onPrimary", t("accent1", 0, 800))
                .put("primaryContainer", t("accent1", 100, 700)).put("onPrimaryContainer", t("accent1", 900, 100))
                .put("secondary", t("accent2", 600, 200)).put("onSecondary", t("accent2", 0, 800))
                .put("secondaryContainer", t("accent2", 100, 700)).put("tertiary", t("accent3", 600, 200))
                .put("surface", t("neutral1", 10, 900)).put("onSurface", t("neutral1", 900, 100))
                .put("surfaceVariant", t("neutral2", 100, 700)).put("onSurfaceVariant", t("neutral2", 700, 200))
                .put("outline", t("neutral2", 500, 400)).put("background", t("neutral1", 10, 900))
        } else if (wall != null) {
            source = "wallpaper"
            roles.put("primary", wall.getString("primary"))
                .put("surface", if (dark) "#1C1B1F" else "#FFFBFE").put("onSurface", if (dark) "#E6E1E5" else "#1C1B1F")
                .put("background", if (dark) "#1C1B1F" else "#FFFBFE")
        } else {
            source = "default"
            roles.put("primary", if (dark) "#D0BCFF" else "#6750A4").put("onPrimary", if (dark) "#381E72" else "#FFFFFF")
                .put("surface", if (dark) "#1C1B1F" else "#FFFBFE").put("onSurface", if (dark) "#E6E1E5" else "#1C1B1F")
                .put("background", if (dark) "#1C1B1F" else "#FFFBFE")
        }
        return JSONObject()
            .put("dark", dark)
            .put("fontScale", conf.fontScale.toDouble())
            .put("animationScale", anim.toDouble())
            .put("reduceMotion", anim == 0f)
            .put("contrast", if (Build.VERSION.SDK_INT >= 34) c.getSystemService(UiModeManager::class.java).contrast.toDouble() else JSONObject.NULL)
            .put("dynamicColors", pal != null)
            .put("source", source)
            .put("roles", roles)
            .put("palette", pal ?: JSONObject.NULL)
            .put("wallpaper", wall ?: JSONObject.NULL)
            .put("tv", c.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION)
    }

    private fun emitIfChanged(w: Watch) {
        val t = runCatching { theme(w.c) }.getOrNull() ?: return
        val s = t.toString()
        if (s == w.last) return
        w.last = s
        w.hub.emit(w.sid, "theme.changed", t)
    }

    /** A configuração do app mudou (tema escuro, fonte, cores dinâmicas ao trocar o papel de parede): avisa se o tema mudou. */
    fun notifyChanged(appId: String) {
        watches.values.filter { it.appId == appId }.forEach { emitIfChanged(it) }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["customization.theme"] = BridgeMethod { ctx, _ -> theme(ctx.services.context) }

        // Avisos theme.changed {tema} até stream.close (a primeira mensagem é o tema atual).
        m["customization.watch"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val sid = ctx.streams.newId("tm")
            val w = Watch(ctx.app.id, ctx.streams, sid, c)
            w.last = theme(c).toString()
            if (Build.VERSION.SDK_INT >= 27) {
                val l = WallpaperManager.OnColorsChangedListener { _, which -> if (which and WallpaperManager.FLAG_SYSTEM != 0) emitIfChanged(w) }
                w.listener = l
                runCatching { WallpaperManager.getInstance(c).addOnColorsChangedListener(l, Handler(Looper.getMainLooper())) }
            }
            watches[sid] = w
            ctx.streams.registerOrClose(sid, w)
            JSONObject().put("sid", sid).put("theme", JSONObject(w.last!!))
        }
    }
}
