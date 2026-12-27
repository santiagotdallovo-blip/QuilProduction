package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.app.AlertDialog
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout

/**
 * `alert`, `confirm`, `prompt` e o "sair desta página?" de um app, iguais no WebView e no GeckoView: o título é o nome do app, e não o
 * endereço técnico dele. Sem tela (janela flutuante, app fechado), a resposta é "cancelar" (e sair da página é permitido).
 * A página que insiste em abrir janelas sem parar prenderia a pessoa: da terceira em diante há "Não mostrar mais", que vale enquanto ela insistir.
 */
class PageDialogs(private val host: RunnerHost, private val app: String) {
    enum class Kind { ALERT, CONFIRM, PROMPT, LEAVE }

    private val shown = ArrayDeque<Long>(); private var quietUntil = 0L

    fun screen(): Activity? = host.hostActivity?.takeUnless { it.isFinishing || it.isDestroyed }

    /** [from]: o site de um quadro de fora, quando não é a página do app. [done] é chamado uma vez só: o texto escrito, "" para OK, ou null para cancelar. */
    fun show(kind: Kind, message: String?, default: String? = null, from: String? = null, done: (String?) -> Unit) {
        val now = SystemClock.elapsedRealtime(); val a = screen()
        if (now < quietUntil) { quietUntil = now + INSIST_MS; done(if (kind == Kind.ALERT || kind == Kind.LEAVE) "" else null); return }
        if (a == null) { done(if (kind == Kind.LEAVE) "" else null); return }
        while (shown.isNotEmpty() && now - shown.first() > WINDOW_MS) shown.removeFirst(); shown.addLast(now)
        var answered = false; fun answer(v: String?) { if (!answered) { answered = true; done(v) } }
        val text = if (kind == Kind.PROMPT) EditText(a).apply { isSingleLine = true; setText(default); setSelection(this.text.length) } else null
        val b = AlertDialog.Builder(a).setTitle(if (from == null) app else "$from, dentro de $app")
            .setMessage(if (kind == Kind.LEAVE) "Sair desta página? O que você digitou pode não ter sido salvo." else message)
            .setPositiveButton(if (kind == Kind.LEAVE) "Sair" else "OK") { _, _ -> answer(text?.text?.toString().orEmpty()) }
        if (kind != Kind.ALERT) b.setNegativeButton(if (kind == Kind.LEAVE) "Ficar" else "Cancelar", null)
        if (shown.size >= TOO_MANY) b.setNeutralButton("Não mostrar mais") { _, _ -> quietUntil = SystemClock.elapsedRealtime() + INSIST_MS; answer(null) }
        if (text != null) b.setView(framed(a, text))
        val guide = com.santiovox.quilproduction.window.GuideGesture.over(a); b.setOnKeyListener { _, _, e -> guide?.onKey(e) == true }
        val d = b.create()
        // a tela que fecha com a pergunta aberta (app encerrado ou refeito) responde "cancelar": sem isto a página, que pode continuar viva, esperaria para sempre
        val gone = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) d.dismiss() }
        val life = (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.also { it.addObserver(gone) }
        d.setOnDismissListener { life?.removeObserver(gone); answer(null) }; d.show()
    }

    companion object {
        private const val TOO_MANY = 3; private const val WINDOW_MS = 10_000L; private const val INSIST_MS = 5_000L

        /** Um campo alinhado com o texto do diálogo. */
        fun framed(a: Activity, v: View): View = LinearLayout(a).apply { val m = (20 * a.resources.displayMetrics.density).toInt(); setPadding(m, m / 3, m, 0); addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    }
}
