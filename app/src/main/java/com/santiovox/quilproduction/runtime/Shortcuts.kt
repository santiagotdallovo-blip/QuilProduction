package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.manifest.AppIntegration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Atalhos fixados na tela inicial do Android que abrem um app direto no Quil.
 *
 * O Intent do atalho é sempre o interno `quil://app/<id>` (RunnerActivity não é exportada), então o
 * atalho só funciona para quem o criou: nenhum outro app consegue lançar um app do Quil por aí.
 */
object Shortcuts {
    const val SHARE_CATEGORY = "com.santiovox.quilproduction.COMPARTILHAR"

    fun shortcutId(appId: String) = "app_$appId"

    /** Atalho para uma parte do app (`shortcuts` do manifesto). */
    private fun partId(appId: String, id: String) = "app_$appId:$id"

    fun canPin(context: Context): Boolean = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    /** Pede ao launcher para fixar o atalho. O sistema mostra o diálogo de confirmação ao usuário. */
    suspend fun requestPin(context: Context, repo: AppRepository, app: AppEntity): Boolean {
        val info = build(context, repo, app)
        return ShortcutManagerCompat.requestPinShortcut(context, info, null)
    }

    /** Atualiza nome/ícone de atalhos já fixados depois de uma atualização do app. */
    suspend fun refresh(context: Context, repo: AppRepository, app: AppEntity) {
        runCatching {
            // só os que existem: criar um atalho novo aqui faria um app atualizado aparecer no menu do ícone do Quil sem o usuário abrir
            val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED or ShortcutManagerCompat.FLAG_MATCH_DYNAMIC).map { it.id }.toSet()
            val parts = app.links.shortcuts.filter { partId(app.id, it.id) in pinned }.map { buildPart(context, repo, app, it) }
            ShortcutManagerCompat.updateShortcuts(context, listOf(build(context, repo, app)) + parts)
            val gone = pinned.filter { it.startsWith("app_${app.id}:") && app.links.shortcuts.none { s -> partId(app.id, s.id) == it } }
            if (gone.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, gone, "Esta parte do app não existe mais")
        }
    }

    /** Pede ao launcher para fixar uma parte do app. */
    suspend fun requestPin(context: Context, repo: AppRepository, app: AppEntity, part: AppIntegration.Shortcut): Boolean =
        ShortcutManagerCompat.requestPinShortcut(context, buildPart(context, repo, app, part), null)

    private suspend fun buildPart(context: Context, repo: AppRepository, app: AppEntity, part: AppIntegration.Shortcut): ShortcutInfoCompat {
        val icon = withContext(Dispatchers.IO) { renderIcon(app, repo) }
        return ShortcutInfoCompat.Builder(context, partId(app.id, part.id)).setShortLabel(part.name.take(25)).setLongLabel("${part.name} — ${app.name}".take(60))
            .setIcon(IconCompat.createWithAdaptiveBitmap(icon)).setIntent(partIntent(context, app, part)).build()
    }

    fun partIntent(context: Context, app: AppEntity, part: AppIntegration.Shortcut): Intent = RunnerActivity.intent(context, app.id).setAction(Intent.ACTION_VIEW).apply {
        if (part.url.isNotEmpty()) putExtra(RunnerActivity.EXTRA_LAUNCH_URL, part.url) else putExtra(RunnerActivity.EXTRA_LAUNCH_ACTION, "shortcut:${part.id}")
    }

    /** O app foi aberto: entra no menu do ícone do Quil e, se recebe compartilhamentos, como destino direto no menu Compartilhar do Android. */
    suspend fun opened(context: Context, repo: AppRepository, app: AppEntity) {
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, build(context, repo, app)) }
    }

    /** O app foi removido: o atalho fica cinza com uma explicação em vez de abrir uma tela de erro. */
    fun disable(context: Context, appId: String) {
        runCatching {
            val all = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED or ShortcutManagerCompat.FLAG_MATCH_DYNAMIC).map { it.id }.filter { it.startsWith("app_$appId:") } + shortcutId(appId)
            ShortcutManagerCompat.disableShortcuts(context, all, "Este app foi removido do Quil")
            ShortcutManagerCompat.removeLongLivedShortcuts(context, all)
        }
    }

    private suspend fun build(context: Context, repo: AppRepository, app: AppEntity): ShortcutInfoCompat {
        val icon = withContext(Dispatchers.IO) { renderIcon(app, repo) }
        val intent = RunnerActivity.intent(context, app.id).setAction(Intent.ACTION_VIEW) // atalhos exigem uma action
        return ShortcutInfoCompat.Builder(context, shortcutId(app.id))
            .setShortLabel(app.name.take(25))
            .setLongLabel(app.name)
            .setIcon(IconCompat.createWithAdaptiveBitmap(icon))
            .setIntent(intent)
            .apply { if (app.links.share != null) setLongLived(true).setCategories(setOf(SHARE_CATEGORY)) }
            .build()
    }

    /**
     * Ícone adaptável (108dp, conteúdo nos 66dp centrais): o ícone do manifesto sobre fundo escuro, ou a
     * letra inicial sobre a mesma cor que a grade usa para o app.
     */
    internal fun renderIcon(app: AppEntity, repo: AppRepository): Bitmap {
        val size = 432
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val glyph = if (app.hasIcon) BitmapFactory.decodeFile(repo.iconFile(app.id).path) else null
        if (glyph != null) {
            c.drawColor(0xFF1A1E29.toInt())
            val box = (size * 66f / 108f).toInt()
            val scale = box.toFloat() / maxOf(glyph.width, glyph.height)
            val w = (glyph.width * scale).toInt().coerceAtLeast(1)
            val h = (glyph.height * scale).toInt().coerceAtLeast(1)
            c.drawBitmap(Bitmap.createScaledBitmap(glyph, w, h, true), (size - w) / 2f, (size - h) / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            val hue = ((app.name.hashCode().toLong() and 0x7fffffff) % 360).toFloat()
            c.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.55f)))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = size * 0.34f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val letter = app.name.trim().firstOrNull()?.uppercase() ?: "?"
            c.drawText(letter, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
        }
        return bmp
    }
}
