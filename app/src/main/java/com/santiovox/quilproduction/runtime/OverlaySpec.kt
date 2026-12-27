package com.santiovox.quilproduction.runtime

import org.json.JSONArray
import org.json.JSONObject

/** O que um elemento sobre outros apps mostra e como se comporta. Puro (testado na JVM): só lê e confere o JSON do app. */
class OverlaySpec private constructor(val json: JSONObject, val id: String, val kind: String) {
    class Button(val id: String, val label: String)

    val gravity: String = text("gravity", 20).ifEmpty { if (kind == "edge") "right" else if (kind == "island") "top" else if (kind == "hud") "top-left" else if (kind == "bubble") "right" else "center" }
    val x get() = json.optDouble("x", 0.0).toFloat()
    val y get() = json.optDouble("y", 0.0).toFloat()
    val title get() = text("title", 60)
    val body get() = text("text", 200)
    val trailing get() = text("trailing", 12)
    val icon get() = text("icon", 200)
    val badge get() = text("badge", 4)
    val progress get() = json.optInt("progress", -1)
    val until get() = json.optJSONObject("timer")?.optLong("until", 0) ?: 0L
    val since get() = json.optJSONObject("timer")?.optLong("since", 0) ?: 0L
    val expanded get() = json.optBoolean("expanded", false)
    val autoCollapseMs get() = json.optLong("autoCollapse", 6000).coerceIn(0, 600_000)
    val persist get() = json.optBoolean("persist", false)
    val draggable get() = json.optBoolean("draggable", kind == "bubble" || kind == "web")
    /** Filtro e informações deixam o toque passar para o app de baixo. */
    val touchable get() = if (kind == "filter" || kind == "hud") false else json.optBoolean("touchable", true)
    val closeOnOutside get() = json.optBoolean("closeOnOutside", false)
    val radius get() = json.optDouble("radius", if (kind == "web") 20.0 else 28.0).toFloat().coerceIn(0f, 200f)
    val background get() = color("background", 0xFF000000.toInt())
    val color get() = color("color", if (kind == "filter") 0xFFFF9329.toInt() else 0xFFFFFFFF.toInt())
    val opacity get() = json.optDouble("opacity", if (kind == "filter") 0.3 else 1.0).toFloat().let { if (it.isNaN()) 1f else it }.coerceIn(0.05f, if (touchable) 1f else MAX_UNTOUCHABLE)
    val buttons: List<Button> = (json.optJSONArray("buttons") ?: JSONArray()).let { a -> (0 until minOf(a.length(), 4)).mapNotNull { i -> a.optJSONObject(i)?.let { b -> Button(b.optString("id").take(30).ifEmpty { "$i" }, b.optString("label").take(24)) } } }
    val lines: List<String> = strings("lines", 8, 80)
    val live: List<String> = strings("live", LIVE.size, 20).filter { it in LIVE }
    val page get() = text("page", 300)
    val open: JSONObject? get() = json.optJSONObject("open")

    /** dp, ou fração da tela (negativo: -0.8 = 80%). */
    val width = size("width")
    val height = size("height")

    fun px(size: Float, screen: Int, density: Float, fallbackDp: Int): Int =
        (when { size < 0 -> -size * screen; size == 0f -> fallbackDp * density; else -> size * density }).toInt().coerceIn((8 * density).toInt(), screen)

    /** Uma janela grande sempre tem a barra com o nome do app e o botão de fechar: ninguém confunde com o sistema nem fica preso. */
    fun needsBar(widthPx: Int, heightPx: Int, screenW: Int, screenH: Int): Boolean =
        json.optBoolean("bar", true) || widthPx.toLong() * heightPx > screenW.toLong() * screenH * 35 / 100

    /** Junta uma mudança parcial (`update({progress: 40})`). `kind` e `id` não mudam. */
    fun merge(change: JSONObject): OverlaySpec {
        val o = JSONObject(json.toString())
        change.keys().forEach { k -> if (k != "id" && k != "kind") o.put(k, change.get(k)) }
        return parse(o.put("id", id).put("kind", kind))
    }

    private fun text(k: String, max: Int): String = if (json.isNull(k)) "" else json.optString(k).take(max)
    private fun strings(k: String, max: Int, len: Int): List<String> = (json.optJSONArray(k) ?: JSONArray()).let { a -> (0 until minOf(a.length(), max)).map { a.optString(it).take(len) } }
    private fun color(k: String, fallback: Int): Int = parseColor(text(k, 9)) ?: fallback

    private fun size(k: String): Float = when (val v = json.opt(k)) {
        is Number -> v.toFloat().takeIf { it > 0 && it <= 4000 } ?: 0f
        "full" -> -1f
        is String -> v.removeSuffix("%").toFloatOrNull()?.takeIf { v.endsWith("%") && it > 0f && it <= 100f }?.let { -it / 100f } ?: throw BridgeException("bad_args", "$k: número em dp, \"full\" ou \"80%\"")
        else -> 0f
    }

    companion object {
        val KINDS = listOf("island", "bubble", "edge", "filter", "hud", "web")
        val GRAVITIES = setOf("top", "bottom", "left", "right", "center", "top-left", "top-right", "bottom-left", "bottom-right")
        val LIVE = listOf("clock", "battery", "temperature", "ram", "net", "hz")
        /** Android 12+: por cima disto o sistema bloqueia o toque no app de baixo (proteção contra golpe do clique). */
        const val MAX_UNTOUCHABLE = 0.8f
        private val ID = Regex("^[a-z0-9_-]{1,32}$")

        fun parse(o: JSONObject): OverlaySpec {
            val kind = o.optString("kind")
            if (kind !in KINDS) throw BridgeException("bad_args", "kind: ${KINDS.joinToString()}")
            val id = o.optString("id").ifEmpty { kind }
            if (!ID.matches(id)) throw BridgeException("bad_args", "id: até 32 letras minúsculas, números, _ e -")
            val s = OverlaySpec(o, id, kind)
            if (s.gravity !in GRAVITIES) throw BridgeException("bad_args", "gravity: ${GRAVITIES.joinToString()}")
            if (kind == "web" && (s.page.isEmpty() || s.page.startsWith("/_quil") || s.page.contains("://") || s.page.contains("..") || s.page.contains('\\'))) throw BridgeException("bad_args", "page: uma página do próprio app, como \"ilha.html\"")
            s.open?.let { child ->
                if (kind == "filter" || kind == "hud") throw BridgeException("bad_args", "open: só em ilha, bolha, alça ou página")
                if (parse(child).open != null) throw BridgeException("bad_args", "open: um nível só")
                if (parse(child).id == id) throw BridgeException("bad_args", "open: dê outro id ao elemento que abre")
            }
            return s
        }

        /** #rgb, #rrggbb ou #rrggbbaa (como no CSS). */
        fun parseColor(s: String): Int? {
            val h = s.removePrefix("#")
            if (!s.startsWith("#") || !h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            return when (h.length) {
                3 -> (0xFF000000 or h.map { "$it$it" }.joinToString("").toLong(16)).toInt()
                6 -> (0xFF000000 or h.toLong(16)).toInt()
                8 -> { val v = h.toLong(16); ((v and 0xFF shl 24) or (v shr 8)).toInt() }
                else -> null
            }
        }
    }
}
