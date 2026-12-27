package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Notificações dos apps (V5 M-04). Cada notificação mostra o NOME DO APP como subtítulo (um app não se passa pelo sistema
 * nem por outro app) e leva de volta ao app ao tocar. Limite: 10 por minuto por app.
 *
 * Identidade: cada app tem o seu GRUPO de canais no Android (o usuário silencia um app ou uma categoria dele nas
 * configurações), a tag do sistema é o id do app e o número de cada tag vem de um registro persistente por app (sem
 * `hashCode`: duas tags do mesmo app nunca se substituem). Ações levam um URI próprio por app/notificação/ação e caem numa
 * fila POR APP: a ação de um app nunca chega a outro, nem depois de reiniciar o aparelho.
 */
class Notifier(private val context: Context) {
    private val limiters = ConcurrentHashMap<String, RateLimiter>()
    private val updates = ConcurrentHashMap<String, RateLimiter>()

    /** [reply]: o usuário responde escrevendo (ou escolhendo) na própria notificação. [run]: roda na hora o script desse agendamento, com o app fechado. */
    class Action(val id: String, val title: String, val open: Boolean, val reply: Reply? = null, val run: String? = null)

    class Reply(val label: String, val choices: List<String>, val freeText: Boolean)

    /** Atualização ao vivo (Android 16+: destaque na barra de status, na tela bloqueada e no relógio). Antes disso é uma notificação fixa comum. */
    class Live(val short: String, val segments: List<Pair<Int, Int?>>, val points: List<Pair<Int, Int?>>, val tracker: android.graphics.Bitmap?)

    class Options(
        val title: String,
        val body: String,
        val tag: String? = null,
        val category: String = "geral",
        /** null = sem barra; max <= 0 = indeterminada. */
        val progress: Pair<Int, Int>? = null,
        val actions: List<Action> = emptyList(),
        val group: String? = null,
        /** private (padrão: na tela bloqueada só "Nova notificação de <app>"), public ou secret. */
        val visibility: String = "private",
        val silent: Boolean = false,
        /** Imagem grande (arquivo do app, já lido e reduzido). */
        val image: android.graphics.Bitmap? = null,
        /** Conversa: (autor, texto, quando). Autor "" = o próprio usuário. */
        val messages: List<Triple<String, String, Long>> = emptyList(),
        /** Tela do app a abrir ao tocar (o app recebe em onAction como {action: "abrir", route}). */
        val route: String? = null,
        /** Ícone à direita; null = o ícone do app. */
        val icon: android.graphics.Bitmap? = null,
        /** Símbolo da barra de status (só a transparência conta); null = a inicial do app. */
        val badge: android.graphics.Bitmap? = null,
        val color: Int? = null,
        val live: Live? = null,
        /** Fica até o app tirar (o usuário ainda pode dispensar do Android 14 em diante). */
        val ongoing: Boolean = false,
    )

