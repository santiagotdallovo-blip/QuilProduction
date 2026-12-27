package com.santiovox.quilproduction.runtime

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.santiovox.quilproduction.MainActivity
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Widgets dos apps do Quil (V5 M-13). Um app publica quantos widgets quiser (cada um com um `id`), e a pessoa põe cada um na tela quantas vezes
 * quiser, com o próprio visual ([WidgetLook]). O conteúdo e a ligação "widget da tela -> app + id" ficam nas preferências do Quil.
 */
object WidgetStore {
    private fun prefs(c: Context) = c.getSharedPreferences("quil-widgets", Context.MODE_PRIVATE)
    private fun key(appId: String, name: String) = if (name == WidgetSpec.MAIN) "content_$appId" else "content_$appId/$name"

    fun content(c: Context, appId: String, name: String = WidgetSpec.MAIN): JSONObject? = prefs(c).getString(key(appId, name), null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    fun setContent(c: Context, appId: String, name: String, content: JSONObject?) {
        prefs(c).edit().apply { if (content == null) remove(key(appId, name)) else putString(key(appId, name), content.toString()) }.apply()
    }

    /** Os widgets que este app publicou, com o principal na frente. */
    fun names(c: Context, appId: String): List<String> = prefs(c).all.keys.mapNotNull { k ->
        when { k == "content_$appId" -> WidgetSpec.MAIN; k.startsWith("content_$appId/") -> k.substringAfter('/'); else -> null }
    }.sortedWith(compareBy({ it != WidgetSpec.MAIN }, { it }))

    fun appOf(c: Context, widget: Int): String? = prefs(c).getString("widget_$widget", null)
    fun nameOf(c: Context, widget: Int): String = prefs(c).getString("name_$widget", null) ?: WidgetSpec.MAIN
    fun bind(c: Context, widget: Int, appId: String, name: String) = prefs(c).edit().putString("widget_$widget", appId).putString("name_$widget", name).apply()
    fun unbind(c: Context, widget: Int) = prefs(c).edit().remove("widget_$widget").remove("name_$widget").remove("look_$widget").apply()
    fun look(c: Context, widget: Int) = WidgetLook.of(prefs(c).getString("look_$widget", null)?.let { runCatching { JSONObject(it) }.getOrNull() })
    fun setLook(c: Context, widget: Int, look: WidgetLook) = prefs(c).edit().putString("look_$widget", look.toJson().toString()).apply()

    val PROVIDERS: List<Pair<String, Class<out AppWidgetProvider>>> = listOf("medium" to QuilWidgetProvider::class.java, "small" to QuilWidgetSmall::class.java, "large" to QuilWidgetLarge::class.java)

    /** Todos os widgets do Quil que estão na tela. */
    fun placed(c: Context): List<Int> = AppWidgetManager.getInstance(c).let { m -> PROVIDERS.flatMap { m.getAppWidgetIds(ComponentName(c, it.second)).toList() } }
    fun widgetsOf(c: Context, appId: String, name: String? = null): List<Int> = placed(c).filter { appOf(c, it) == appId && (name == null || nameOf(c, it) == name) }

    /** Publica o conteúdo e redesenha as cópias dele na tela. Devolve quantas são. */
    fun publish(c: Context, appId: String, spec: WidgetSpec): Int {
        val known = names(c, appId)
        if (spec.name !in known && known.size >= WidgetSpec.MAX_NAMES) throw BridgeException("limit_reached", "Até ${WidgetSpec.MAX_NAMES} widgets diferentes por app")
        setContent(c, appId, spec.name, spec.json)
        return widgetsOf(c, appId, spec.name).onEach { render(c, it) }.size
    }

    fun render(c: Context, id: Int) = AppWidgetManager.getInstance(c).updateAppWidget(id, build(c, appOf(c, id), nameOf(c, id), look(c, id), id, size(c, id)))

    /** Tamanho atual em dp: o Android manda os dois (retrato e paisagem). */
    private fun size(c: Context, id: Int): Pair<Int, Int> {
        val o = AppWidgetManager.getInstance(c).getAppWidgetOptions(id) ?: Bundle()
        val portrait = c.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val w = o.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val h = o.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        return (if (w > 0) w else 180) to (if (h > 0) h else 110)
    }

    /** O desenho do widget. [widget] = 0 numa prévia (os toques abrem o app do mesmo jeito). */
    fun build(c: Context, appId: String?, name: String, look: WidgetLook, widget: Int, sizeDp: Pair<Int, Int>): RemoteViews {
        val v = RemoteViews(c.packageName, R.layout.widget_quil)
        val stored = appId?.let { content(c, it, name) }
        val s = WidgetSpec(stored ?: JSONObject().put("title", if (appId == null) "Quil" else "Sem conteúdo").put("text", if (appId == null) "Toque para escolher o que mostrar aqui." else "Abra o app para atualizar."))
        val (bg, fg) = look.colors(s)
        val fit = s.fit(sizeDp.first, sizeDp.second, look.scale / 100f * c.resources.configuration.fontScale)
        var slot = 0
        fun size(view: Int, sp: Float) = v.setTextViewTextSize(view, TypedValue.COMPLEX_UNIT_SP, sp * look.scale / 100f)
        fun show(view: Int, on: Boolean) = v.setViewVisibility(view, if (on) View.VISIBLE else View.GONE)
        fun put(view: Int, text: String, sp: Float, color: Int = fg) { show(view, text.isNotEmpty()); v.setTextViewText(view, text); v.setTextColor(view, color); size(view, sp) }

        v.setInt(R.id.widget_bg, "setColorFilter", bg or 0xFF000000.toInt())
        v.setInt(R.id.widget_bg, "setImageAlpha", bg ushr 24)
        val picture = appId?.let { bitmap(c, it, s.image, 900) }
        show(R.id.widget_image, picture != null && s.fill); show(R.id.widget_image_fit, picture != null && !s.fill)
        if (picture != null) v.setImageViewBitmap(if (s.fill) R.id.widget_image else R.id.widget_image_fit, picture)
        val soft = (fg and 0xFFFFFF) or 0xD9000000.toInt()

        put(R.id.widget_title, s.title, 14f); put(R.id.widget_trailing, s.trailing, 13f, soft)
        val icon = appId?.let { icon(c, it, s.icon) }
        show(R.id.widget_icon, icon != null); icon?.let { v.setImageViewBitmap(R.id.widget_icon, it) }
        put(R.id.widget_emoji, if (icon == null) s.icon.takeIf { '.' !in it }.orEmpty() else "", 14f)
        show(R.id.widget_header, fit.header)
        put(R.id.widget_value, s.value, fit.valueSp); put(R.id.widget_unit, s.unit, 14f, soft)
        show(R.id.widget_value_row, s.value.isNotEmpty())
        put(R.id.widget_text, (listOf(s.text) + s.lines).filter { it.isNotEmpty() }.joinToString("\n"), 13f, soft)
        show(R.id.widget_text, fit.textLines > 0); v.setInt(R.id.widget_text, "setMaxLines", fit.textLines.coerceAtLeast(1))

        // relógio e cronômetro andam sozinhos, no processo da tela inicial: não gastam bateria nem precisam do Quil vivo
        show(R.id.widget_clock, s.clock != null)
        s.clock?.let { f -> v.setCharSequence(R.id.widget_clock, "setFormat24Hour", f); v.setCharSequence(R.id.widget_clock, "setFormat12Hour", f); v.setTextColor(R.id.widget_clock, fg); size(R.id.widget_clock, 30f) }
        val timer = if (s.until > 0) s.until else s.since
        show(R.id.widget_timer, timer > 0)
        v.setChronometer(R.id.widget_timer, SystemClock.elapsedRealtime() + (timer - System.currentTimeMillis()), null, timer > 0)
        if (timer > 0) { v.setChronometerCountDown(R.id.widget_timer, s.until > 0); v.setTextColor(R.id.widget_timer, fg); size(R.id.widget_timer, 26f) }

        show(R.id.widget_chart, fit.chart)
        if (fit.chart) { v.setImageViewBitmap(R.id.widget_chart, chart(s)); v.setContentDescription(R.id.widget_chart, "Gráfico: de ${s.chart.min()} a ${s.chart.max()}, agora ${s.chart.last()}") }
        show(R.id.widget_progress, fit.progress)
        s.progress?.let { v.setProgressBar(R.id.widget_progress, 100, it, false); v.setContentDescription(R.id.widget_progress, "$it%") }

        v.removeAllViews(R.id.widget_items); v.removeAllViews(R.id.widget_buttons); v.removeAllViews(R.id.widget_hot)
        s.items.take(fit.items).forEach { i ->
            val row = RemoteViews(c.packageName, R.layout.widget_row)
            fun t(view: Int, text: String, sp: Float, color: Int) { row.setViewVisibility(view, if (text.isEmpty()) View.GONE else View.VISIBLE); row.setTextViewText(view, text); row.setTextColor(view, color); row.setTextViewTextSize(view, TypedValue.COMPLEX_UNIT_SP, sp * look.scale / 100f) }
            t(R.id.row_icon, i.icon.ifEmpty { if (i.on) "✓" else "" }, 16f, if (i.on) s.accent else fg); t(R.id.row_title, i.label, 14f, fg); t(R.id.row_subtitle, i.subtitle, 12f, soft); t(R.id.row_trailing, i.trailing, 13f, soft)
            row.setOnClickPendingIntent(R.id.row_root, tap(c, appId, widget, ++slot, i))
            v.addView(R.id.widget_items, row)
        }
        show(R.id.widget_items, fit.items > 0)
        s.buttons.take(fit.buttonRows * fit.perRow).chunked(fit.perRow).forEach { line ->
          val buttons = RemoteViews(c.packageName, R.layout.widget_button_row)
          line.forEach { b ->
            val cell = RemoteViews(c.packageName, R.layout.widget_cell)
            val back = if (b.on) s.accent else (fg and 0xFFFFFF) or 0x26000000
            cell.setInt(R.id.cell_bg, "setColorFilter", back or 0xFF000000.toInt()); cell.setInt(R.id.cell_bg, "setImageAlpha", back ushr 24)
            cell.setTextViewText(R.id.cell_label, listOf(b.icon.takeIf { '.' !in it }.orEmpty(), b.label).filter { it.isNotEmpty() }.joinToString(" "))
            cell.setTextColor(R.id.cell_label, if (b.on) 0xFF14102E.toInt() else fg)
            cell.setTextViewTextSize(R.id.cell_label, TypedValue.COMPLEX_UNIT_SP, 13f * look.scale / 100f)
            cell.setOnClickPendingIntent(R.id.cell_root, tap(c, appId, widget, ++slot, b))
            buttons.addView(R.id.button_row, cell)
          }
          v.addView(R.id.widget_buttons, buttons)
        }
        show(R.id.widget_buttons, fit.buttonRows > 0)
        val grid = s.rows > 0 && s.columns > 0
        show(R.id.widget_hot, grid)
        if (grid) for (r in 0 until s.rows) {
            val row = RemoteViews(c.packageName, R.layout.widget_hot_row)
            for (k in 0 until s.columns) {
                val cell = RemoteViews(c.packageName, R.layout.widget_hot_cell)
                val spot = s.cells.getOrNull(r * s.columns + k)
                if (spot != null) { cell.setOnClickPendingIntent(R.id.hot_cell, tap(c, appId, widget, ++slot, spot)); cell.setContentDescription(R.id.hot_cell, spot.label) } else cell.setOnClickPendingIntent(R.id.hot_cell, tap(c, appId, widget, 0, s.root))
                row.addView(R.id.hot_row, cell)
            }
            v.addView(R.id.widget_hot, row)
        }
        v.setOnClickPendingIntent(R.id.widget_root, tap(c, appId, widget, 0, s.root))
        return v
    }

    private fun chart(s: WidgetSpec): Bitmap {
        val w = 480; val h = 140; val pad = 6f
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val k = Canvas(b)
        val lo = if (s.bars) minOf(0f, s.chart.min()) else s.chart.min(); val span = (s.chart.max() - lo).takeIf { it > 0f } ?: 1f
        fun y(v: Float) = h - pad - (v - lo) / span * (h - 2 * pad)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.accent }
        if (s.bars) { val step = w.toFloat() / s.chart.size; s.chart.forEachIndexed { i, v -> k.drawRoundRect(i * step + step * .12f, y(v), (i + 1) * step - step * .12f, y(lo), 6f, 6f, p) } } else {
            val line = Path(); s.chart.forEachIndexed { i, v -> val x = pad + i * (w - 2 * pad) / (s.chart.size - 1); if (i == 0) line.moveTo(x, y(v)) else line.lineTo(x, y(v)) }
            k.drawPath(Path(line).apply { lineTo(w - pad, h.toFloat()); lineTo(pad, h.toFloat()); close() }, Paint(p).apply { alpha = 50 })
            k.drawPath(line, p.apply { style = Paint.Style.STROKE; strokeWidth = 6f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
        }
        return b
    }

    // ------------------------------------------------------------------ imagens

    private fun folder(c: Context, appId: String) = File(c.filesDir, "widget-imagens/$appId")

    /** Imagem mandada pela página (desenho num canvas, por exemplo): vira um arquivo, não cabe nas preferências. */
    fun saveImage(c: Context, appId: String, name: String, bytes: ByteArray): String {
        if (bytes.size > 4 * 1024 * 1024) throw BridgeException("too_large", "Imagem grande demais (máx. 4 MB)")
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) throw BridgeException("bad_args", "image: PNG, JPEG ou WebP")
        folder(c, appId).mkdirs()
        File(folder(c, appId), name).writeBytes(bytes)
        return "@$name"
    }

    private fun icon(c: Context, appId: String, path: String): Bitmap? = when { path.isEmpty() -> bitmap(c.container.repository.iconFile(appId), 96); '.' in path -> bitmap(c, appId, path, 96); else -> null }

    private fun bitmap(c: Context, appId: String, path: String, max: Int): Bitmap? = when {
        path.isEmpty() -> null
        path.startsWith("@") -> bitmap(File(folder(c, appId), path.drop(1)), max)
        else -> { val r = c.container.repository; bitmap(PathResolver.resolve(r.dataDir(appId), path) ?: PathResolver.resolve(r.wwwDir(appId), path), max) }
    }

    /** Reduz ao decodificar: o Android recusa o widget cujas imagens passem de uma tela e meia de memória. */
    private fun bitmap(f: File?, max: Int): Bitmap? {
        if (f?.isFile != true) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > max * 2) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        val b = BitmapFactory.decodeFile(f.path, o) ?: return null
        val k = max.toFloat() / maxOf(b.width, b.height)
        return if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
    }

