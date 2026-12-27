package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.santiovox.quilproduction.HubActivity
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.container
import kotlin.math.abs

/**
 * A alça da Central do Quil: um traço na borda da tela, por cima de qualquer app, que abre a Central ao tocar ou puxar (V5 AD-06). Só existe se a pessoa
 * ligar e der «Exibir sobre outros apps»; perder essa autorização recolhe a alça na hora. O próprio Android a esconde em telas sensíveis (senhas do
 * sistema, permissões, bancos que pedem isso); o Quil não contorna.
 */
@SuppressLint("StaticFieldLeak") // guarda só o contexto do aplicativo
object CentralHandle {
    private const val PREFS = "quil-central"; private const val OWNER = "quil:central"
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null; private var watch: AppOpsManager.OnOpChangedListener? = null

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun wanted(c: Context) = prefs(c).getBoolean("alca", false)
    val shown get() = view != null
    fun set(c: Context, on: Boolean) { prefs(c).edit().putBoolean("alca", on).apply(); sync(c) }

    /** Deixa a alça como a pessoa escolheu. Chame ao abrir o Quil e quando a autorização puder ter mudado. */
    fun sync(c: Context) { val app = c.applicationContext; if (Looper.myLooper() == Looper.getMainLooper()) apply(app) else main.post { apply(app) } }

    private fun apply(c: Context) {
        val on = wanted(c) && Settings.canDrawOverlays(c)
        if (on == (view != null)) return
        val wm = c.getSystemService(WindowManager::class.java)
        if (!on) { view?.let { com.santiovox.quilproduction.window.Uncovered.untrack(it); runCatching { wm.removeViewImmediate(it) } }; view = null; c.container.keeper.release(OWNER); watch?.let { c.getSystemService(AppOpsManager::class.java).stopWatchingMode(it) }; watch = null; return }
        val d = c.resources.displayMetrics.density
        val p = WindowManager.LayoutParams((28 * d).toInt(), (132 * d).toInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.END or Gravity.CENTER_VERTICAL; p.y = prefs(c).getInt("altura", 0); p.title = "Alça da Central do Quil"
        val v = Handle(c, p, wm)
        if (runCatching { wm.addView(v, p) }.isFailure) return
        view = v; com.santiovox.quilproduction.window.Uncovered.track(v); c.container.keeper.acquire(OWNER, "Central de controle na borda da tela")
        val w = AppOpsManager.OnOpChangedListener { _, _ -> main.post { apply(c) } }
        c.getSystemService(AppOpsManager::class.java).startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, c.packageName, w); watch = w
    }

    private class Handle(c: Context, val p: WindowManager.LayoutParams, val wm: WindowManager) : View(c) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE67C6CF2.toInt() }; private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF; style = Paint.Style.STROKE; strokeWidth = resources.displayMetrics.density }
        private var x0 = 0f; private var y0 = 0f; private var start = 0; private var moving = false; private var done = false
        init { contentDescription = "Abrir a Central do Quil"; isClickable = true; setOnClickListener { HubActivity.open(c) } }

        override fun onDraw(k: Canvas) { val d = resources.displayMetrics.density; val w = 6 * d; val r = w / 2; k.drawRoundRect(width - w - 3 * d, 18 * d, width - 3 * d, height - 18 * d, r, r, ink); k.drawRoundRect(width - w - 3 * d, 18 * d, width - 3 * d, height - 18 * d, r, r, rim) }

        @SuppressLint("ClickableViewAccessibility") // o toque simples chama performClick
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val slop = 12 * resources.displayMetrics.density
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; start = p.y; moving = false; done = false }
                MotionEvent.ACTION_MOVE -> {
                    if (!moving && !done && x0 - e.rawX > slop * 2 && abs(e.rawY - y0) < abs(e.rawX - x0)) { done = true; performClick() }
                    if (!done && (moving || abs(e.rawY - y0) > slop)) { moving = true; val half = resources.displayMetrics.heightPixels / 2 - height / 2; p.y = (start + (e.rawY - y0).toInt()).coerceIn(-half, half); runCatching { wm.updateViewLayout(this, p) } }
                }
                MotionEvent.ACTION_UP -> if (moving) prefs(context).edit().putInt("altura", p.y).apply() else if (!done) performClick()
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }
}

/** O bloco «Central do Quil» nas configurações rápidas do Android: não precisa de nenhuma autorização especial. */
class CentralTile : TileService() {
    override fun onStartListening() { qsTile?.apply { state = Tile.STATE_INACTIVE; label = "Central do Quil"; icon = Icon.createWithResource(this@CentralTile, R.drawable.ic_stat_quil); updateTile() } }
    override fun onClick() {
        val i = HubActivity.intent(this)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 9001, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }

    companion object {
        /** Android 13+: oferece o bloco numa pergunta do sistema. Antes disso, só arrastando nas configurações rápidas. */
        fun offer(c: Context): Boolean {
            if (Build.VERSION.SDK_INT < 33) return false
            c.getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(ComponentName(c, CentralTile::class.java), "Central do Quil", Icon.createWithResource(c, R.drawable.ic_stat_quil), c.mainExecutor) { }
            return true
        }
    }
}
