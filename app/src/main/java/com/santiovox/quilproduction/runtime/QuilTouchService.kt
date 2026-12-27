package com.santiovox.quilproduction.runtime

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.ui.PanelViews
import com.santiovox.quilproduction.ui.PanelViews.label
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/** Serviço de acessibilidade que toca em outros apps. Parado, não faz nada: quem age é o [TouchRunner], e só depois do Iniciar do usuário. */
class QuilTouchService : AccessibilityService() {
    private val screenOff = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = TouchRunner.stop("screen_off") }

    override fun onServiceConnected() {
        running = this
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        syncKeys()
    }

    /** As teclas só chegam aqui com a opção "botão Xbox abre a Central fora do Quil" ligada. */
    fun syncKeys() {
        val on = com.santiovox.quilproduction.window.ControllerPrefs.outside(this)
        val flag = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = serviceInfo?.apply { flags = if (on) flags or flag else flags and flag.inv() } ?: return
    }

    private val guide = com.santiovox.quilproduction.window.GuideGesture { com.santiovox.quilproduction.HubActivity.open(this) }
    override fun onKeyEvent(event: KeyEvent): Boolean = com.santiovox.quilproduction.window.ControllerPrefs.outside(this) && !com.santiovox.quilproduction.window.ControllerPrefs.quilOnTop && guide.onKey(event)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) TouchRunner.onWindow(event.packageName?.toString().orEmpty())
    }

    override fun onInterrupt() = TouchRunner.stop("interrupted")

    override fun onDestroy() {
        if (running === this) running = null
        TouchRunner.stop("service_off")
        runCatching { unregisterReceiver(screenOff) }
        super.onDestroy()
    }

    companion object {
        @Volatile var running: QuilTouchService? = null
            private set
        fun turnOff() { running?.disableSelf() }
    }
}

/**
 * Executa UM roteiro por vez. O painel (janela do próprio serviço) mostra de quem é, o app em que vai tocar e o passo atual; Iniciar e Parar são
 * sempre toques do usuário. Antes de cada passo confere de novo o app à frente, o campo de senha e as telas proibidas.
 */
object TouchRunner {
    private class Run(val app: AppEntity, val script: TouchScript, val emit: (String, JSONObject) -> Unit) {
        var job: Job? = null
        var target = ""
        var panel: LinearLayout? = null
        var params: WindowManager.LayoutParams? = null
        var status: TextView? = null
        var main: Button? = null
        var loop = 0
    }