    // ------------------------------------------------------------------ toques

    private fun tap(c: Context, appId: String?, widget: Int, slot: Int, spot: WidgetSpec.Spot): PendingIntent {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val code = widget * 64 + slot
        if (appId == null) return PendingIntent.getActivity(c, code, com.santiovox.quilproduction.WidgetConfigActivity.intent(c, widget), flags)
        if (spot.run.isNotEmpty()) return PendingIntent.getBroadcast(c, code, Intent(c, WidgetTapReceiver::class.java).setData(Uri.parse("quil-widget://run/$appId")).putExtra("job", spot.run).putExtra("action", spot.id), flags)
        val intent = Intent(c, RunnerActivity.activityFor(c, appId)).setData(Uri.parse("quil://app/$appId")).putExtra(RunnerActivity.EXTRA_LAUNCH_ACTION, spot.id).addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        return PendingIntent.getActivity(c, code, intent, flags)
    }

    /** Permissão revogada ou app removido: apaga o conteúdo e atualiza os widgets dele. */
    fun clearApp(c: Context, appId: String, unbind: Boolean) {
        val ids = widgetsOf(c, appId)
        names(c, appId).forEach { setContent(c, appId, it, null) }
        folder(c, appId).wipe()
        if (unbind) ids.forEach { unbind(c, it) }
        ids.forEach { render(c, it) }
    }