    fun enabled(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun show(app: AppEntity, rawTitle: String, rawBody: String, tag: String?): Int = show(app, Options(rawTitle, rawBody, tag))

    @SuppressLint("MissingPermission") // POST_NOTIFICATIONS é verificado por enabled() antes
    fun show(app: AppEntity, o: Options): Int {
        if (!enabled()) throw BridgeException("notifications_disabled", "As notificações do Quil estão desligadas no Android")
        val category = CATEGORIES[o.category] ?: throw BridgeException("bad_args", "category deve ser ${CATEGORIES.keys.joinToString()}")
        if (o.actions.size > 3) throw BridgeException("bad_args", "no máximo 3 ações")
        if (o.visibility !in setOf("private", "public", "secret")) throw BridgeException("bad_args", "visibility deve ser private, public ou secret")
        val channel = ensureChannel(app, o.category, category)
        if (muted(channel)) {
            throw BridgeException("channel_muted", "O usuário silenciou as notificações «${category.label}» de ${app.name} nas configurações do Android")
        }
        // atualizar uma notificação que já está na tela (progresso, corrida, entrega) não é uma notificação nova
        val shown = o.tag != null && ids.existing(app.id, o.tag)?.let { n -> pacer.holds(app.id, n) || context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.tag == app.id && it.id == n } } == true
        val updating = shown && (o.live != null || o.progress != null)
        val limiter = if (updating) updates.getOrPut(app.id) { RateLimiter(240, 60_000) } else limiters.getOrPut(app.id) { RateLimiter(10, 60_000) }
        if (!limiter.tryAcquire()) throw BridgeException("rate_limited", "Notificações demais (máx. ${if (updating) "240 atualizações" else "10"} por minuto)")

        val title = clean(o.title, 80).ifEmpty { app.name }
        val body = clean(o.body, 400)
        val id = ids.idFor(app.id, o.tag)
        // O data do intent identifica o app na RunnerActivity (quil://app/<id>) e é por ele que o Android acha a janela já aberta: nada pode ser
        // acrescentado ali, ou o toque abriria uma SEGUNDA cópia do app. O que distingue os PendingIntents é o número do pedido.
        val open = PendingIntent.getActivity(
            context, request(id, 0),
            appIntent(app.id).also { if (o.route != null) it.putExtras(actionExtras(app.id, id, OPEN, o.tag, true)).putExtra(EXTRA_ROUTE, o.route) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val small = smallIcon(app, o.badge)
        val sticky = o.progress != null || o.live != null || o.ongoing
        val b = NotificationCompat.Builder(context, channel)
            .setSmallIcon(small)
            .setLargeIcon(o.icon ?: largeIcon(app))
            .setColor(o.color ?: appColor(app))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(
                when {
                    o.messages.isNotEmpty() -> NotificationCompat.MessagingStyle(androidx.core.app.Person.Builder().setName("Você").build()).also { st ->
                        st.conversationTitle = title
                        o.messages.takeLast(10).forEach { (from, text, at) ->
                            st.addMessage(clean(text, 400), at, if (from.isEmpty()) null else androidx.core.app.Person.Builder().setName(clean(from, 40)).build())
                        }
                    }
                    o.image != null -> NotificationCompat.BigPictureStyle().bigPicture(o.image).setSummaryText(body)
                    else -> NotificationCompat.BigTextStyle().bigText(body)
                },
            )
            .setSubText(app.name)
            .setContentIntent(open)
            .setAutoCancel(!sticky)
            .setOngoing(o.ongoing || o.live != null)
            .setOnlyAlertOnce(o.silent || sticky)
            .setCategory(category.androidCategory)
            .setVisibility(
                when (o.visibility) {
                    "public" -> NotificationCompat.VISIBILITY_PUBLIC
                    "secret" -> NotificationCompat.VISIBILITY_SECRET
                    else -> NotificationCompat.VISIBILITY_PRIVATE
                },
            )
        if (o.visibility == "private") {
            b.setPublicVersion(
                NotificationCompat.Builder(context, channel).setSmallIcon(small).setLargeIcon(largeIcon(app)).setColor(o.color ?: appColor(app))
                    .setContentTitle(app.name).setContentText("Nova notificação").build(),
            )
        }
        o.progress?.let { (value, max) ->
            if (max <= 0) b.setProgress(0, 0, true) else b.setProgress(max, value.coerceIn(0, max), false)
        }
        // agrupamento só dentro do próprio app: a chave leva o id do app
        o.group?.let { b.setGroup("${app.id}:${clean(it, 40)}") }
        o.actions.forEachIndexed { index, a ->
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            // Android 12+: abrir activity a partir de um receptor tocado na notificação é bloqueado ("trampolim"); então a ação
            // que abre o app vai DIRETO para a RunnerActivity, e a que não abre vai ao receptor (que só guarda na fila)
            val pi = if (a.open) {
                PendingIntent.getActivity(context, request(id, index + 1), appIntent(app.id).putExtras(actionExtras(app.id, id, a.id, o.tag, !sticky)), flags)
            } else {
                val intent = Intent(context, NotificationActionReceiver::class.java).setData(uri(app.id, id, a.id))
                    .putExtras(actionExtras(app.id, id, a.id, o.tag, !sticky && a.reply == null))
                if (a.run != null) intent.putExtra(EXTRA_RUN, a.run)
                // o Android escreve a resposta no intent: só este precisa ser mutável, e ele é explícito (vai direto ao receptor do Quil)
                PendingIntent.getBroadcast(context, 0, intent, if (a.reply != null) (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT else flags)
            }
            if (a.reply == null) b.addAction(0, a.title, pi) else b.addAction(
                NotificationCompat.Action.Builder(0, a.title, pi).setAllowGeneratedReplies(a.reply.freeText).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .addRemoteInput(androidx.core.app.RemoteInput.Builder(REPLY_KEY).setLabel(a.reply.label.ifEmpty { a.title }).setAllowFreeFormInput(a.reply.freeText)
                        .apply { if (a.reply.choices.isNotEmpty()) setChoices(a.reply.choices.toTypedArray()) }.build()).build(),
            )
        }
        val n = b.build().let { base -> if (o.live != null && Build.VERSION.SDK_INT >= 36) promote(base, o, o.live) else base }
        pacer.post(app.id, id, n, shown)
        return id
    }

    /** O Android 16+ só destaca o que cumpre as regras dele: fixa, com título, sem cor de fundo, sem desenho próprio e fora de canal mínimo. */
    @androidx.annotation.RequiresApi(36)
    private fun promote(base: android.app.Notification, o: Options, live: Live): android.app.Notification {
        val b = android.app.Notification.Builder.recoverBuilder(context, base)
        val style = android.app.Notification.ProgressStyle().setStyledByProgress(true)
        for ((length, color) in live.segments) style.addProgressSegment(android.app.Notification.ProgressStyle.Segment(length).apply { if (color != null) setColor(color) })
        for ((at, color) in live.points) style.addProgressPoint(android.app.Notification.ProgressStyle.Point(at).apply { if (color != null) setColor(color) })
        live.tracker?.let { style.setProgressTrackerIcon(android.graphics.drawable.Icon.createWithBitmap(it)) }
        o.progress?.let { (value, max) ->
            val total = if (live.segments.isNotEmpty()) live.segments.sumOf { it.first } else 100
            if (max <= 0) style.setProgressIndeterminate(true) else style.setProgress((value.toLong() * total / max).toInt().coerceIn(0, total))
        }
        if (o.progress != null || live.segments.isNotEmpty()) b.setStyle(style)
        if (live.short.isNotEmpty()) b.setShortCriticalText(live.short)
        // setRequestPromotedOngoing só existe na biblioteca 37; o pedido é este extra, público e documentado
        return b.addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) }).build()
    }

