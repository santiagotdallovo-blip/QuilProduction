package com.santiovox.quilproduction.runtime

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Rational
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Janela compacta do Android (picture-in-picture): o app continua à vista num canto, por cima de outros apps, sem a permissão de sobreposição.
 * O Android decide o tamanho e a posição e não entrega toques à página enquanto ela está compacta: os controles são os botões declarados aqui.
 */
object PipModule {
    private val ICONS = mapOf(
        "play" to android.R.drawable.ic_media_play, "pause" to android.R.drawable.ic_media_pause, "next" to android.R.drawable.ic_media_next,
        "previous" to android.R.drawable.ic_media_previous, "forward" to android.R.drawable.ic_media_ff, "rewind" to android.R.drawable.ic_media_rew,
        "close" to android.R.drawable.ic_menu_close_clear_cancel, "add" to android.R.drawable.ic_menu_add, "send" to android.R.drawable.ic_menu_send,
        "mic" to android.R.drawable.ic_btn_speak_now, "camera" to android.R.drawable.ic_menu_camera, "info" to android.R.drawable.ic_menu_info_details,
    )
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(String, JSONObject) -> Unit>>()

    fun supported(c: Context) = c.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    fun emit(appId: String, event: String, data: JSONObject) { listeners[appId]?.forEach { runCatching { it(event, data) } } }

    fun action(appId: String) = "com.santiovox.quilproduction.PIP.$appId"

    private suspend fun params(ctx: BridgeContext, p: JSONObject): PictureInPictureParams.Builder {
        val b = PictureInPictureParams.Builder()
        p.optJSONArray("aspect")?.let { a ->
            val w = a.optDouble(0, 0.0); val h = a.optDouble(1, 0.0)
            if (w <= 0 || h <= 0) throw BridgeException("bad_args", "aspect: [largura, altura]")
            // o Android recusa proporções fora de 1:2,39 a 2,39:1; a mais próxima serve melhor que um erro
            b.setAspectRatio(Rational(((w / h).coerceIn(1 / 2.38, 2.38) * 10_000).toInt(), 10_000))
        }
        p.optJSONArray("actions")?.let { a ->
            val max = ctx.services.host.hostActivity?.maxNumPictureInPictureActions ?: 3
            if (a.length() > max) throw BridgeException("bad_args", "actions: este aparelho mostra no máximo $max")
            b.setActions((0 until a.length()).map { i ->
                val o = a.optJSONObject(i) ?: throw BridgeException("bad_args", "actions[$i] deve ser {id, title, icon}")
                val id = o.optString("id"); val title = o.optString("title").trim().take(40)
                if (!Regex("[A-Za-z0-9_.-]{1,40}").matches(id) || title.isEmpty()) throw BridgeException("bad_args", "actions[$i]: id (letras, números, _ . -) e title")
                val icon = o.optString("iconB64").takeIf { it.isNotEmpty() && it.length < 400_000 }?.let { b64 ->
                    withContext(Dispatchers.IO) { runCatching { Base64.decode(b64, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull() }?.let { Icon.createWithBitmap(it) }
                } ?: Icon.createWithResource(ctx.services.context, ICONS[o.optString("icon")] ?: throw BridgeException("bad_args", "actions[$i].icon: ${ICONS.keys.joinToString()} ou iconB64"))
                val pi = PendingIntent.getBroadcast(ctx.services.context, 0, Intent(action(ctx.app.id)).setPackage(ctx.services.context.packageName).setData(Uri.parse("quil-pip://${ctx.app.id}/$id")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                RemoteAction(icon, title, title, pi).apply { isEnabled = o.optBoolean("enabled", true) }
            })
        }
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(p.optBoolean("auto")).setSeamlessResizeEnabled(p.optBoolean("seamless", true))
        return b
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["display.pip"] = BridgeMethod { ctx, p ->
            if (!supported(ctx.services.context)) throw BridgeException("unsupported", "Este aparelho não tem janela compacta")
            val built = params(ctx, p).build()
            val enter = p.optBoolean("enter", true)
            val ok = ctx.services.host.pictureInPicture(built, enter, p.optBoolean("auto"))
            if (enter && !ok) throw BridgeException("refused", "O Android não abriu a janela compacta: o app precisa estar à vista, e o usuário pode ter desligado o recurso em Configurações → Apps → Quil Production")
            ctx.audit("display", if (enter) "janela compacta" else "janela compacta preparada")
            JSONObject().put("active", ok && enter).put("auto", p.optBoolean("auto"))
        }
        m["display.pipListen"] = BridgeMethod { ctx, _ ->
            val sid = ctx.streams.newId("pip")
            val streams = ctx.streams
            val fn: (String, JSONObject) -> Unit = { ev, d -> streams.emit(sid, ev, d) }
            listeners.getOrPut(ctx.app.id) { CopyOnWriteArrayList() }.add(fn)
            streams.registerOrClose(sid, Closeable { listeners[ctx.app.id]?.remove(fn) })
            JSONObject().put("sid", sid).put("supported", supported(ctx.services.context)).put("active", ctx.services.host.hostActivity?.isInPictureInPictureMode == true)
        }
    }
}
