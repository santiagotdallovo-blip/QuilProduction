package com.santiovox.quilproduction

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.NotificationActionReceiver
import com.santiovox.quilproduction.runtime.Notifier
import com.santiovox.quilproduction.runtime.WebViewFactory
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * V5 M-04 no emulador: notificações com identidade por app — dois apps com a mesma tag, tags do mesmo app que colidiam
 * no hashCode, canal silenciado, progresso, ações que só chegam ao app dono (também depois de "reiniciar": a fila está em
 * disco), visibilidade na tela bloqueada e limpeza na remoção. Uma parte passa pelo SDK de verdade (Quil.notifications).
 */
@RunWith(AndroidJUnit4::class)
class NotificationsTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val nm = c.getSystemService(NotificationManager::class.java)
    private val notifier get() = c.container.notifier

    @Before
    fun grant() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(c.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After
    fun tearDown() {
        quil.installedIds().forEach { notifier.forget(it) }
        quil.cleanUp()
    }

    /** API 26+: getNotificationChannelGroup(String) só existe da 28. */
    private fun group(id: String) = nm.notificationChannelGroups.firstOrNull { it.id == id }

    private fun active(appId: String): List<StatusBarNotification> = nm.activeNotifications.filter { it.tag == appId }

    private fun waitActive(appId: String, n: Int): List<StatusBarNotification> {
        val end = SystemClock.elapsedRealtime() + 5_000
        while (active(appId).size < n && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
        return active(appId)
    }

    @Test
    fun twoAppsWithTheSameTagAndCollidingTagsOfOneAppNeverReplaceEachOther() {
        val a = quil.install("Avisos A", listOf("notifications"))
        val b = quil.install("Avisos B", listOf("notifications"))
        notifier.show(a, Notifier.Options("A", "mesma tag", tag = "pedido"))
        notifier.show(b, Notifier.Options("B", "mesma tag", tag = "pedido"))
        assertEquals(1, waitActive(a.id, 1).size)
        assertEquals(1, waitActive(b.id, 1).size)
        // "Aa" e "BB" têm o mesmo hashCode: até a 4.11.0 a segunda substituía a primeira
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val i1 = notifier.show(a, Notifier.Options("A1", "x", tag = "Aa"))
        val i2 = notifier.show(a, Notifier.Options("A2", "y", tag = "BB"))
        assertNotEquals(i1, i2)
        assertEquals("as duas tags do app A coexistem", 3, waitActive(a.id, 3).size)
        // mesma tag de novo = substitui (id estável, também numa instância nova do registro, como depois de reiniciar)
        assertEquals(i1, Notifier.IdRegistry(c).idFor(a.id, "Aa"))
        notifier.show(a, Notifier.Options("A1 de novo", "z", tag = "Aa"))
        SystemClock.sleep(300)
        assertEquals(3, active(a.id).size)
        // canais do próprio app, agrupados pelo nome dele
        val ch = nm.getNotificationChannel(Notifier.channelId(a.id, "geral"))
        assertEquals(Notifier.groupId(a.id), ch.group)
        assertEquals("Avisos A", group(Notifier.groupId(a.id))?.name?.toString())
        assertNotEquals(ch.id, Notifier.channelId(b.id, "geral"))
        notifier.cancel(a.id, "Aa")
        SystemClock.sleep(300)
        assertEquals(2, active(a.id).size)
        assertEquals("cancelar no A não toca no B", 1, active(b.id).size)
    }

    @Test
    fun progressGroupVisibilityAndAMutedCategory() {
        val a = quil.install("Exportador", listOf("notifications"))
        notifier.show(a, Notifier.Options("Exportando", "40 de 100", tag = "exp", category = "progresso", progress = 40 to 100, group = "lote", visibility = "private"))
        val n = waitActive(a.id, 1).single().notification
        assertEquals(40, n.extras.getInt(Notification.EXTRA_PROGRESS))
        assertEquals(100, n.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals("${a.id}:lote", n.group)
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        assertEquals("Exportador", n.publicVersion.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("o nome do app aparece como subtítulo", "Exportador", n.extras.getString(Notification.EXTRA_SUB_TEXT))
        assertEquals(Notifier.channelId(a.id, "progresso"), n.channelId)
        notifier.show(a, Notifier.Options("Segredo", "não aparece no bloqueio", tag = "s", visibility = "secret"))
        SystemClock.sleep(300)
        assertEquals(Notification.VISIBILITY_SECRET, active(a.id).first { it.notification.extras.getString(Notification.EXTRA_TITLE) == "Segredo" }.notification.visibility)
        // o usuário silenciou a categoria "mensagem" deste app (o app não consegue mudar a importância depois de criada:
        // aqui o canal nasce silenciado, como fica depois que o usuário o desliga)
        nm.createNotificationChannel(NotificationChannel(Notifier.channelId(a.id, "mensagem"), "Mensagens", NotificationManager.IMPORTANCE_NONE))
        try {
            notifier.show(a, Notifier.Options("Oi", "x", category = "mensagem")); throw AssertionError("mostrou em canal silenciado")
        } catch (e: BridgeException) {
            assertEquals("channel_muted", e.code)
        }
        val chans = notifier.channels(a)
        val msg = (0 until chans.length()).map { chans.getJSONObject(it) }.first { it.getString("category") == "mensagem" }
        assertTrue(msg.getBoolean("muted"))
        try {
            notifier.show(a, Notifier.Options("x", "y", category = "inventada")); throw AssertionError("aceitou categoria inventada")
        } catch (e: BridgeException) {
            assertEquals("bad_args", e.code)
        }
    }

    @Test
    fun actionsReachOnlyTheirOwnAppSurviveARestartAndRemovalForgetsEverything() {
        val a = quil.install("Lista A", listOf("notifications"))
        val b = quil.install("Lista B", listOf("notifications"))
        notifier.show(a, Notifier.Options("Compras", "leite", tag = "lista", actions = listOf(Notifier.Action("feito", "Feito", open = false), Notifier.Action("adiar", "Adiar", open = false))))
        val n = waitActive(a.id, 1).single().notification
        assertEquals(listOf("Feito", "Adiar"), n.actions.map { it.title.toString() })
        n.actions[0].actionIntent.send()
        SystemClock.sleep(1500) // o receptor roda no processo principal, fora desta thread
        // "reinício": uma instância nova lê do disco
        val taken = Notifier.ActionQueue(c).take(a.id)
        assertEquals(1, taken.length())
        assertEquals("feito", taken.getJSONObject(0).getString("action"))
        assertEquals("lista", taken.getJSONObject(0).getString("tag"))
        assertEquals("o B não recebe a ação do A", 0, Notifier.ActionQueue(c).take(b.id).length())
        assertEquals("ler esvazia a fila", 0, Notifier.ActionQueue(c).take(a.id).length())
        SystemClock.sleep(300)
        assertTrue("a notificação sai depois da ação", active(a.id).isEmpty())
        // intent forjado: URI do B com extras do A é ignorado
        c.sendBroadcast(
            Intent(c, NotificationActionReceiver::class.java).setData(Notifier.uri(b.id, 1, "feito"))
                .putExtra(Notifier.EXTRA_APP, a.id).putExtra(Notifier.EXTRA_ACTION, "feito"),
        )
        SystemClock.sleep(800)
        assertEquals(0, Notifier.ActionQueue(c).take(a.id).length())
        assertEquals(0, Notifier.ActionQueue(c).take(b.id).length())

        // pelo SDK: o app mostra com ações e lê com takeActions (onde há um motor com a ponte segura: WebView 83+ ou o GeckoView)
        if (WebViewFactory.homeNotice(c)?.second != true) sdkPart(a)

        removalForgetsEverything(a)
    }

    private fun sdkPart(a: com.santiovox.quilproduction.data.AppEntity) {
        val s = quil.open(a)
        s.obj("await Quil.notifications.show({ tag: 'sdk', title: 'Pelo SDK', body: 'b', actions: [{ id: 'ok', title: 'OK', open: false }], category: 'lembrete' }); return {};")
        val viaSdk = waitActive(a.id, 1).single { it.notification.extras.getString(Notification.EXTRA_TITLE) == "Pelo SDK" }.notification
        assertEquals(Notifier.channelId(a.id, "lembrete"), viaSdk.channelId)
        viaSdk.actions.single().actionIntent.send()
        SystemClock.sleep(1200)
        val r = s.js("return await Quil.notifications.takeActions();") as JSONArray
        assertEquals("ok", r.getJSONObject(0).getString("action"))
        val bad = runCatching { s.obj("await Quil.notifications.show({ title: 'x', actions: [{id:'1',title:'a'},{id:'2',title:'b'},{id:'3',title:'c'},{id:'4',title:'d'}] }); return {};") }.exceptionOrNull()
        assertTrue("4 ações recusadas: $bad", bad is JsError && bad.code == "bad_args")
        s.close()
    }

    private fun removalForgetsEverything(a: com.santiovox.quilproduction.data.AppEntity) {
        // remoção: notificações, canais, ids e fila do app somem
        notifier.show(a, Notifier.Options("Antes de remover", "x", tag = "r", actions = listOf(Notifier.Action("z", "Z", open = false))))
        waitActive(a.id, 1)
        notifier.actions.add(a.id, "pendente", null, 1)
        notifier.forget(a.id)
        SystemClock.sleep(300)
        assertTrue(active(a.id).isEmpty())
        assertNull(group(Notifier.groupId(a.id)))
        assertNull(Notifier.IdRegistry(c).existing(a.id, "r"))
        assertEquals(0, Notifier.ActionQueue(c).take(a.id).length())
    }

    @Test
    fun imageConversationAndARouteThatReachesTheOpenPageAtOnce() {
        org.junit.Assume.assumeTrue("nenhum motor abre apps neste aparelho: ${WebViewFactory.unsupportedReason()}", WebViewFactory.homeNotice(c)?.second != true)
        val a = quil.install("Conversas", listOf("notifications"))
        val s = quil.open(a)
        // imagem PNG gerada pelo próprio app (canvas), gravada nos arquivos dele
        s.obj(
            """
            const c = document.createElement('canvas'); c.width = 64; c.height = 32;
            const g = c.getContext('2d'); g.fillStyle = '#c00'; g.fillRect(0, 0, 64, 32);
            const b = await new Promise(r => c.toBlob(r, 'image/png'));
            await Quil.fs.writeFile('foto.png', new Uint8Array(await b.arrayBuffer()));
            window.__acoes = [];
            Quil.notifications.onAction(x => window.__acoes.push(x));
            await Quil.notifications.show({ tag: 'img', title: 'Foto', body: 'legenda', image: 'foto.png' });
            await Quil.notifications.show({ tag: 'chat', title: 'Grupo', category: 'mensagem', route: '#/conversa/7',
              messages: [{ from: 'Ana', text: 'oi', at: 1000 }, { from: '', text: 'olá', at: 2000 }] });
            return {};
            """.trimIndent(),
        )
        val list = waitActive(a.id, 2)
        val img = list.single { it.notification.extras.getString(Notification.EXTRA_TITLE) == "Foto" }.notification
        // até a API 30 vem como Bitmap; da 31 em diante o sistema guarda como Icon (EXTRA_PICTURE_ICON)
        @Suppress("DEPRECATION")
        val width = (img.extras.get(Notification.EXTRA_PICTURE) as? android.graphics.Bitmap)?.width
            ?: (img.extras.get("android.pictureIcon") as? android.graphics.drawable.Icon)?.loadDrawable(c)?.intrinsicWidth
            ?: throw AssertionError("sem imagem; extras: " + img.extras.keySet().joinToString { "$it=${img.extras.get(it)?.javaClass?.simpleName}" })
        assertTrue("imagem grande presente: $width", width > 0)
        assertEquals("BigPictureStyle", img.extras.getString(Notification.EXTRA_TEMPLATE)?.substringAfterLast('$'))
        // no estilo de conversa o sistema troca android.title; o título do grupo fica em EXTRA_CONVERSATION_TITLE
        val chat = list.single { it.notification.extras.getString(Notification.EXTRA_TEMPLATE)?.endsWith("MessagingStyle") == true }.notification
        assertEquals("Grupo", chat.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString())
        val msgs = chat.extras.getParcelableArray(Notification.EXTRA_MESSAGES)!!
        assertEquals(2, msgs.size)
        assertEquals("oi", (msgs[0] as android.os.Bundle).getCharSequence("text").toString())
        // toque no corpo: abre o app (a página já aberta) e entrega a rota na hora, sem precisar sair e voltar
        chat.contentIntent.send()
        val end = SystemClock.elapsedRealtime() + 8_000
        var got = JSONArray()
        while (got.length() == 0 && SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(300)
            got = s.js("return window.__acoes;") as JSONArray
        }
        assertEquals("rota entregue: $got", "#/conversa/7", got.getJSONObject(0).getString("route"))
        assertEquals("abrir", got.getJSONObject(0).getString("action"))
        assertEquals("chat", got.getJSONObject(0).getString("tag"))
        // imagem que não existe / que não é imagem / ação reservada
        val e1 = runCatching { s.obj("await Quil.notifications.show({ title: 'x', image: 'nao-existe.png' }); return {};") }.exceptionOrNull()
        assertTrue("$e1", e1 is JsError && e1.code == "not_found")
        val e2 = runCatching { s.obj("await Quil.fs.writeText('falsa.png', 'texto'); await Quil.notifications.show({ title: 'x', image: 'falsa.png' }); return {};") }.exceptionOrNull()
        assertTrue("$e2", e2 is JsError && e2.code == "bad_image")
        val e3 = runCatching { s.obj("await Quil.notifications.show({ title: 'x', actions: [{ id: 'abrir', title: 'A' }] }); return {};") }.exceptionOrNull()
        assertTrue("$e3", e3 is JsError && e3.code == "bad_args")
        s.close()
    }
}