    /** O que o Android fez com a atualização ao vivo, sem adivinhar: destacada, ou por que não. */
    fun liveState(appId: String, id: Int): JSONObject {
        if (Build.VERSION.SDK_INT < 36) return JSONObject().put("promoted", false).put("reason", "o destaque existe do Android 16 em diante; aqui é uma notificação fixa comum")
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.canPostPromotedNotifications()) return JSONObject().put("promoted", false).put("reason", "o usuário desligou as atualizações ao vivo do Quil no Android")
        // o Android publica em outra thread: espera um pouco pela notificação aparecer
        repeat(10) {
            nm.activeNotifications.firstOrNull { it.tag == appId && it.id == id }?.notification?.let { n ->
                val on = n.flags and android.app.Notification.FLAG_PROMOTED_ONGOING != 0
                if (on || it == 9) return JSONObject().put("promoted", on).apply { if (!on) put("reason", if (n.hasPromotableCharacteristics()) "o Android não destacou esta agora" else "a notificação não cumpre as regras de destaque do Android") }
            }
            android.os.SystemClock.sleep(50)
        }
        return JSONObject().put("promoted", false).put("reason", "a notificação ainda não apareceu")
    }

    /** Depois de responder, a notificação pararia num "enviando…" eterno se ninguém a publicasse de novo: mostra a resposta dada. */
    internal fun answered(appId: String, id: Int, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val n = nm.activeNotifications.firstOrNull { it.tag == appId && it.id == id }?.notification ?: return
        pacer.post(appId, id, android.app.Notification.Builder.recoverBuilder(context, n).setRemoteInputHistory(arrayOf<CharSequence>(text)).setOnlyAlertOnce(true).build(), true)
    }

    fun cancel(appId: String, tag: String) {
        ids.existing(appId, tag)?.let { pacer.drop(appId, it); NotificationManagerCompat.from(context).cancel(appId, it) }
    }

    fun cancelAll(appId: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        pacer.drop(appId, null)
        nm.activeNotifications.filter { it.tag == appId }.forEach { nm.cancel(appId, it.id) }
    }

    /** Estado de cada categoria do app no Android (o usuário pode silenciar uma ou o app inteiro). */
    fun channels(app: AppEntity): JSONArray {
        val nm = context.getSystemService(NotificationManager::class.java)
        val groupBlocked = Build.VERSION.SDK_INT >= 28 && nm.getNotificationChannelGroup(groupId(app.id))?.isBlocked == true
        return JSONArray(CATEGORIES.map { (key, c) ->
            val ch = nm.getNotificationChannel(channelId(app.id, key))
            JSONObject().put("category", key).put("label", c.label).put("created", ch != null)
                .put("muted", groupBlocked || (ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE))
        })
    }

    /** Remoção do app: notificações, canais, ids e ações pendentes somem. */
    fun forget(appId: String) {
        cancelAll(appId)
        val nm = context.getSystemService(NotificationManager::class.java)
        runCatching { nm.deleteNotificationChannelGroup(groupId(appId)) }
        CATEGORIES.keys.forEach { runCatching { nm.deleteNotificationChannel(channelId(appId, it)) } }
        ids.forget(appId)
        actions.take(appId)
    }

    /**
     * O Android descarta em silêncio as atualizações de notificação que passam de 5 por segundo, somando todos os apps do Quil: numa rajada, a
     * ÚLTIMA (a que importa) sumia. Aqui saem no máximo 4 por segundo e, para cada notificação, a mais nova substitui a que esperava.
     */
    private inner class Pacer {
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val waiting = LinkedHashMap<Pair<String, Int>, android.app.Notification>()
        private var next = 0L

        @Synchronized fun holds(appId: String, id: Int) = (appId to id) in waiting

        @Synchronized fun post(appId: String, id: Int, n: android.app.Notification, update: Boolean) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!update || (waiting.isEmpty() && now >= next)) { waiting.remove(appId to id); if (update) next = now + GAP; send(appId, id, n); return }
            waiting[appId to id] = n
            if (waiting.size == 1) main.postDelayed(::drain, (next - now).coerceAtLeast(0))
        }

        @Synchronized private fun drain() {
            val (key, n) = waiting.entries.firstOrNull() ?: return
            waiting.remove(key)
            next = android.os.SystemClock.elapsedRealtime() + GAP
            send(key.first, key.second, n)
            if (waiting.isNotEmpty()) main.postDelayed(::drain, GAP)
        }

        @Synchronized fun drop(appId: String, id: Int?) { waiting.keys.removeAll { it.first == appId && (id == null || it.second == id) } }

        private fun send(appId: String, id: Int, n: android.app.Notification) = runCatching { context.getSystemService(NotificationManager::class.java).notify(appId, id, n) }
    }

    private val pacer = Pacer()
    val ids = IdRegistry(context)
    val actions = ActionQueue(context)

    private fun appIntent(appId: String): Intent = RunnerActivity.intent(context, appId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Número único por notificação e botão, dentro do app (o app vai no data): 0 é o toque no corpo. */
    private fun request(id: Int, index: Int) = id * 8 + index

    private fun actionExtras(appId: String, id: Int, action: String, tag: String?, autoCancel: Boolean) = android.os.Bundle().apply {
        putString(EXTRA_APP, appId); putInt(EXTRA_ID, id); putString(EXTRA_ACTION, action); putString(EXTRA_TAG, tag)
        putBoolean(EXTRA_AUTO_CANCEL, autoCancel)
    }

    /** Ação tocada que abriu o app (vinda da RunnerActivity): confere que o intent é do PRÓPRIO app e guarda na fila dele. */
    fun deliverFromActivity(appId: String, intent: Intent) {
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        if (intent.getStringExtra(EXTRA_APP) != appId) return
        val id = intent.getIntExtra(EXTRA_ID, 0)
        actions.add(appId, action, intent.getStringExtra(EXTRA_TAG), id, intent.getStringExtra(EXTRA_ROUTE))
        if (intent.getBooleanExtra(EXTRA_AUTO_CANCEL, true)) NotificationManagerCompat.from(context).cancel(appId, id)
        // o mesmo intent pode voltar (rotação, recriação): entrega uma vez só
        intent.removeExtra(EXTRA_ACTION)
    }

    private var legacyChannelChecked = false

    // Cada app com o próprio rosto: o ícone dele ao lado do texto e a inicial dele na barra de status (o Android só usa o contorno do
    // símbolo pequeno, então um ícone colorido viraria um borrão).
    internal fun largeIcon(app: AppEntity): android.graphics.Bitmap = android.graphics.Bitmap.createScaledBitmap(Shortcuts.renderIcon(app, context.container.repository), 192, 192, true)

    internal fun appColor(app: AppEntity): Int = android.graphics.Color.HSVToColor(floatArrayOf(((app.name.hashCode().toLong() and 0x7fffffff) % 360).toFloat(), 0.55f, 0.75f))

    internal fun smallIcon(app: AppEntity, badge: android.graphics.Bitmap?): androidx.core.graphics.drawable.IconCompat {
        if (badge != null) return androidx.core.graphics.drawable.IconCompat.createWithBitmap(badge)
        val size = 96
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        c.drawRoundRect(4f, 4f, size - 4f, size - 4f, 26f, 26f, p)
        // a inicial é recortada do quadro: continua legível quando o Android pinta tudo de uma cor só
        p.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        p.textSize = 66f; p.typeface = android.graphics.Typeface.DEFAULT_BOLD; p.textAlign = android.graphics.Paint.Align.CENTER
        val name = app.name.trim(); val letter = if (name.isEmpty()) "Q" else name.substring(0, name.offsetByCodePoints(0, 1)).uppercase()
        c.drawText(letter, size / 2f, size / 2f - (p.descent() + p.ascent()) / 2f, p)
        return androidx.core.graphics.drawable.IconCompat.createWithBitmap(bmp)
    }

    /** Canal silencioso da reprodução (tela bloqueada, fone, relógio). null = o usuário silenciou. */
    internal fun mediaChannel(app: AppEntity): String? = ensureChannel(app, "midia", CATEGORIES.getValue("midia")).takeUnless { muted(it) }

    private fun ensureChannel(app: AppEntity, key: String, c: Category): String {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!legacyChannelChecked) {
            legacyChannelChecked = true
            if (nm.getNotificationChannel(CHANNEL_ID) != null) runCatching { nm.deleteNotificationChannel(CHANNEL_ID) }
        }
        val gid = groupId(app.id)
        // getNotificationChannelGroup(String) só existe da API 28; a lista de grupos existe desde a 26 (achado no Android 8)
        if (nm.notificationChannelGroups.firstOrNull { it.id == gid }?.name?.toString() != app.name) {
            nm.createNotificationChannelGroup(NotificationChannelGroup(gid, app.name))
        }
        val id = channelId(app.id, key)
        if (nm.getNotificationChannel(id) == null) {
            nm.createNotificationChannel(NotificationChannel(id, c.label, c.importance).apply { group = gid; description = "${c.label} de ${app.name}" })
        }
        return id
    }

    private fun muted(channel: String): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = nm.getNotificationChannel(channel) ?: return false
        if (ch.importance == NotificationManager.IMPORTANCE_NONE) return true
        return Build.VERSION.SDK_INT >= 28 && ch.group != null && nm.getNotificationChannelGroup(ch.group)?.isBlocked == true
    }

    private fun clean(s: String, max: Int) = s.filter { !it.isISOControl() || it == '\n' }.trim().take(max)

    class Category(val label: String, val importance: Int, val androidCategory: String?)

    /**
     * Estado em arquivo JSON com trava de arquivo: o processo principal e o `:selado` (apps offline estritos) leem e gravam
     * o mesmo estado sem o cache por processo do SharedPreferences.
     */
    class LockedJson(private val file: File) {
        // FileChannel.lock é por processo: duas threads do MESMO processo dariam OverlappingFileLockException, então há também
        // um monitor dentro do processo
        fun <T> update(fn: (JSONObject) -> T): T = synchronized(MONITOR) {
            file.parentFile?.mkdirs()
            RandomAccessFile(file, "rw").use { raf ->
                raf.channel.lock().use {
                    val bytes = ByteArray(raf.length().toInt())
                    raf.readFully(bytes)
                    val obj = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrDefault(JSONObject())
                    val before = obj.toString()
                    val r = fn(obj)
                    val after = obj.toString()
                    if (after != before) {
                        val out = after.toByteArray(Charsets.UTF_8)
                        raf.setLength(0); raf.seek(0); raf.write(out)
                    }
                    r
                }
            }
        }

        private companion object { val MONITOR = Any() }
    }

    /** Número estável por (app, tag), persistente; sem tag, um número novo a cada chamada. */
    class IdRegistry(context: Context) {
        private val store = LockedJson(File(context.filesDir, "notificacoes/ids.json"))

        fun idFor(appId: String, tag: String?): Int = store.update { root ->
            val app = root.optJSONObject(appId) ?: JSONObject().also { root.put(appId, it) }
            val tags = app.optJSONObject("tags") ?: JSONObject().also { app.put("tags", it) }
            if (tag != null && tags.has(tag)) return@update tags.getInt(tag)
            val next = app.optInt("next", 1)
            val id = if (next >= MAX_ID) 1 else next
            app.put("next", id + 1)
            if (tag != null) {
                // poucas tags por app: acima do limite sai a de número mais antigo (a notificação dela pode ser substituída)
                if (tags.length() >= MAX_TAGS) tags.keys().asSequence().toList().minByOrNull { tags.getInt(it) }?.let { tags.remove(it) }
                tags.put(tag, id)
            }
            id
        }

        fun existing(appId: String, tag: String): Int? = store.update { root ->
            root.optJSONObject(appId)?.optJSONObject("tags")?.takeIf { it.has(tag) }?.getInt(tag)
        }

        fun forget(appId: String) = store.update { it.remove(appId); Unit }
    }

    /** Ações tocadas, por app, guardadas em disco até o app ler (Quil.notifications.takeActions). */
    class ActionQueue(context: Context) {
        private val store = LockedJson(File(context.filesDir, "notificacoes/acoes.json"))

        private val listeners = ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<() -> Unit>>()

        /** Aviso no MESMO processo (página aberta no processo principal); o selado lê a fila ao voltar à tela. */
        fun listen(appId: String, fn: () -> Unit): java.io.Closeable {
            listeners.getOrPut(appId) { java.util.concurrent.CopyOnWriteArrayList() }.add(fn)
            return java.io.Closeable { listeners[appId]?.remove(fn) }
        }

        fun add(appId: String, action: String, tag: String?, id: Int, route: String? = null, text: String? = null) {
            addStored(appId, action, tag, id, route, text)
            listeners[appId]?.forEach { runCatching { it() } }
        }

        private fun addStored(appId: String, action: String, tag: String?, id: Int, route: String?, text: String?) = store.update { root ->
            val arr = root.optJSONArray(appId) ?: JSONArray().also { root.put(appId, it) }
            arr.put(
                JSONObject().put("action", action).put("tag", tag ?: JSONObject.NULL).put("id", id).put("at", System.currentTimeMillis())
                    .apply { if (route != null) put("route", route); if (text != null) put("text", text) },
            )
            while (arr.length() > 50) arr.remove(0)
            Unit
        }

        fun take(appId: String): JSONArray = store.update { root -> (root.remove(appId) as? JSONArray) ?: JSONArray() }
    }

    companion object {
        private const val GAP = 250L
        /** Canal antigo (até 4.11.0), apagado na primeira notificação nova. */
        const val CHANNEL_ID = "quil_apps"
        const val MAX_TAGS = 200
        const val MAX_ID = 1_000_000
        const val EXTRA_APP = "quil.app"
        const val EXTRA_ID = "quil.notif.id"
        const val EXTRA_ACTION = "quil.notif.action"
        const val EXTRA_TAG = "quil.notif.tag"
        const val EXTRA_AUTO_CANCEL = "quil.notif.autoCancel"
        const val EXTRA_ROUTE = "quil.notif.route"
        const val EXTRA_RUN = "quil.notif.run"
        const val REPLY_KEY = "quil.resposta"
        /** Ação reservada: toque no corpo de uma notificação com route. */
        const val OPEN = "abrir"

        val CATEGORIES = linkedMapOf(
            "geral" to Category("Avisos", NotificationManager.IMPORTANCE_DEFAULT, null),
            "mensagem" to Category("Mensagens", NotificationManager.IMPORTANCE_HIGH, NotificationCompat.CATEGORY_MESSAGE),
            "lembrete" to Category("Lembretes", NotificationManager.IMPORTANCE_DEFAULT, NotificationCompat.CATEGORY_REMINDER),
            "progresso" to Category("Progresso", NotificationManager.IMPORTANCE_LOW, NotificationCompat.CATEGORY_PROGRESS),
            "midia" to Category("Reprodução", NotificationManager.IMPORTANCE_LOW, NotificationCompat.CATEGORY_TRANSPORT),
        )

        fun groupId(appId: String) = "quil_app_$appId"
        fun channelId(appId: String, category: String) = "quil_app_${appId}_$category"
        fun uri(appId: String, id: Int, action: String): Uri = Uri.Builder().scheme("quil-notif").authority(appId).appendPath(id.toString()).appendPath(action).build()
    }
}

