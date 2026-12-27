package com.santiovox.quilproduction.runtime

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Elementos de apps do Quil sobre outros apps (permissão `overlay.elements` + "Exibir sobre outros apps").
 *
 * Cada elemento é uma janela do tamanho do que mostra: fora dela o toque é do app de baixo. O processo fica vivo pelo serviço de segundo plano
 * (notificação fixa com os nomes e Parar). Segurar um elemento nativo mostra de quem ele é, com Abrir e Fechar. Tudo roda na thread principal.
 */
object OverlayController {
    const val MAX_PER_APP = 6
    private const val MAX_TOTAL = 12

    private class Item(val app: AppEntity, var spec: OverlaySpec, val view: View, val params: WindowManager.LayoutParams, val session: PageSession?, val parent: String?) {
        val key get() = "${app.id}/${spec.id}"
        var refresh: (animate: Boolean) -> Unit = {}
        var animator: ValueAnimator? = null
        var ticker: Runnable? = null
        var expanded = false
        var identity = false
    }

    private val items = LinkedHashMap<String, Item>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(String, JSONObject) -> Unit>>()
    private val main = Handler(Looper.getMainLooper())
    private var watching = false

    fun listen(appId: String, fn: (String, JSONObject) -> Unit): java.io.Closeable {
        listeners.getOrPut(appId) { CopyOnWriteArrayList() }.add(fn)
        return java.io.Closeable { listeners[appId]?.remove(fn) }
    }

    private fun emit(c: Context, item: Item, type: String, data: JSONObject = JSONObject(), needsApp: Boolean = false) {
        data.put("id", item.spec.id)
        val l = listeners[item.app.id]
        if (!l.isNullOrEmpty()) l.forEach { it("overlay.$type", data) }
        else if (needsApp) { // o app está fechado: abre e entrega a ação
            LaunchActions.deliver(item.app.id, "overlay:${item.spec.id}" + data.optString("button").let { if (it.isEmpty()) "" else ":$it" })
            openApp(c, item.app)
        }
    }

