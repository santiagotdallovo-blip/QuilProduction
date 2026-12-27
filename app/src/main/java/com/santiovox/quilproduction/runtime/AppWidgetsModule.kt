package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.FrameLayout
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Widgets REAIS de outros apps dentro de um app do Quil (4.5.0), como numa tela inicial: cada app do Quil tem o próprio
 * [AppWidgetHost] (id próprio, gravado), os widgets são vinculados com a autorização do Android e ficam numa camada de
 * views nativas por cima da página, nas posições (pixels CSS) que a página informa com `Quil.appWidgets.place`. Toques
 * fora dos widgets continuam indo para a página.
 *
 * Limites: a página reposiciona os widgets ela mesma (rolagem com widgets acompanha com o atraso de uma chamada da
 * ponte); só aparecem enquanto a tela do app está aberta (não na janela flutuante).
 */
object AppWidgetHosting {
    private const val PREFS = "appwidgets"
    private const val FIRST_HOST_ID = 0x5100

    class Placement(var x: Float, var y: Float, var w: Float, var h: Float, var visible: Boolean)

    private val hosts = ConcurrentHashMap<String, AppWidgetHost>()
    private val layers = ConcurrentHashMap<String, FrameLayout>()
    private val placements = ConcurrentHashMap<String, MutableMap<Int, Placement>>()
    private val views = ConcurrentHashMap<Int, AppWidgetHostView>()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Id de host estável e único por app (gravado na primeira vez). */
    @Synchronized
    fun hostId(c: Context, appId: String): Int {
        val p = prefs(c)
        p.getInt("host:$appId", -1).takeIf { it >= 0 }?.let { return it }
        val next = p.getInt("nextHost", FIRST_HOST_ID)
        p.edit().putInt("host:$appId", next).putInt("nextHost", next + 1).apply()
        return next
    }

    fun host(c: Context, appId: String): AppWidgetHost =
        hosts.getOrPut(appId) { AppWidgetHost(c.applicationContext, hostId(c, appId)) }