    fun pin(c: Context, appId: String, name: String, size: String): Boolean {
        val manager = AppWidgetManager.getInstance(c)
        if (!manager.isRequestPinAppWidgetSupported) throw BridgeException("unsupported", "Este launcher não permite fixar widgets")
        val provider = PROVIDERS.firstOrNull { it.first == size }?.second ?: throw BridgeException("bad_args", "size: small, medium ou large")
        val callback = PendingIntent.getBroadcast(
            c, 0, Intent(c, WidgetPinReceiver::class.java).setData(Uri.parse("quil-widget://pin/$appId/$name")),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, // o launcher preenche o id do widget
        )
        val extras = Bundle().apply { putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, build(c, appId, name, WidgetLook(), 0, 180 to 110)) }
        return manager.requestPinAppWidget(ComponentName(c, provider), extras, callback)
    }
}

open class QuilWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = appWidgetIds.forEach { WidgetStore.render(context, it) }
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) = WidgetStore.render(context, appWidgetId)
    override fun onDeleted(context: Context, appWidgetIds: IntArray) = appWidgetIds.forEach { WidgetStore.unbind(context, it) }
}

class QuilWidgetSmall : QuilWidgetProvider()
class QuilWidgetLarge : QuilWidgetProvider()

/** O Android confirmou que o widget foi fixado: liga o widget ao app que pediu. */
class WidgetPinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val path = intent.data?.pathSegments ?: return
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID || path.isEmpty()) return
        WidgetStore.bind(context, id, path[0], path.getOrNull(1) ?: WidgetSpec.MAIN)
        WidgetStore.render(context, id)
    }
}