    private fun openApp(c: Context, app: AppEntity) = runCatching { c.startActivity(RunnerActivity.intent(c, app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    private fun wm(c: Context) = c.getSystemService(WindowManager::class.java)
    private fun screen(c: Context): Rect = if (Build.VERSION.SDK_INT >= 30) wm(c).currentWindowMetrics.bounds else @Suppress("DEPRECATION") android.graphics.Point().also { wm(c).defaultDisplay.getRealSize(it) }.let { Rect(0, 0, it.x, it.y) }

    fun list(appId: String): JSONArray = JSONArray(items.values.filter { it.app.id == appId }.map { describe(it) })

    private fun describe(i: Item): JSONObject {
        val at = IntArray(2).also { i.view.getLocationOnScreen(it) }
        val d = i.view.resources.displayMetrics.density
        return JSONObject().put("id", i.spec.id).put("kind", i.spec.kind).put("expanded", i.expanded).put("persist", i.spec.persist).put("touchable", i.spec.touchable)
            .put("x", (at[0] / d).toInt()).put("y", (at[1] / d).toInt()).put("width", (i.params.width / d).toInt()).put("height", (i.params.height / d).toInt()).put("opacity", Math.round(i.params.alpha * 100) / 100.0)
    }

    fun has(appId: String, id: String) = "$appId/$id" in items

    /** Mostra (ou troca) um elemento. Lança [BridgeException] com o motivo. */
    fun show(context: Context, app: AppEntity, spec: OverlaySpec, parent: String? = null): JSONObject {
        val c = context.applicationContext
        val old = items["${app.id}/${spec.id}"]
        if (old != null && old.spec.kind == spec.kind && spec.kind != "web") { old.spec = spec; old.expanded = spec.expanded; old.refresh(true); return describe(old) }
        if (old != null) close(c, app.id, spec.id)
        if (items.values.count { it.app.id == app.id } >= MAX_PER_APP) throw BridgeException("limit_reached", "Elementos demais: até $MAX_PER_APP por app")
        if (items.size >= MAX_TOTAL) throw BridgeException("limit_reached", "Já há elementos demais na tela")
        if (!c.container.keeper.acquire("${app.id}:overlay", app.name + " (na tela)")) throw BridgeException("not_allowed", "O Android só deixa começar com o app aberto na tela")
        try {
            val item = build(c, app, spec, parent)
            items[item.key] = item
            wm(c).addView(item.view, item.params); com.santiovox.quilproduction.window.Uncovered.track(item.view)
            item.refresh(false)
            watch(c)
            if (spec.kind == "hud") tick(c, item)
            c.container.audit.log(app.id, "overlay", "mostrou ${spec.kind} «${spec.id}»")
            return describe(item)
        } catch (e: WindowManager.BadTokenException) {
            items.remove("${app.id}/${spec.id}")?.session?.destroy()
            release(c, app.id)
            throw BridgeException("android_special_permission_needed", "O Android não deixou mostrar o elemento: confira \"Exibir sobre outros apps\"", "overlay")
        }
    }

    fun update(c: Context, appId: String, id: String, change: JSONObject): JSONObject {
        val i = items["$appId/$id"] ?: throw BridgeException("not_found", "O elemento «$id» não está na tela")
        i.spec = i.spec.merge(change)
        if (change.has("expanded")) i.expanded = i.spec.expanded
        i.refresh(true)
        return describe(i)
    }

    fun close(context: Context, appId: String, id: String, reason: String = "app"): Boolean {
        val c = context.applicationContext
        val i = items.remove("$appId/$id") ?: return false
        i.animator?.cancel()
        i.ticker?.let { main.removeCallbacks(it) }
        com.santiovox.quilproduction.window.Uncovered.untrack(i.view); runCatching { wm(c).removeViewImmediate(i.view) }
        i.session?.destroy()
        items.values.filter { it.app.id == appId && it.parent == id }.map { it.spec.id }.forEach { close(c, appId, it, reason) }
        listeners[appId]?.forEach { it("overlay.closed", JSONObject().put("id", id).put("reason", reason)) }
        release(c, appId)
        return true
    }

    private fun release(c: Context, appId: String) {
        if (items.values.none { it.app.id == appId }) c.container.keeper.release("$appId:overlay")
    }

    fun closeApp(c: Context, appId: String, reason: String = "revoked") = onMain {
        items.values.filter { it.app.id == appId }.map { it.spec.id }.forEach { close(c, appId, it, reason) }
    }

    fun closeTemporary(c: Context, appId: String, ids: Set<String>) = onMain {
        items.values.filter { it.app.id == appId && it.spec.id in ids && !it.spec.persist }.map { it.spec.id }.forEach { close(c, appId, it, "app_closed") }
    }

    fun closeAll(c: Context, reason: String = "user") = onMain { items.values.map { it.app.id to it.spec.id }.forEach { (a, i) -> close(c, a, i, reason) } }

    private fun onMain(f: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) f() else main.post(f) }

    /** Girar, dobrar, dividir a tela: refaz tamanhos e posições. */
    private fun watch(c: Context) {
        if (watching) return
        watching = true
        c.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) { main.post { items.values.toList().forEach { it.refresh(false) } } }
            @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
        })
    }

    // ------------------------------------------------------------------ janelas

    private fun gravityOf(g: String) = when (g) {
        "top" -> Gravity.TOP or Gravity.CENTER_HORIZONTAL; "bottom" -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        "left" -> Gravity.START or Gravity.CENTER_VERTICAL; "right" -> Gravity.END or Gravity.CENTER_VERTICAL
        "top-left" -> Gravity.TOP or Gravity.START; "top-right" -> Gravity.TOP or Gravity.END
        "bottom-left" -> Gravity.BOTTOM or Gravity.START; "bottom-right" -> Gravity.BOTTOM or Gravity.END
        else -> Gravity.CENTER
    }

    private fun build(c: Context, app: AppEntity, spec: OverlaySpec, parent: String?): Item {
        val themed = ContextThemeWrapper(c, R.style.Theme_App)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; title = "Quil: ${app.name}" }
        if (!spec.touchable) lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (Build.VERSION.SDK_INT >= 28 && spec.kind == "filter") lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        return when (spec.kind) {
            "web" -> web(themed, app, spec, lp, parent)
            "filter" -> Item(app, spec, View(themed).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, lp, null, parent).also { i ->
                i.refresh = { i.view.setBackgroundColor(i.spec.color); val s = screen(c); place(c, i, s.width(), s.height(), 0, 0, false) }
            }
            else -> native(themed, app, spec, lp, parent)
        }
    }

    /** Posição pela gravidade e pelo deslocamento, sempre dentro da tela; com [animate], a janela cresce ou encolhe até lá. */
    private fun place(c: Context, i: Item, w: Int, h: Int, x: Int, y: Int, animate: Boolean) {
        i.params.alpha = i.spec.opacity
        i.animator?.cancel()
        val p = i.params
        val from = intArrayOf(p.width, p.height, p.x, p.y)
        fun apply(f: Float) {
            p.width = (from[0] + (w - from[0]) * f).toInt().coerceAtLeast(1); p.height = (from[1] + (h - from[1]) * f).toInt().coerceAtLeast(1)
            p.x = (from[2] + (x - from[2]) * f).toInt(); p.y = (from[3] + (y - from[3]) * f).toInt()
            if (i.view.isAttachedToWindow) runCatching { wm(c).updateViewLayout(i.view, p) }
        }
        if (!animate || from[0] <= 0 || (from[0] == w && from[1] == h)) return apply(1f)
        // a escala de animação do Android (0 = sem animações) já vale para o ValueAnimator
        i.animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280; interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { apply(it.animatedValue as Float) }
            start()
        }
    }

    private fun anchor(c: Context, spec: OverlaySpec, w: Int, h: Int, stack: Int): Pair<Int, Int> {
        val s = screen(c)
        val d = c.resources.displayMetrics.density
        val top = statusBar(c)
        val g = gravityOf(spec.gravity)
        val out = Rect()
        Gravity.apply(g, w, h, Rect(0, top, s.width(), s.height() - navBar(c)), (spec.x * d).toInt(), (spec.y * d).toInt() + if (g and Gravity.TOP == Gravity.TOP) stack else 0, out, View.LAYOUT_DIRECTION_LTR)
        return out.left.coerceIn(0, maxOf(0, s.width() - w)) to out.top.coerceIn(0, maxOf(0, s.height() - h))
    }

    @SuppressLint("InternalInsetResource", "DiscouragedApi") // janela sem Activity antes do Android 11: não há outra forma de saber
    private fun bar(c: Context, name: String): Int = c.resources.getIdentifier(name, "dimen", "android").let { if (it > 0) c.resources.getDimensionPixelSize(it) else 0 }
    private fun statusBar(c: Context): Int = if (Build.VERSION.SDK_INT >= 30) wm(c).currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()).top else bar(c, "status_bar_height")
    private fun navBar(c: Context): Int = if (Build.VERSION.SDK_INT >= 30) wm(c).currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars()).bottom else bar(c, "navigation_bar_height")

    private fun icon(c: Context, app: AppEntity, name: String): Bitmap? {
        val repo = c.container.repository
        val f = if (name.isEmpty()) repo.iconFile(app.id) else PathResolver.resolve(repo.dataDir(app.id), name) ?: PathResolver.resolve(repo.wwwDir(app.id), name)
        return f?.takeIf { it.isFile }?.let { decode(it) }
    }

    private fun decode(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 256) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(f.path, o)
    }

    // ------------------------------------------------------------------ ilha, bolha, alça e informações (views nativas)

    private fun native(c: Context, app: AppEntity, spec: OverlaySpec, lp: WindowManager.LayoutParams, parent: String?): Item {
        val d = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
        val item = Item(app, spec, root, lp, null, parent)
        item.expanded = spec.expanded
        var moved: Pair<Int, Int>? = null
        val collapse = Runnable { if (item.expanded) { item.expanded = false; item.refresh(true); emit(c, item, "collapse") } }

        fun label(text: String, size: Float, bold: Boolean = false, color: Int) = TextView(c).apply {
            this.text = text; textSize = size; setTextColor(color); maxLines = if (bold) 1 else 3; ellipsize = TextUtils.TruncateAt.END
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        fun picture(s: OverlaySpec, size: Int): View {
            val image = icon(c, app, if (s.icon.contains('.')) s.icon else "").takeIf { s.icon.isEmpty() || s.icon.contains('.') }
            return if (image != null) ImageView(c).apply { setImageBitmap(image); scaleType = ImageView.ScaleType.CENTER_CROP; layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)) }
            else TextView(c).apply { text = s.icon.ifEmpty { app.name.take(1) }; textSize = size * 0.6f; gravity = Gravity.CENTER; setTextColor(s.color); layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)) }
        }
        fun timer(s: OverlaySpec): View? {
            val at = if (s.until > 0) s.until else s.since
            if (at <= 0) return null
            return Chronometer(c).apply { isCountDown = s.until > 0; base = SystemClock.elapsedRealtime() + (at - System.currentTimeMillis()); textSize = 13f; setTextColor(s.color); start() }
        }
        fun button(text: String, onClick: () -> Unit) = Button(c, null, android.R.attr.borderlessButtonStyle).apply {
            this.text = text; isAllCaps = false; textSize = 13f; setTextColor(item.spec.color); minHeight = dp(48); minWidth = dp(48); minimumWidth = dp(48); setPadding(dp(10), 0, dp(10), 0)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x44FFFFFF), GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(item.spec.color and 0x00FFFFFF or 0x22000000) }, null)
            setOnClickListener { onClick() }
        }

        item.refresh = refresh@{ animate ->
            val s = item.spec
            root.removeAllViews()
            root.background = GradientDrawable().apply { setColor(s.background); cornerRadius = s.radius * d; if (s.kind == "edge") setColor(s.color) }
            root.contentDescription = null
            when (s.kind) {
                "edge" -> root.addView(View(c), LinearLayout.LayoutParams(dp(8), s.px(s.height, screen(c).height(), d, 96)))
                "hud" -> {
                    root.setPadding(dp(8), dp(4), dp(8), dp(4))
                    (s.lines + s.live.map { live(c, it) }).forEach { root.addView(label(it, 11f, color = s.color).apply { typeface = android.graphics.Typeface.MONOSPACE; maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) }
                }
                "bubble" -> root.addView(FrameLayout(c).apply {
                    val size = s.px(s.width, screen(c).width(), d, 56)
                    addView(picture(s, (size / d * 0.7f).toInt()), FrameLayout.LayoutParams((size * 0.7f).toInt(), (size * 0.7f).toInt(), Gravity.CENTER))
                    if (s.badge.isNotEmpty()) addView(label(s.badge, 11f, true, 0xFFFFFFFF.toInt()).apply { gravity = Gravity.CENTER; minWidth = dp(18); background = GradientDrawable().apply { setColor(0xFFD93025.toInt()); cornerRadius = dp(9).toFloat() } }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(18), Gravity.TOP or Gravity.END))
                    layoutParams = LinearLayout.LayoutParams(size, size)
                })
                else -> if (!item.expanded) root.addView(LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48); setPadding(dp(12), dp(6), dp(14), dp(6))
                    addView(picture(s, 24))
                    addView(label(s.title.ifEmpty { s.body }, 14f, true, s.color).apply { maxWidth = dp(180) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8); marginEnd = dp(8) })
                    (timer(s) ?: if (s.trailing.isNotEmpty()) label(s.trailing, 13f, color = s.color) else if (s.progress in 0..100) label("${s.progress}%", 13f, color = s.color) else null)?.let { addView(it) }
                }) else root.addView(LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(12))
                    addView(LinearLayout(c).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(picture(s, 40))
                        addView(LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; if (s.title.isNotEmpty()) addView(label(s.title, 16f, true, s.color)); if (s.body.isNotEmpty()) addView(label(s.body, 13f, color = s.color)) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
                        (timer(s) ?: if (s.trailing.isNotEmpty()) label(s.trailing, 14f, color = s.color) else null)?.let { addView(it) }
                    })
                    if (s.progress in 0..100) addView(ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = s.progress; progressTintList = android.content.res.ColorStateList.valueOf(s.color) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)).apply { topMargin = dp(6) })
                    if (s.buttons.isNotEmpty()) addView(LinearLayout(c).apply { s.buttons.forEach { b -> addView(button(b.label) { emit(c, item, "action", JSONObject().put("button", b.id), needsApp = true) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }) } }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                }, LinearLayout.LayoutParams(s.px(s.width, screen(c).width(), d, 340).coerceAtMost(screen(c).width() - dp(16)), ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            if (item.identity) root.addView(LinearLayout(c).apply { // de quem é e como tirar da tela
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(8), dp(6))
                addView(label("${app.name} · Quil", 12f, true, s.color).apply { maxWidth = dp(140) })
                addView(button("Abrir") { openApp(c, app); item.identity = false; item.refresh(true) }); addView(button("Fechar") { close(c, app.id, item.spec.id, "user") })
            })
            if (s.touchable) root.contentDescription = listOf(app.name, s.title, s.body, s.badge).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { "Elemento de ${app.name}" }
            root.measure(View.MeasureSpec.makeMeasureSpec(screen(c).width() - dp(8), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(screen(c).height(), View.MeasureSpec.AT_MOST))
            val w = root.measuredWidth.coerceAtLeast(if (s.kind == "edge") dp(20) else 1)
            val h = root.measuredHeight
            val stack = if (s.kind == "island") items.values.takeWhile { it !== item }.filter { it.spec.kind == "island" && it.spec.gravity == s.gravity }.sumOf { it.params.height + dp(6) } else 0
            val (ax, ay) = anchor(c, s, w, h, stack)
            val at = moved?.let { it.first.coerceIn(0, maxOf(0, screen(c).width() - w)) to it.second.coerceIn(statusBar(c), maxOf(statusBar(c), screen(c).height() - h)) } ?: (ax to ay)
            place(c, item, w, h, at.first, at.second, animate)
            if (Build.VERSION.SDK_INT >= 29) root.systemGestureExclusionRects = if (s.kind == "edge") listOf(Rect(0, 0, w, h)) else emptyList()
            main.removeCallbacks(collapse)
            if (item.expanded && s.autoCollapseMs > 0) main.postDelayed(collapse, s.autoCollapseMs)
        }

        fun tapped() {
            val child = item.spec.open
            emit(c, item, "tap", JSONObject().put("expanded", item.expanded), needsApp = child == null && item.spec.kind != "island")
            when {
                child != null -> { val cs = OverlaySpec.parse(JSONObject(child.toString())); if (has(app.id, cs.id)) close(c, app.id, cs.id, "user") else runCatching { show(c, app, cs, item.spec.id) } }
                item.spec.kind == "island" -> { item.expanded = !item.expanded; item.refresh(true); emit(c, item, if (item.expanded) "expand" else "collapse") }
            }
        }
        root.isClickable = true
        root.isFocusable = true
        root.setOnClickListener { tapped() }
        root.setOnLongClickListener { item.identity = !item.identity; item.refresh(true); true }
        drag(c, item) { x, y, done ->
            if (item.spec.kind == "edge") { if (done) tapped(); return@drag }
            val s = screen(c)
            val snap = if (done && item.spec.kind == "bubble") (if (x + item.params.width / 2 < s.width() / 2) 0 else s.width() - item.params.width) else x
            moved = snap to y
            item.refresh(false)
            if (done) emit(c, item, "moved", JSONObject().put("x", (snap / d).toInt()).put("y", (y / d).toInt()))
        }
        return item
    }

    /** Arrastar sem perder o toque simples e o toque longo (que ficam com a View). */
    @SuppressLint("ClickableViewAccessibility") // toque e toque longo continuam pelo performClick da própria View
    private fun drag(c: Context, item: Item, handle: View = item.view, onDrag: (Int, Int, Boolean) -> Unit) {
        val slop = ViewConfiguration.get(c).scaledTouchSlop
        var downX = 0f; var downY = 0f; var x0 = 0; var y0 = 0; var dragging = false
        handle.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { if (item.spec.closeOnOutside) close(c, item.app.id, item.spec.id, "outside"); false }
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; x0 = item.params.x; y0 = item.params.y; dragging = false; false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt(); val dy = (e.rawY - downY).toInt()
                    if (!dragging && maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) > slop && (item.spec.draggable || item.spec.kind == "edge")) {
                        dragging = true
                        v.onTouchEvent(MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL })
                    }
                    if (dragging) onDrag(x0 + dx, y0 + dy, false)
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (dragging) onDrag(x0 + (e.rawX - downX).toInt(), y0 + (e.rawY - downY).toInt(), true); dragging }
                else -> dragging
            }
        }
    }

    // ------------------------------------------------------------------ página do próprio app

    @SuppressLint("ClickableViewAccessibility")
    private fun web(c: Context, app: AppEntity, spec: OverlaySpec, lp: WindowManager.LayoutParams, parent: String?): Item {
        val k = c.container
        val d = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val host = FloatingHost(c, app) { close(c, app.id, spec.id, "crashed") }
        val session = WebEngines.create(c, app, k.registry, k.repository, host, BridgeServices(c.applicationContext, host, k.http, k.notifier, k.keeper, k.repository, k.audit, k.debug, k.diagnostics), path = "/" + spec.page.trimStart('/'), transparent = true)
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipToOutline = true }
        val item = Item(app, spec, root, lp, session, parent)
        var moved: Pair<Int, Int>? = null
        val bar = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0xE61A1E29.toInt()); setPadding(dp(12), 0, 0, 0)
            addView(TextView(c).apply { text = "${app.name} · Quil"; textSize = 11f; setTextColor(0xFFFFFFFF.toInt()); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for ((t, desc, f) in listOf<Triple<Int, String, () -> Unit>>(Triple(R.drawable.ic_q_abrir, "Abrir o app") { openApp(c, app) }, Triple(R.drawable.ic_q_fechar, "Fechar") { close(c, app.id, spec.id, "user") }))
                addView(android.widget.ImageView(c).apply { setImageResource(t); contentDescription = desc; scaleType = android.widget.ImageView.ScaleType.CENTER; isClickable = true; isFocusable = true; setOnClickListener { f() } }, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        root.addView(FrameLayout(c).apply { addView(session.view) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        item.refresh = { animate ->
            val s = item.spec
            val sc = screen(c)
            val w = s.px(s.width, sc.width(), d, 320)
            var h = s.px(s.height, sc.height(), d, 240)
            val withBar = s.touchable && s.needsBar(w, h, sc.width(), sc.height())
            bar.visibility = if (withBar) View.VISIBLE else View.GONE
            if (withBar) h = (h + dp(36)).coerceAtMost(sc.height() - statusBar(c))
            root.background = GradientDrawable().apply { setColor(if (s.json.has("background")) s.background else 0); cornerRadius = s.radius * d }
            val (x, y) = moved?.let { it.first.coerceIn(0, maxOf(0, sc.width() - w)) to it.second.coerceIn(0, maxOf(0, sc.height() - h)) } ?: anchor(c, s, w, h, 0)
            place(c, item, w, h, x, y, animate)
        }
        drag(c, item, bar) { x, y, done -> moved = x to y; item.refresh(false); if (done) emit(c, item, "moved", JSONObject().put("x", (x / d).toInt()).put("y", (y / d).toInt())) }
        fun focus(on: Boolean) {
            val f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            val flags = if (on) lp.flags and f.inv() else lp.flags or f
            if (flags != lp.flags) { lp.flags = flags; runCatching { wm(c).updateViewLayout(root, lp) } }
        }
        // o teclado só vem para cá depois de um toque dentro; um toque fora devolve o foco ao app de baixo
        session.view.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) focus(true); false }
        root.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { focus(false); if (item.spec.closeOnOutside) close(c, app.id, item.spec.id, "outside") }; false }
        return item
    }

    // ------------------------------------------------------------------ informações ao vivo

    private var lastBytes = 0L
    private var lastAt = 0L
    private var rate = ""

    private fun tick(c: Context, item: Item) {
        val r = object : Runnable { override fun run() { if (items[item.key] !== item) return; if (item.spec.live.isNotEmpty()) item.refresh(false); main.postDelayed(this, 1000) } }
        item.ticker = r
        main.postDelayed(r, 1000)
    }

    private fun live(c: Context, what: String): String = when (what) {
        "clock" -> android.text.format.DateFormat.getTimeFormat(c).format(java.util.Date())
        "battery" -> "bateria ${c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%"
        "temperature" -> c.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.let { "%.1f °C".format(it / 10f) }.orEmpty()
        "ram" -> android.app.ActivityManager.MemoryInfo().also { c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.let { "memória %.1f/%.1f GB".format((it.totalMem - it.availMem) / 1e9, it.totalMem / 1e9) }
        "net" -> {
            val now = SystemClock.elapsedRealtime(); val bytes = TrafficStats.getTotalRxBytes() + TrafficStats.getTotalTxBytes()
            if (now - lastAt >= 900) { rate = if (lastAt == 0L) "rede …" else "rede %.0f KB/s".format((bytes - lastBytes) / 1.024 / (now - lastAt)); lastAt = now; lastBytes = bytes }
            rate
        }
        else -> "tela %.0f Hz".format(c.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).refreshRate)
    }
}

