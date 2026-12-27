package com.santiovox.quilproduction.runtime

import org.json.JSONArray
import org.json.JSONObject

/** O conteúdo de um widget de um app do Quil: só lê e confere o que o app (ou o script dele) publicou. Puro (testado na JVM). */
class WidgetSpec(val json: JSONObject) {
    /** Um lugar que se toca: [run] roda um agendamento do app sem abrir nada; sem ele, o app abre com [id] em `Quil.app.launchAction()`. */
    class Spot(val id: String, val label: String, val icon: String, val run: String, val on: Boolean, val subtitle: String, val trailing: String)

    val name: String = json.optString("id").ifEmpty { MAIN }
    val title get() = text("title", 60)
    val text get() = text("text", 300)
    val value get() = text("value", 24)
    val unit get() = text("unit", 12)
    val icon get() = text("icon", 200)
    val trailing get() = text("trailing", 24)
    val lines: List<String> = (json.optJSONArray("lines") ?: JSONArray()).let { a -> (0 until minOf(a.length(), 8)).map { a.optString(it).take(120) } }
    val progress get() = json.optInt("progress", -1).takeIf { it in 0..100 }
    val chart: List<Float> = (json.optJSONArray("chart") ?: JSONArray()).let { a -> (0 until minOf(a.length(), 120)).map { a.optDouble(it, 0.0).toFloat().let { v -> if (v.isNaN() || v.isInfinite()) 0f else v } } }
    val bars get() = json.optString("chartType") == "bar"
    val until get() = json.optJSONObject("timer")?.optLong("until", 0) ?: 0L
    val since get() = json.optJSONObject("timer")?.optLong("since", 0) ?: 0L
    val clock: String? get() = if (json.has("clock") && json.opt("clock") != false) (json.opt("clock") as? String ?: "HH:mm").take(30) else null
    val image get() = text("image", 300)
    val fill get() = json.optString("fit") != "contain"
    val background: Int? get() = OverlaySpec.parseColor(text("background", 9))
    val color: Int? get() = OverlaySpec.parseColor(text("color", 9))
    val accent: Int get() = OverlaySpec.parseColor(text("accent", 9)) ?: 0xFF8B7CFF.toInt()
    val items: List<Spot> = spots("items", 12)
    val buttons: List<Spot> = spots("buttons", 8)
    /** Toque fora de botões e itens. */
    val root = Spot(text("open", 60).ifEmpty { "widget" }, "", "", text("run", 64), false, "", "")
    /** Áreas invisíveis sobre a imagem: `grid: {columns, rows, actions: ['a', {id, run}, null, ...]}`. */
    val columns get() = (json.optJSONObject("grid")?.optInt("columns", 1) ?: 0).coerceIn(0, 6)
    val rows get() = (json.optJSONObject("grid")?.optInt("rows", 1) ?: 0).coerceIn(0, 6)
    val cells: List<Spot?> = json.optJSONObject("grid")?.optJSONArray("actions").let { a -> if (a == null) emptyList() else (0 until minOf(a.length(), 36)).map { i -> spot(a.opt(i), i) } }

    private fun text(k: String, max: Int) = if (json.isNull(k)) "" else json.optString(k).take(max)
    private fun spots(k: String, max: Int) = (json.optJSONArray(k) ?: JSONArray()).let { a -> (0 until minOf(a.length(), max)).mapNotNull { spot(a.opt(it), it) } }

    private fun spot(v: Any?, i: Int): Spot? = when (v) {
        is String -> if (v.isEmpty()) null else Spot(v.take(60), v.take(40), "", "", false, "", "")
        is JSONObject -> v.optString("label").ifEmpty { v.optString("title") }.take(80).let { label ->
            Spot(v.optString("id").take(60).ifEmpty { label.ifEmpty { "$i" } }.take(60), label, v.optString("icon").take(200), v.optString("run").take(64), v.optBoolean("on"), v.optString("subtitle").take(80), v.optString("trailing").take(24))
        }
        else -> null
    }

    /** O que cabe no widget. O que não cabe some inteiro: nada aparece cortado ao meio. */
    class Fit(val header: Boolean, val valueSp: Float, val textLines: Int, val progress: Boolean, val chart: Boolean, val items: Int, val buttonRows: Int, val perRow: Int)