    /** Widgets deste app: [{widgetId, provider}]. */
    fun saved(c: Context, appId: String): List<JSONObject> = runCatching {
        val a = JSONArray(prefs(c).getString("ids:$appId", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    fun save(c: Context, appId: String, list: List<JSONObject>) {
        prefs(c).edit().putString("ids:$appId", JSONArray(list).toString()).apply()
    }

    fun owns(c: Context, appId: String, widgetId: Int) = saved(c, appId).any { it.optInt("widgetId") == widgetId }

    /** A tela do app criou a camada (por cima do WebView). Só na thread principal. */
    fun attach(c: Context, appId: String, layer: FrameLayout) {
        layers[appId] = layer
        if (saved(c, appId).isNotEmpty()) runCatching { host(c, appId).startListening() }
        placements[appId]?.forEach { (id, pl) -> show(c, appId, id, pl) }
    }

    /** A tela saiu. Só na thread principal. */
    fun detach(c: Context, appId: String, layer: FrameLayout) {
        if (layers[appId] !== layer) return
        layers.remove(appId)
        layer.removeAllViews()
        placements[appId]?.keys?.forEach { views.remove(it) }
        runCatching { hosts[appId]?.stopListening() }
    }

    private fun show(c: Context, appId: String, widgetId: Int, pl: Placement) {
        val layer = layers[appId] ?: return
        val awm = AppWidgetManager.getInstance(c)
        val info = awm.getAppWidgetInfo(widgetId) ?: return
        val view = views[widgetId]?.takeIf { it.parent === layer } ?: host(c, appId).createView(layer.context, widgetId, info).also {
            views[widgetId] = it
            layer.addView(it)
        }
        val d = layer.resources.displayMetrics.density
        val lp = FrameLayout.LayoutParams((pl.w * d).toInt().coerceAtLeast(1), (pl.h * d).toInt().coerceAtLeast(1))
        view.layoutParams = lp
        view.translationX = pl.x * d
        view.translationY = pl.y * d
        view.visibility = if (pl.visible) View.VISIBLE else View.GONE
        // o widget se adapta ao tamanho dado (em dp)
        if (Build.VERSION.SDK_INT >= 31) {
            view.updateAppWidgetSize(Bundle(), listOf(SizeF(pl.w, pl.h)))
        } else {
            @Suppress("DEPRECATION")
            view.updateAppWidgetSize(null, pl.w.toInt(), pl.h.toInt(), pl.w.toInt(), pl.h.toInt())
        }
    }

    fun place(c: Context, appId: String, widgetId: Int, pl: Placement) {
        placements.getOrPut(appId) { ConcurrentHashMap() }[widgetId] = pl
        show(c, appId, widgetId, pl)
    }

    /** Para testes: a view nativa de um widget na tela, se houver. */
    @androidx.annotation.VisibleForTesting
    fun viewFor(widgetId: Int): View? = views[widgetId]

    fun removeView(appId: String, widgetId: Int) {
        placements[appId]?.remove(widgetId)
        views.remove(widgetId)?.let { v -> (v.parent as? FrameLayout)?.removeView(v) }
    }

    /** `widgets.host` revogada: some da tela (os vínculos ficam até o app ser removido ou o widget, retirado). */
    fun hideApp(appId: String) {
        val ids = placements.remove(appId)?.keys.orEmpty()
        android.os.Handler(android.os.Looper.getMainLooper()).post { ids.forEach { id -> views.remove(id)?.let { v -> (v.parent as? FrameLayout)?.removeView(v) } } }
    }

    /** App removido: apaga o host (e todos os widgets dele) e o que foi gravado. */
    fun removeApp(c: Context, appId: String) {
        hideApp(appId)
        runCatching { (hosts.remove(appId) ?: AppWidgetHost(c.applicationContext, hostId(c, appId))).deleteHost() }
        prefs(c).edit().remove("ids:$appId").remove("host:$appId").apply()
    }

    fun providerJson(c: Context, info: AppWidgetProviderInfo): JSONObject {
        val pm = c.packageManager
        val app = runCatching { @Suppress("DEPRECATION") pm.getApplicationLabel(pm.getApplicationInfo(info.provider.packageName, 0)).toString() }
            .getOrElse { info.provider.packageName }
        val d = c.resources.displayMetrics.density
        return JSONObject()
            .put("provider", info.provider.flattenToString())
            .put("label", info.loadLabel(pm))
            .put("app", app)
            .put("minWidth", (info.minWidth / d).toInt())
            .put("minHeight", (info.minHeight / d).toInt())
            .put("resizable", info.resizeMode != AppWidgetProviderInfo.RESIZE_NONE)
            .put("configurable", info.configure != null)
    }
}

object AppWidgetsModule {
    private fun activity(ctx: BridgeContext): RunnerActivity =
        ctx.services.host.hostActivity as? RunnerActivity ?: throw BridgeException("unavailable_floating", "Widgets precisam da tela do app aberta (não na janela flutuante)")

    /** Widgets de OUTROS apps: o do próprio Quil mostra o conteúdo de outro app do Quil (um app não hospeda outro). */
    private fun hostable(c: Context): List<AppWidgetProviderInfo> =
        AppWidgetManager.getInstance(c).installedProviders.filter { it.provider.packageName != c.packageName }

    private fun widgetId(ctx: BridgeContext, p: JSONObject): Int {
        val id = p.optInt("widgetId", -1)
        if (id < 0 || !AppWidgetHosting.owns(ctx.services.context, ctx.app.id, id)) throw BridgeException("not_found", "Widget deste app não encontrado")
        return id
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["appWidgets.providers"] = BridgeMethod(QuilPermission.WIDGETS_HOST) { ctx, _ ->
            val c = ctx.services.context
            val list = withContext(Dispatchers.IO) {
                hostable(c).sortedBy { it.loadLabel(c.packageManager).lowercase() }.map { AppWidgetHosting.providerJson(c, it) }
            }
            ctx.audit("widgets.host", "lista de widgets (${list.size})")
            JSONObject().put("providers", JSONArray(list))
        }

        // Vincula um widget: o Android pergunta ao usuário (a menos que ele já tenha permitido sempre para o Quil) e, se o
        // widget tiver tela de configuração, ela abre.
        m["appWidgets.add"] = BridgeMethod(QuilPermission.WIDGETS_HOST) { ctx, p ->
            val c = ctx.services.context
            val act = activity(ctx)
            val awm = AppWidgetManager.getInstance(c)
            val provider = ComponentName.unflattenFromString(p.optString("provider", ""))
                ?.takeIf { cn -> hostable(c).any { it.provider == cn } }
                ?: throw BridgeException("not_found", "Widget não instalado")
            val host = AppWidgetHosting.host(c, ctx.app.id)
            val id = host.allocateAppWidgetId()
            var ok = awm.bindAppWidgetIdIfAllowed(id, provider)
            if (!ok) {
                val r = ctx.services.host.startForResult(
                    Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider),
                )
                ok = r.resultCode == Activity.RESULT_OK
            }
            if (!ok) {
                host.deleteAppWidgetId(id)
                throw BridgeException("cancelled", "O usuário não autorizou o widget")
            }
            val info = awm.getAppWidgetInfo(id)
            if (info?.configure != null && !p.optBoolean("skipConfigure", false)) {
                val configured = act.configureAppWidget(host, id)
                if (!configured) {
                    host.deleteAppWidgetId(id)
                    throw BridgeException("cancelled", "Configuração do widget cancelada")
                }
            }
            AppWidgetHosting.save(c, ctx.app.id, AppWidgetHosting.saved(c, ctx.app.id) + JSONObject().put("widgetId", id).put("provider", provider.flattenToString()))
            runCatching { host.startListening() }
            ctx.audit("widgets.host", "widget adicionado: ${provider.flattenToShortString()}")
            JSONObject().put("widgetId", id).put("info", info?.let { AppWidgetHosting.providerJson(c, it) } ?: JSONObject.NULL)
        }

        // Posição e tamanho em pixels CSS da página (o mesmo de getBoundingClientRect()).
        m["appWidgets.place"] = BridgeMethod(QuilPermission.WIDGETS_HOST) { ctx, p ->
            val id = widgetId(ctx, p)
            activity(ctx)
            val pl = AppWidgetHosting.Placement(
                p.optDouble("x", 0.0).toFloat(), p.optDouble("y", 0.0).toFloat(),
                p.optDouble("width", 0.0).toFloat().coerceIn(8f, 4000f), p.optDouble("height", 0.0).toFloat().coerceIn(8f, 4000f),
                p.optBoolean("visible", true),
            )
            withContext(Dispatchers.Main) { AppWidgetHosting.place(ctx.services.context, ctx.app.id, id, pl) }
            JSONObject()
        }

        m["appWidgets.list"] = BridgeMethod(QuilPermission.WIDGETS_HOST) { ctx, _ ->
            val c = ctx.services.context
            val awm = AppWidgetManager.getInstance(c)
            JSONObject().put("widgets", JSONArray(AppWidgetHosting.saved(c, ctx.app.id).map { s ->
                val info = awm.getAppWidgetInfo(s.optInt("widgetId"))
                JSONObject().put("widgetId", s.optInt("widgetId")).put("provider", s.optString("provider"))
                    .put("available", info != null).put("info", info?.let { AppWidgetHosting.providerJson(c, it) } ?: JSONObject.NULL)
            }))
        }

        m["appWidgets.remove"] = BridgeMethod(QuilPermission.WIDGETS_HOST) { ctx, p ->
            val c = ctx.services.context
            val id = widgetId(ctx, p)
            withContext(Dispatchers.Main) { AppWidgetHosting.removeView(ctx.app.id, id) }
            AppWidgetHosting.host(c, ctx.app.id).deleteAppWidgetId(id)
            AppWidgetHosting.save(c, ctx.app.id, AppWidgetHosting.saved(c, ctx.app.id).filter { it.optInt("widgetId") != id })
            ctx.audit("widgets.host", "widget retirado")
            JSONObject().put("removed", true)
        }
    }
}