    private class Stop(val reason: String, message: String) : Exception(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var run: Run? = null

    fun info(): JSONObject = JSONObject().put("enabled", QuilTouchService.running != null).put("running", run?.job != null).put("app", run?.app?.name ?: JSONObject.NULL)

    /** Mostra o painel com o roteiro. Nada acontece até o usuário apertar Iniciar. */
    fun prepare(app: AppEntity, script: TouchScript, emit: (String, JSONObject) -> Unit) {
        val s = QuilTouchService.running ?: throw BridgeException("android_special_permission_needed", "Ligue \"Quil: toques fora do app\" na acessibilidade do Android", "touchService")
        if (run?.job != null) throw BridgeException("busy", "Já há um roteiro rodando («${run?.script?.name}»)")
        finish("replaced")
        val r = Run(app, script, emit)
        run = r
        panel(s, r)
        s.container.audit.log(app.id, "touch", "preparou «${script.name}» (${script.steps.size} passos)")
    }

    private fun panel(s: QuilTouchService, r: Run) {
        val c = ContextThemeWrapper(s, R.style.Theme_App)
        val d = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun text(t: String, size: Float, bold: Boolean = false) = TextView(c).apply { text = t; textSize = size; setTextColor(if (bold) PanelViews.TEXT else PanelViews.TEXT_SOFT); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD) }
        val status = text("Vai: " + r.script.describe().take(4).joinToString("; ") + (if (r.script.steps.size > 4) "; mais ${r.script.steps.size - 4}" else "") + (if (r.script.repeat > 1) ". Repete ${r.script.repeat} vezes" else ""), 12f).apply { maxLines = 4 }
        val start = PanelViews.button(c, "Iniciar", R.drawable.ic_q_iniciar, primary = true) { if (r.job == null) start(r) else stop("user") }
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(14), dp(12)); importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            background = GradientDrawable().apply { setColor(PanelViews.SURFACE); cornerRadius = dp(28).toFloat(); setStroke(dp(1), PanelViews.OUTLINE) }
            addView(text("${r.script.name} · ${r.app.name} (Quil)", 14f, true))
            addView(status)
            addView(LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0); addView(start)
                addView(android.view.View(c), LinearLayout.LayoutParams(0, 1, 1f)); addView(PanelViews.iconButton(c, "Fechar o painel do roteiro", R.drawable.ic_q_fechar) { finish("user") })
            })
        }
        val lp = WindowManager.LayoutParams(minOf(dp(340), c.resources.displayMetrics.widthPixels - dp(16)), WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(8); title = "Quil: roteiro" }
        var y0 = 0; var down = 0f
        @Suppress("ClickableViewAccessibility")
        root.setOnTouchListener { _, e -> when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { y0 = lp.y; down = e.rawY }; MotionEvent.ACTION_MOVE -> { lp.y = (y0 + (e.rawY - down) * if (lp.gravity and Gravity.BOTTOM == Gravity.BOTTOM) -1 else 1).toInt().coerceAtLeast(0); runCatching { s.getSystemService(WindowManager::class.java).updateViewLayout(root, lp) } } }; true }
        r.panel = root; r.params = lp; r.status = status; r.main = start
        s.getSystemService(WindowManager::class.java).addView(root, lp)
    }

    private fun front(s: QuilTouchService): String = s.windows.firstOrNull { it.isActive && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }?.root?.packageName?.toString() ?: s.rootInActiveWindow?.packageName?.toString().orEmpty()

    private fun start(r: Run) {
        val s = QuilTouchService.running ?: return finish("service_off")
        val pkg = front(s)
        val refuse = when {
            pkg.isEmpty() -> "Abra primeiro o app em que o roteiro vai tocar"
            pkg == s.packageName -> "Abra primeiro o outro app; o roteiro toca fora do Quil"
            TouchScript.blocked(pkg) -> "O Quil não toca neste app (senhas, dinheiro, instalação ou configurações)"
            r.script.apps.isNotEmpty() && pkg !in r.script.apps -> "Este roteiro é para ${r.script.apps.joinToString { label(s, it) }}. Abra esse app e aperte de novo"
            else -> null
        }
        if (refuse != null) { r.status?.text = refuse; r.emit("touch.refused", JSONObject().put("package", pkg).put("message", refuse)); return }
        r.target = pkg
        r.main?.label("Parar", R.drawable.ic_q_parar)
        s.container.audit.log(r.app.id, "touch", "usuário iniciou «${r.script.name}» em $pkg")
        r.emit("touch.started", JSONObject().put("package", pkg))
        r.job = scope.launch {
            var reason = "done"; var message = ""
            try {
                for (n in 1..r.script.repeat) { r.loop = n; steps(s, r, r.script.steps) }
            } catch (e: Stop) { reason = e.reason; message = e.message.orEmpty() } catch (e: CancellationException) { throw e }
            ended(r, reason, message)
        }
    }

    private fun ended(r: Run, reason: String, message: String = "") {
        r.job = null
        r.main?.label("Iniciar", R.drawable.ic_q_iniciar)
        r.status?.text = when (reason) { "done" -> "Terminou."; "user" -> "Parado por você."; else -> "Parou: " + message.ifEmpty { REASONS[reason] ?: reason } }
        r.emit("touch.stopped", JSONObject().put("reason", reason).put("message", message).put("loops", r.loop))
    }

    private val REASONS = mapOf("screen_off" to "a tela apagou", "left_app" to "o app da frente mudou", "service_off" to "o serviço foi desligado", "revoked" to "a permissão foi retirada", "interrupted" to "o Android interrompeu")

    fun stop(reason: String) { scope.launch { val r = run ?: return@launch; val j = r.job ?: return@launch; j.cancel(); ended(r, reason) } }

    private fun finish(reason: String) {
        val r = run ?: return
        run = null
        if (r.job != null) { r.job?.cancel(); ended(r, reason) }
        r.panel?.let { p -> runCatching { QuilTouchService.running?.getSystemService(WindowManager::class.java)?.removeViewImmediate(p) } }
        r.emit("touch.closed", JSONObject().put("reason", reason))
    }

    fun stopApp(appId: String, reason: String) { scope.launch { if (run?.app?.id == appId) finish(reason) } }

    /** Outro app veio para a frente: o roteiro não o segue. */
    fun onWindow(pkg: String) {
        val r = run ?: return
        if (r.job == null || pkg.isEmpty() || pkg == r.target || pkg in r.script.apps) return
        val s = QuilTouchService.running ?: return
        scope.launch { delay(250); if (r.job != null && allowed(s, r) != null) { r.job?.cancel(); ended(r, "left_app") } }
    }

    /** null = pode tocar agora; senão, o motivo. */
    private fun allowed(s: QuilTouchService, r: Run): String? {
        val f = front(s)
        return when {
            f == r.target || f in r.script.apps -> if (TouchScript.blocked(f)) "not_allowed" else null
            f.isEmpty() || f == "com.android.systemui" || f == home(s) || f in keyboards(s) -> null
            else -> "left_app"
        }
    }

    private fun home(c: Context): String? = c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
    private fun keyboards(c: Context): Set<String> = c.getSystemService(android.view.inputmethod.InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }.toSet()
    private fun label(c: Context, pkg: String): String = runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    // ------------------------------------------------------------------ passos

    private suspend fun steps(s: QuilTouchService, r: Run, list: List<TouchScript.Step>) {
        for ((i, step) in list.withIndex()) {
            allowed(s, r)?.let { throw Stop(it, REASONS[it] ?: "tela proibida") }
            r.status?.text = (if (r.script.repeat > 1) "Volta ${r.loop}. " else "") + TouchScript.describe(step)
            r.emit("touch.step", JSONObject().put("index", i).put("loop", r.loop).put("text", TouchScript.describe(step)))
            when (step) {
                is TouchScript.Step.Wait -> delay(step.ms)
                is TouchScript.Step.WaitFor -> waitFor(s, r, step.at, step.gone, step.timeoutMs)
                is TouchScript.Step.If -> steps(s, r, if (find(s, step.at) != null) step.then else step.otherwise)
                is TouchScript.Step.Key -> s.performGlobalAction(when (step.action) { "back" -> AccessibilityService.GLOBAL_ACTION_BACK; "home" -> AccessibilityService.GLOBAL_ACTION_HOME; "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS; "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; else -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS })
                is TouchScript.Step.Type -> type(s, r, step)
                is TouchScript.Step.Tap -> tap(s, r, step)
                is TouchScript.Step.Swipe -> gesture(s, r, listOf(step.points), step.ms)
                is TouchScript.Step.Pinch -> gesture(s, r, listOf(-1, 1).map { k -> listOf((step.x + k * step.from / 2).coerceIn(0f, 1f) to step.y, (step.x + k * step.to / 2).coerceIn(0f, 1f) to step.y) }, step.ms)
            }
            delay(r.script.pauseMs)
        }
    }

    private suspend fun waitFor(s: QuilTouchService, r: Run, t: TouchScript.Target, gone: Boolean, timeoutMs: Long): AccessibilityNodeInfo? {
        val end = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val n = find(s, t)
            if ((n == null) == gone) return n
            if (android.os.SystemClock.elapsedRealtime() >= end) throw Stop("timeout", if (gone) "$t não sumiu" else "não achei $t na tela")
            allowed(s, r)?.let { throw Stop(it, REASONS[it] ?: "tela proibida") }
            delay(200)
        }
    }

    /** Procura no app à frente. Senhas nunca são alvo. */
    private fun find(s: QuilTouchService, t: TouchScript.Target): AccessibilityNodeInfo? {
        val root = s.windows.firstOrNull { it.isActive && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }?.root ?: s.rootInActiveWindow ?: return null
        // Percorre a árvore: findAccessibilityNodeInfosByText não acha nada em telas Compose (elas não a implementam)
        val id = if (t.id.isEmpty() || ':' in t.id) t.id else "${root.packageName}:id/${t.id}"
        fun texts(n: AccessibilityNodeInfo) = listOfNotNull(n.text, n.contentDescription, n.hintText).map { it.toString() }
        fun matches(n: AccessibilityNodeInfo) = n.isVisibleToUser && !n.isPassword &&
            if (id.isNotEmpty()) n.viewIdResourceName == id || n.viewIdResourceName == t.id else texts(n).any { if (t.exact) it == t.text else it.contains(t.text, ignoreCase = true) }
        val queue = ArrayDeque(listOf(root)); val found = ArrayList<AccessibilityNodeInfo>(); var seen = 0
        while (queue.isNotEmpty() && seen++ < 4000) { val n = queue.removeFirst(); if (matches(n)) found += n; for (i in 0 until n.childCount) n.getChild(i)?.let { queue += it } }
        // "Enviar" antes de "Enviar para todos"
        return found.minByOrNull { n -> texts(n).filter { it.contains(t.text, ignoreCase = true) }.minOfOrNull { it.length } ?: 9999 }
    }

    private suspend fun tap(s: QuilTouchService, r: Run, step: TouchScript.Step.Tap) {
        repeat(step.times) { n ->
            allowed(s, r)?.let { throw Stop(it, REASONS[it] ?: "tela proibida") }
            val node = if (step.at.byPosition) null else waitFor(s, r, step.at, false, step.timeoutMs)
            if (node != null && step.holdMs == 0L && clickable(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { if (n < step.times - 1) delay(step.everyMs); return@repeat }
            val b = Rect(); val size = screen(s)
            val at = if (node != null) { node.getBoundsInScreen(b); b.exactCenterX() / size.width() to b.exactCenterY() / size.height() } else step.at.x to step.at.y
            gesture(s, r, listOf(listOf(at, at)), if (step.holdMs > 0) step.holdMs else 40)
            if (n < step.times - 1) delay(step.everyMs)
        }
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? { var c: AccessibilityNodeInfo? = n; repeat(6) { if (c?.isClickable == true) return c; c = c?.parent }; return null }

    private suspend fun type(s: QuilTouchService, r: Run, step: TouchScript.Step.Type) {
        val node = (if (step.into != null) waitFor(s, r, step.into, false, step.timeoutMs) else s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)) ?: throw Stop("timeout", "não há campo de texto em foco")
        val field = if (node.isEditable) node else editable(node) ?: throw Stop("not_allowed", "${step.into} não é um campo de texto")
        if (field.isPassword) throw Stop("not_allowed", "é um campo de senha")
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text) })) throw Stop("failed", "o app não aceitou o texto")
    }

    private fun editable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? { for (i in 0 until n.childCount) { val c = n.getChild(i) ?: continue; if (c.isEditable) return c; editable(c)?.let { return it } }; return null }

    private fun screen(s: QuilTouchService): Rect = if (android.os.Build.VERSION.SDK_INT >= 30) s.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds else @Suppress("DEPRECATION") android.graphics.Point().also { s.getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(it) }.let { Rect(0, 0, it.x, it.y) }

    private suspend fun gesture(s: QuilTouchService, r: Run, fingers: List<List<Pair<Float, Float>>>, ms: Long) {
        val size = screen(s)
        val points = fingers.map { f -> f.map { (x, y) -> x * (size.width() - 1) to y * (size.height() - 1) } }
        dodge(s, r, points.flatten())
        val b = GestureDescription.Builder()
        for (f in points) b.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(f[0].first, f[0].second); f.drop(1).forEach { lineTo(it.first, it.second) } }, 0, ms.coerceIn(1, GestureDescription.getMaxGestureDuration())))
        val ok = suspendCancellableCoroutine { k ->
            val sent = s.dispatchGesture(b.build(), object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { if (k.isActive) k.resume(true) }
                override fun onCancelled(g: GestureDescription?) { if (k.isActive) k.resume(false) }
            }, null)
            if (!sent && k.isActive) k.resume(false)
        }
        // o Android cancela o gesto simulado quando a pessoa toca na tela: é o sinal de que ela quer o controle de volta
        if (!ok) throw Stop("touched", "você tocou na tela")
    }

    /** O painel não pode ficar em cima do ponto (o toque cairia nele): vai para a outra ponta da tela. */
    private suspend fun dodge(s: QuilTouchService, r: Run, points: List<Pair<Float, Float>>) {
        val p = r.panel ?: return; val lp = r.params ?: return
        val at = IntArray(2).also { p.getLocationOnScreen(it) }
        val box = Rect(at[0], at[1], at[0] + p.width, at[1] + p.height)
        if (points.none { box.contains(it.first.toInt(), it.second.toInt()) }) return
        lp.gravity = (if (lp.gravity and Gravity.BOTTOM == Gravity.BOTTOM) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        lp.y = (8 * p.resources.displayMetrics.density).toInt()
        s.getSystemService(WindowManager::class.java).updateViewLayout(p, lp)
        delay(120)
    }
}

object TouchModule {
    fun register(m: MutableMap<String, BridgeMethod>) {
        m["touch.status"] = BridgeMethod { _, _ -> TouchRunner.info() }
        m["touch.prepare"] = BridgeMethod(QuilPermission.TOUCH_OUTSIDE) { ctx, p ->
            val script = TouchScript.parse(p)
            ControlCenterModule.needSpecial(ctx, SpecialAccess.TOUCH_SERVICE)
            val sid = ctx.streams.newId("touch")
            // fechar o app não interrompe o roteiro (ele roda fora do app); parar é do usuário, da revogação ou de `stop()`
            ctx.streams.registerOrClose(sid, java.io.Closeable { }, QuilPermission.TOUCH_OUTSIDE)
            kotlinx.coroutines.withContext(Dispatchers.Main) { TouchRunner.prepare(ctx.app, script) { ev, d -> ctx.streams.emit(sid, ev, d) } }
            JSONObject().put("sid", sid).put("name", script.name).put("steps", JSONArray(script.describe()))
        }
        m["touch.stop"] = BridgeMethod { ctx, _ -> TouchRunner.stopApp(ctx.app.id, "app"); JSONObject() }
    }
}
