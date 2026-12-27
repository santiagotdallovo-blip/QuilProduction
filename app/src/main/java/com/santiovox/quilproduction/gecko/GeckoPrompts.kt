package com.santiovox.quilproduction.gecko

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.format.DateFormat
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.santiovox.quilproduction.runtime.PageDialogs
import com.santiovox.quilproduction.runtime.RunnerHost
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.IsoFields

/** As janelas que a página pede ao navegador: alerta, pergunta, lista de opções, data, hora, cor e arquivo. Sem tela do app, a resposta é "cancelar". */
internal class GeckoPrompts(
    private val host: RunnerHost, private val app: String,
    private val file: (PromptDelegate.FilePrompt, (Array<Uri>?) -> Unit) -> Unit,
) : PromptDelegate {
    private val pages = PageDialogs(host, app)
    private fun screen(): Activity? = pages.screen()

    /** Mostra um diálogo que responde uma vez só; fechar sem escolher responde [PromptDelegate.BasePrompt.dismiss]. */
    private fun ask(p: PromptDelegate.BasePrompt, build: (Activity, AlertDialog.Builder, (PromptResponse) -> Unit) -> AlertDialog?): GeckoResult<PromptResponse> {
        val a = screen() ?: return GeckoResult.fromValue(p.dismiss())
        val r = GeckoResult<PromptResponse>(); var answered = false
        val done: (PromptResponse) -> Unit = { if (!answered) { answered = true; r.complete(it) } }
        val d = build(a, AlertDialog.Builder(a).setTitle(app), done)
        if (d == null) done(p.dismiss()) else { d.setOnDismissListener { if (!answered) done(p.dismiss()) }; d.show() }
        return r
    }

    /** Os quatro que o WebView também tem usam o diálogo comum ([PageDialogs]). */
    private fun page(kind: PageDialogs.Kind, p: PromptDelegate.BasePrompt, message: String?, default: String? = null, answer: (String?) -> PromptResponse): GeckoResult<PromptResponse> {
        val r = GeckoResult<PromptResponse>(); pages.show(kind, message, default) { r.complete(answer(it)) }; return r
    }

    override fun onAlertPrompt(s: GeckoSession, p: PromptDelegate.AlertPrompt) = page(PageDialogs.Kind.ALERT, p, p.message) { p.dismiss() }
    override fun onButtonPrompt(s: GeckoSession, p: PromptDelegate.ButtonPrompt) = page(PageDialogs.Kind.CONFIRM, p, p.message) { if (it != null) p.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE) else p.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE) }
    override fun onTextPrompt(s: GeckoSession, p: PromptDelegate.TextPrompt) = page(PageDialogs.Kind.PROMPT, p, p.message, p.defaultValue) { if (it != null) p.confirm(it) else p.dismiss() }
    override fun onBeforeUnloadPrompt(s: GeckoSession, p: PromptDelegate.BeforeUnloadPrompt) = page(PageDialogs.Kind.LEAVE, p, null) { p.confirm(if (it != null) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }

    override fun onRepostConfirmPrompt(s: GeckoSession, p: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptResponse> = GeckoResult.fromValue(p.confirm(AllowOrDeny.DENY))
    override fun onPopupPrompt(s: GeckoSession, p: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse> = GeckoResult.fromValue(p.confirm(AllowOrDeny.DENY))

    /** A senha do proxy é do Quil; nenhuma outra senha é pedida por aqui. */
    override fun onAuthPrompt(s: GeckoSession, p: PromptDelegate.AuthPrompt): GeckoResult<PromptResponse> {
        val proxy = p.authOptions.flags and PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY != 0
        return GeckoResult.fromValue(if (proxy && p.authOptions.flags and PromptDelegate.AuthPrompt.AuthOptions.Flags.PREVIOUS_FAILED == 0) p.confirm(GeckoGate.USER, GeckoGate.key) else p.dismiss())
    }

    override fun onChoicePrompt(s: GeckoSession, p: PromptDelegate.ChoicePrompt) = ask(p) { a, b, done ->
        class Row(val label: String, val choice: PromptDelegate.ChoicePrompt.Choice?)
        val rows = ArrayList<Row>()
        fun add(list: Array<out PromptDelegate.ChoicePrompt.Choice>, inset: String) { for (c in list) { if (c.separator) continue; val sub = c.items; if (sub != null) { rows += Row(inset + c.label, null); add(sub, "$inset    ") } else rows += Row(inset + c.label, c.takeUnless { it.disabled }) } }
        add(p.choices, "")
        val names = rows.map { it.label }.toTypedArray(); if (p.message?.isNotBlank() == true) b.setTitle(p.message)
        if (p.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE) {
            val on = BooleanArray(rows.size) { rows[it].choice?.selected == true }
            b.setMultiChoiceItems(names, on) { d, i, v -> if (rows[i].choice == null) { on[i] = false; (d as AlertDialog).listView.setItemChecked(i, false) } else on[i] = v }
                .setPositiveButton("OK") { _, _ -> done(p.confirm(rows.filterIndexed { i, r -> on[i] && r.choice != null }.map { it.choice!!.id }.toTypedArray())) }.setNegativeButton("Cancelar", null).create()
        } else b.setSingleChoiceItems(object : android.widget.ArrayAdapter<String>(a, android.R.layout.simple_list_item_single_choice, names) {
            // o que não dá para escolher (opção desligada ou título de grupo) aparece apagado e não aceita toque
            override fun areAllItemsEnabled() = false
            override fun isEnabled(i: Int) = rows[i].choice != null
            override fun getView(i: Int, old: android.view.View?, parent: android.view.ViewGroup) = super.getView(i, old, parent).also { it.isEnabled = rows[i].choice != null; it.alpha = if (rows[i].choice != null) 1f else 0.5f }
        }, rows.indexOfFirst { it.choice?.selected == true }) { d, i -> rows[i].choice?.let { done(p.confirm(it.id)); d.dismiss() } }.setNegativeButton("Cancelar", null).create()
    }

    override fun onDateTimePrompt(s: GeckoSession, p: PromptDelegate.DateTimePrompt): GeckoResult<PromptResponse> {
        val T = PromptDelegate.DateTimePrompt.Type::class.java.let { PromptDelegate.DateTimePrompt.Type.TIME }
        val a = screen() ?: return GeckoResult.fromValue(p.dismiss()); val r = GeckoResult<PromptResponse>(); var answered = false
        fun done(x: PromptResponse) { if (!answered) { answered = true; r.complete(x) } }
        val given = p.defaultValue.orEmpty()
        val day = runCatching { LocalDate.parse(given.take(10)) }.getOrNull() ?: runCatching { LocalDate.parse(given.take(7) + "-01") }.getOrNull() ?: LocalDate.now()
        val hour = runCatching { if (p.type == T) LocalTime.parse(given) else LocalDateTime.parse(given).toLocalTime() }.getOrDefault(LocalTime.now())
        fun time(then: (String) -> Unit) = TimePickerDialog(a, { _, h, m -> then("%02d:%02d".format(java.util.Locale.ROOT, h, m)) }, hour.hour, hour.minute, DateFormat.is24HourFormat(a)).apply { setOnDismissListener { a.window.decorView.post { done(p.dismiss()) } } }.show()
        if (p.type == T) { time { done(p.confirm(it)) }; return r }
        var going = false
        DatePickerDialog(a, { _, y, m, d ->
            val x = LocalDate.of(y, m + 1, d)
            when (p.type) {
                PromptDelegate.DateTimePrompt.Type.DATE -> done(p.confirm(x.toString()))
                PromptDelegate.DateTimePrompt.Type.MONTH -> done(p.confirm(x.toString().take(7)))
                PromptDelegate.DateTimePrompt.Type.WEEK -> done(p.confirm("%d-W%02d".format(java.util.Locale.ROOT, x.get(IsoFields.WEEK_BASED_YEAR), x.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))))
                else -> { going = true; time { done(p.confirm("${x}T$it")) } }
            }
        }, day.year, day.monthValue - 1, day.dayOfMonth).apply {
            fun limit(v: String?) = v?.let { runCatching { LocalDate.parse(it.take(10)).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull() }
            limit(p.minValue)?.let { datePicker.minDate = it }; limit(p.maxValue)?.let { datePicker.maxDate = it }
            setOnDismissListener { a.window.decorView.post { if (!going) done(p.dismiss()) } }
        }.show()
        return r
    }

    override fun onColorPrompt(s: GeckoSession, p: PromptDelegate.ColorPrompt) = ask(p) { a, b, done ->
        val d = a.resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        val hex = EditText(a).apply { setText(p.defaultValue ?: "#000000"); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; contentDescription = "Código da cor" }
        fun disc(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = 12 * d; setStroke(dp(1), 0x66888888) }
        val grid = GridLayout(a).apply { columnCount = 6 }
        val colors = p.predefinedValues?.takeIf { it.isNotEmpty() }?.toList() ?: (listOf("#000000", "#5f6368", "#9aa0a6", "#dadce0", "#f1f3f4", "#ffffff") + (0 until 12).flatMap { h -> listOf(Color.HSVToColor(floatArrayOf(h * 30f, .85f, .95f))) }.map { "#%06x".format(it and 0xFFFFFF) })
        for (c in colors) grid.addView(TextView(a).apply { background = disc(runCatching { Color.parseColor(c) }.getOrDefault(0)); contentDescription = "Cor $c"; isFocusable = true; setOnClickListener { hex.setText(c) } }, GridLayout.LayoutParams().apply { width = dp(44); height = dp(44); setMargins(dp(3), dp(3), dp(3), dp(3)) })
        b.setTitle("Escolha uma cor").setView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), 0); addView(grid); addView(hex) })
            .setPositiveButton("OK") { _, _ -> val v = hex.text.toString().trim().lowercase(); done(if (Regex("#[0-9a-f]{6}").matches(v)) p.confirm(v) else p.dismiss()) }.setNegativeButton("Cancelar", null).create()
    }

    override fun onFilePrompt(s: GeckoSession, p: PromptDelegate.FilePrompt): GeckoResult<PromptResponse> {
        val a = screen() ?: return GeckoResult.fromValue(p.dismiss()); val r = GeckoResult<PromptResponse>()
        file(p) { uris -> r.complete(if (uris.isNullOrEmpty()) p.dismiss() else if (p.type == PromptDelegate.FilePrompt.Type.MULTIPLE) p.confirm(a, uris) else p.confirm(a, uris[0])) }
        return r
    }

    override fun onSharePrompt(s: GeckoSession, p: PromptDelegate.SharePrompt): GeckoResult<PromptResponse> =
        GeckoResult.fromValue(p.confirm(if (host.shareText(listOfNotNull(p.title, p.text).joinToString("\n").ifBlank { null }, p.uri)) PromptDelegate.SharePrompt.Result.SUCCESS else PromptDelegate.SharePrompt.Result.FAILURE))
}