object OverlayModule {
    private suspend fun <T> ui(f: () -> T): T = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { f() }

    /** O que ESTA página mostrou: some com ela, menos o que pediu `persist`. */
    private class Temporary(private val c: Context, private val appId: String) : java.io.Closeable {
        val ids = java.util.Collections.synchronizedSet(HashSet<String>())
        override fun close() = OverlayController.closeTemporary(c, appId, ids.toSet())
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        val perm = com.santiovox.quilproduction.permissions.QuilPermission.OVERLAY_ELEMENTS
        m["overlay.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            ui { JSONObject().put("android", android.provider.Settings.canDrawOverlays(c)).put("showing", OverlayController.list(ctx.app.id)).put("kinds", JSONArray(OverlaySpec.KINDS)).put("live", JSONArray(OverlaySpec.LIVE)).put("max", OverlayController.MAX_PER_APP) }
        }
        m["overlay.show"] = BridgeMethod(perm) { ctx, p ->
            val c = ctx.services.context
            if (Isolation.strict(c, ctx.app.id)) throw BridgeException("unsupported", "Um app no modo offline estrito não pode mostrar elementos sobre outros apps")
            val spec = OverlaySpec.parse(p)
            ControlCenterModule.needSpecial(ctx, com.santiovox.quilproduction.permissions.SpecialAccess.OVERLAY)
            // a página que criou some: os elementos sem `persist` vão junto
            val mine = ctx.streams.findPrefix("ovtmp")?.let { ctx.streams.get(it) as? Temporary }
                ?: Temporary(c, ctx.app.id).also { ctx.streams.registerOrClose(ctx.streams.newId("ovtmp"), it, perm) }
            mine.ids += spec.id
            ui { OverlayController.show(c, ctx.app, spec) }
        }
        m["overlay.update"] = BridgeMethod(perm) { ctx, p -> ui { OverlayController.update(ctx.services.context, ctx.app.id, p.optString("id"), p.optJSONObject("change") ?: JSONObject()) } }
        m["overlay.close"] = BridgeMethod { ctx, p ->
            ui { if (p.optString("id").isEmpty()) { OverlayController.closeApp(ctx.services.context, ctx.app.id, reason = "app"); JSONObject() } else JSONObject().put("closed", OverlayController.close(ctx.services.context, ctx.app.id, p.optString("id"))) }
        }
        m["overlay.listen"] = BridgeMethod(perm) { ctx, _ ->
            val sid = ctx.streams.newId("ovl")
            ctx.streams.registerOrClose(sid, OverlayController.listen(ctx.app.id) { ev, d -> ctx.streams.emit(sid, ev, d) }, perm)
            JSONObject().put("sid", sid)
        }
    }
}
