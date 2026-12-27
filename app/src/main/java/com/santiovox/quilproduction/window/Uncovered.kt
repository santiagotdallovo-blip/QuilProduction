package com.santiovox.quilproduction.window

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import java.io.Closeable

/**
 * Nada por cima de uma pergunta que autoriza. Quem pode «Exibir sobre outros apps» (um app do Quil ou qualquer outro do aparelho) conseguia cobrir o
 * «Permitir» com um desenho que deixa o toque passar: a pessoa autorizava sem ver.
 *
 * As janelas do próprio Quil somem por aqui, nos dois processos em que apps rodam: o Android não as considera "de outro" (medido no 17). As dos outros
 * apps saem pelo sistema, do Android 12 em diante; antes dele, um toque que atravessou uma delas não vale ([through]). Tudo na thread principal.
 */
object Uncovered {
    private val main = Handler(Looper.getMainLooper())
    private val over = LinkedHashSet<View>()
    private val windows = HashMap<Window, Int>()
    private val others = HashMap<IBinder, IBinder.DeathRecipient>()
    private val me = Binder()
    private var app: Context? = null
    private var held = 0
    private var hidden = false

    /** Uma janela sobreposta deste processo: some enquanto houver pergunta na tela, também se nascer durante uma. */
    fun track(v: View) { join(v.context); over += v; if (hidden) v.visibility = View.GONE }
    fun untrack(v: View) { over -= v }

    /** Enquanto não for fechado, nada é desenhado por cima da janela onde [v] está. */
    fun hold(v: View): Closeable {
        val w = windowOf(v); var open = true
        join(v.context); change(w, 1)
        return Closeable { if (open) { open = false; change(w, -1) } }
    }

    private fun change(w: Window?, by: Int) {
        held += by
        if (held == 0 || held == by) { say(); settle() }
        if (Build.VERSION.SDK_INT < 31 || w == null) return
        val n = (windows[w] ?: 0) + by
        if (n > 0) windows[w] = n else windows -= w
        if (n == 0 || n == by) w.setHideOverlayWindows(n > 0)
    }

    private fun settle() {
        val hide = held > 0 || others.isNotEmpty()
        if (hide != hidden) { hidden = hide; over.forEach { it.visibility = if (hide) View.GONE else View.VISIBLE } }
    }

    // ------------------------------------------------------------------ o outro processo do Quil

    private fun action(c: Context) = "${c.packageName}.PERGUNTA_NA_TELA"

    private fun join(c: Context) {
        if (app != null) return
        app = c.applicationContext
        ContextCompat.registerReceiver(app!!, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val b = i.extras ?: return
                if (b.getInt("pid") == Process.myPid()) return
                heard(b.getBinder("quem") ?: return, b.getBoolean("aberta"))
                if (b.getBoolean("pergunta")) say()
            }
        }, IntentFilter(action(c)), ContextCompat.RECEIVER_NOT_EXPORTED)
        say(ask = true) // o outro pode já estar com uma pergunta na tela
    }

    private fun say(ask: Boolean = false) {
        val c = app ?: return
        c.sendBroadcast(Intent(action(c)).setPackage(c.packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtras(Bundle().apply { putInt("pid", Process.myPid()); putBoolean("aberta", held > 0); putBoolean("pergunta", ask); putBinder("quem", me) }))
    }

    private fun heard(who: IBinder, open: Boolean) {
        if (open && who !in others) {
            val gone = IBinder.DeathRecipient { main.post { if (others.remove(who) != null) settle() } } // morreu com a pergunta aberta
            if (runCatching { who.linkToDeath(gone, 0) }.isSuccess) others[who] = gone
        } else if (!open) others.remove(who)?.let { runCatching { who.unlinkToDeath(it, 0) } }
        settle()
    }

    /** O toque passou por uma janela de outro app que está por cima? No Android 12 em diante nenhuma está. */
    fun through(e: MotionEvent) = Build.VERSION.SDK_INT < 31 && e.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0

    /** A janela onde [v] está: a do diálogo ou a da tela. */
    private fun windowOf(v: View): Window? = generateSequence(v.parent) { it.parent }.firstNotNullOfOrNull { (it as? DialogWindowProvider)?.window } ?: activity(v.context)?.window
    private tailrec fun activity(c: Context?): Activity? = when (c) { is Activity -> c; is ContextWrapper -> activity(c.baseContext); else -> null }
}