    /** Distribui a altura, do mais para o menos importante. [scale] = tamanho escolhido pela pessoa x tamanho de fonte do Android. */
    fun fit(widthDp: Int, heightDp: Int, scale: Float): Fit {
        fun sp(size: Float) = Math.ceil(size * scale * 1.35).toInt()
        var left = heightDp - 24
        fun take(dp: Int): Boolean = (left >= dp).also { if (it) left -= dp }
        val valueSp = if (heightDp < 100) 26f else 34f
        val timed = until > 0 || since > 0
        if (value.isNotEmpty()) left -= sp(valueSp)
        if (clock != null) left -= sp(30f)
        if (timed) left -= sp(26f)
        val big = value.isNotEmpty() || clock != null || timed || image.isNotEmpty()
        val perRow = ((widthDp - 24) / 72).coerceIn(1, 8)
        var rows = 0
        if (buttons.isNotEmpty()) { val wanted = (buttons.size + perRow - 1) / perRow; if (take(52) || !big) rows = 1; while (rows in 1 until wanted && take(48)) rows++ }
        val header = (title.isNotEmpty() || trailing.isNotEmpty()) && (take(maxOf(20, sp(14f))) || (!big && rows == 0))
        val bar = progress != null && take(16)
        val graph = chart.size > 1 && take(if (items.isEmpty()) 32 else 44)
        val perLine = ((widthDp - 24) / (6.5f * scale)).toInt().coerceAtLeast(8)
        val wantedLines = (text.split('\n') + lines).filter { it.isNotEmpty() }.sumOf { (it.length + perLine - 1) / perLine }.coerceAtMost(8)
        val limit = if (items.isEmpty()) wantedLines else minOf(wantedLines, lines.size + 2)
        var shownLines = 0
        while (shownLines < limit && take(sp(13f))) shownLines++
        if (shownLines == 0 && limit > 0 && !big && !header && rows == 0) shownLines = 1
        val rowDp = maxOf(48, sp(14f) + if (items.any { it.subtitle.isNotEmpty() }) sp(12f) else 0)
        val rowsOfItems = rowsThatFit(left, 0, rowDp, items.size, if (big || header || shownLines > 0) 0 else 1)
        return Fit(header, valueSp, shownLines, bar, graph, rowsOfItems, rows, perRow)
    }

    companion object {
        const val MAIN = "main"
        const val MAX_NAMES = 20
        const val MAX_CHARS = 40_000
        private val NAME = Regex("^[a-z0-9_-]{1,32}$")

        fun name(raw: String): String = raw.ifEmpty { MAIN }.also { if (!NAME.matches(it)) throw BridgeException("bad_args", "id do widget: até 32 letras minúsculas, números, _ e -") }

        /** Confere e guarda o formato antigo (`action` virou um botão) no mesmo lugar do novo. */
        fun parse(o: JSONObject, appName: String): WidgetSpec {
            name(o.optString("id"))
            if (o.toString().length > MAX_CHARS) throw BridgeException("too_large", "Conteúdo grande demais para um widget (imagens vão por image)")
            val c = JSONObject(o.toString())
            if (!c.has("title") && !c.has("image")) c.put("title", appName)
            c.optString("action").takeIf { it.isNotEmpty() }?.let { a -> c.remove("action"); if (!c.has("buttons")) c.put("buttons", JSONArray().put(JSONObject().put("id", a.take(30)).put("label", a.take(30)))) }
            return WidgetSpec(c)
        }

        /** Quantas linhas de lista cabem numa altura (dp) com o resto do conteúdo. */
        fun rowsThatFit(heightDp: Int, usedDp: Int, rowDp: Int, wanted: Int, atLeast: Int = 1): Int = ((heightDp - usedDp) / rowDp).coerceIn(if (wanted > 0) atLeast else 0, wanted.coerceAtLeast(0))
    }
}

/** O que a PESSOA escolheu para um widget que ela pôs na tela: vale por cima do estilo do app. */
class WidgetLook(val theme: String = "app", val opacity: Int = 100, val scale: Int = 100) {
    fun toJson(): JSONObject = JSONObject().put("theme", theme).put("opacity", opacity).put("scale", scale)

    companion object {
        val THEMES = listOf("app" to "Do app", "dark" to "Escuro", "light" to "Claro", "clear" to "Sem fundo")
        fun of(o: JSONObject?) = WidgetLook(o?.optString("theme")?.takeIf { t -> THEMES.any { it.first == t } } ?: "app", (o?.optInt("opacity", 100) ?: 100).coerceIn(0, 100), (o?.optInt("scale", 100) ?: 100).coerceIn(80, 150))
    }

    /** (cor do fundo com transparência, cor do texto). */
    fun colors(spec: WidgetSpec): Pair<Int, Int> {
        val (bg, fg) = when (theme) {
            "dark" -> 0xFF151923.toInt() to 0xFFE6E8EF.toInt()
            "light" -> 0xFFF7F7FB.toInt() to 0xFF16181F.toInt()
            "clear" -> 0 to (spec.color ?: 0xFFFFFFFF.toInt())
            else -> (spec.background ?: 0xFF151923.toInt()) to (spec.color ?: readable(spec.background ?: 0xFF151923.toInt()))
        }
        val alpha = ((bg ushr 24) * opacity / 100) and 0xFF
        return ((alpha shl 24) or (bg and 0xFFFFFF)) to fg
    }

    private fun readable(bg: Int): Int {
        val l = 0.299 * (bg shr 16 and 0xFF) + 0.587 * (bg shr 8 and 0xFF) + 0.114 * (bg and 0xFF)
        return if (l > 150) 0xFF16181F.toInt() else 0xFFE6E8EF.toInt()
    }
}