/** Ação de notificação que NÃO abre o app: confere que o app existe e guarda a ação na fila DELE. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val data = intent.data ?: return
        // a identidade vem do URI que o próprio Quil montou (o receptor não é exportado); os extras têm de concordar
        val appId = data.authority ?: return
        val id = data.pathSegments.getOrNull(0)?.toIntOrNull() ?: return
        val action = data.pathSegments.getOrNull(1) ?: return
        if (intent.getStringExtra(Notifier.EXTRA_APP) != appId || intent.getStringExtra(Notifier.EXTRA_ACTION) != action) return
        val container = context.applicationContext.container
        val app = runBlocking { container.repository.get(appId) } ?: return
        val text = androidx.core.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.REPLY_KEY)?.toString()?.take(4_000)
        container.notifier.actions.add(app.id, action, intent.getStringExtra(Notifier.EXTRA_TAG), id, text = text)
        if (text != null) container.notifier.answered(app.id, id, text)
        intent.getStringExtra(Notifier.EXTRA_RUN)?.let { job -> runBlocking { Scheduler.runNow(context.applicationContext, app.id, job, action, text) } }
        if (intent.getBooleanExtra(Notifier.EXTRA_AUTO_CANCEL, true)) NotificationManagerCompat.from(context).cancel(app.id, id)
    }
}