/** Toque num botão com `run`: roda o agendamento do app agora, sem abrir tela nenhuma. */
class WidgetTapReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appId = intent.data?.lastPathSegment ?: return
        val job = intent.getStringExtra("job") ?: return
        val pending = goAsync()
        val c = context.applicationContext
        c.container.appScope.launch { try { Scheduler.runNow(c, appId, job, intent.getStringExtra("action").orEmpty()) } finally { pending.finish() } }
    }
}

object WidgetsModule {
    fun register(m: MutableMap<String, BridgeMethod>) {
        m["widgets.update"] = BridgeMethod(QuilPermission.WIDGETS) { ctx, p ->
            val c = ctx.services.context
            val content = JSONObject(p.toString())
            val name = WidgetSpec.name(content.optString("id"))
            content.optString("imageData").takeIf { it.isNotEmpty() }?.let { b64 ->
                content.put("image", WidgetStore.saveImage(c, ctx.app.id, name, runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: throw BridgeException("bad_args", "imageData: base64 inválido")))
            }
            content.remove("imageData")
            JSONObject().put("widgets", WidgetStore.publish(c, ctx.app.id, WidgetSpec.parse(content, ctx.app.name)))
        }
        m["widgets.pin"] = BridgeMethod(QuilPermission.WIDGETS) { ctx, p ->
            JSONObject().put("requested", WidgetStore.pin(ctx.services.context, ctx.app.id, WidgetSpec.name(p.optString("id")), p.optString("size", "medium")))
        }
        m["widgets.info"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val ids = WidgetStore.widgetsOf(c, ctx.app.id)
            JSONObject().put("pinSupported", AppWidgetManager.getInstance(c).isRequestPinAppWidgetSupported).put("widgets", ids.size)
                .put("published", JSONArray(WidgetStore.names(c, ctx.app.id)))
                .put("placed", JSONArray(ids.map { JSONObject().put("id", WidgetStore.nameOf(c, it)).put("widget", it) }))
        }
        m["widgets.clear"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val name = p.optString("id")
            if (name.isEmpty()) WidgetStore.clearApp(c, ctx.app.id, unbind = false) else {
                WidgetStore.setContent(c, ctx.app.id, WidgetSpec.name(name), null)
                WidgetStore.widgetsOf(c, ctx.app.id, name).forEach { WidgetStore.render(c, it) }
            }
            JSONObject()
        }
    }
}
