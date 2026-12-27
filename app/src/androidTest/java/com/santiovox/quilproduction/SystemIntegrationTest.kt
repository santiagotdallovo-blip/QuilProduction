package com.santiovox.quilproduction

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.exporter.ExportIo
import com.santiovox.quilproduction.runtime.DeviceTier
import com.santiovox.quilproduction.runtime.ModelInventory
import com.santiovox.quilproduction.runtime.QuilNotificationListener
import com.santiovox.quilproduction.runtime.ScheduleLog
import com.santiovox.quilproduction.runtime.Scheduler
import com.santiovox.quilproduction.runtime.Shortcuts
import com.santiovox.quilproduction.runtime.Triggers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 4.12.0: o app no Android. Gatilhos e histórico, notificação ao vivo e resposta, janela compacta, compartilhar, atalhos, site PWA, mídia. */
@RunWith(AndroidJUnit4::class)
class SystemIntegrationTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val nm = c.getSystemService(NotificationManager::class.java)
    private val ua get() = quil.instrumentation.uiAutomation

    private fun shell(cmd: String): String = ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(cmd)).use { String(it.readBytes()) }

    @After
    fun tearDown() {
        shell("cmd battery reset")
        shell("cmd notification disallow_listener ${QuilNotificationListener.component(c).flattenToString()}")
        quil.installedIds().forEach { c.container.notifier.forget(it) }
        quil.cleanUp()
    }

    private fun grantNotifications() { if (Build.VERSION.SDK_INT >= 33) ua.grantRuntimePermission(c.packageName, android.Manifest.permission.POST_NOTIFICATIONS) }
    private fun active(id: String): List<StatusBarNotification> = nm.activeNotifications.filter { it.tag == id }
    private fun page(name: String, manifest: String) = "<!doctype html><html lang='pt-BR'><head><meta charset='utf-8'><title>$name</title><script type=\"quil+json\">{\"id\":\"com.quil.teste.${name.lowercase()}\",\"name\":\"$name\",\"version\":\"1.0.0\",$manifest}</script></head><body><h1>$name</h1></body></html>"

    private fun nodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) { if (n != null) { out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) } }
        walk(ua.fresh().rootInActiveWindow)
        return out
    }

    private fun tapText(text: String) {
        var hit: AccessibilityNodeInfo? = null
        quil.waitFor(15_000, "«$text» na tela") { hit = nodes().firstOrNull { it.text?.toString() == text }; hit != null }
        val r = android.graphics.Rect().also { hit!!.getBoundsInScreen(it) }
        shell("input tap ${r.centerX()} ${r.centerY()}")
    }

    private fun tasks(id: String) = c.getSystemService(ActivityManager::class.java).appTasks.count { it.taskInfo?.baseIntent?.data?.toString()?.contains(id) == true }

    // ------------------------------------------------------------------ tarefas

    @Test
    fun aChargingTriggerFiresOnceWhileThePowerIsConnectedAndKeepsAHistory() {
        val app = quil.install("Gatilho", listOf("schedule"))
        val s = quil.open(app)
        shell("cmd battery unplug"); shell("cmd battery set status 3")
        val bm = c.getSystemService(BatteryManager::class.java)
        quil.waitFor(20_000, "sem carregador") { !bm.isCharging }
        s.js("await Quil.scheduler.set('carga', { when: { event: 'charging', cooldownMs: 60000 }, script: { code: 'return { causa: input.action };' } }); return 1;")
        assertEquals("bad_args", s.obj("try { await Quil.scheduler.set('x', { when: 'fone', script: { code: '1' } }); return {}; } catch (e) { return { c: e.code }; }").getString("c"))
        val key = "${app.id}/carga"
        val job = Triggers.jobId(key)
        val js = c.getSystemService(JobScheduler::class.java)
        assertNotNull("o Android recebeu o gatilho", js.getPendingJob(job))
        // forçado sem a condição: não dispara
        shell("cmd jobscheduler run -f ${c.packageName} $job"); SystemClock.sleep(1500)
        assertEquals(0, ScheduleLog.list(c, key).length())
        shell("cmd battery set ac 1"); shell("cmd battery set status 2")
        quil.waitFor(30_000, "carregando") { bm.isCharging }
        if (ScheduleLog.list(c, key).length() == 0) shell("cmd jobscheduler run -f ${c.packageName} $job")
        quil.waitFor(60_000, "o gatilho disparou e o script terminou") { ScheduleLog.list(c, key).optJSONObject(0)?.has("ms") == true }
        val h = s.js("return await Quil.scheduler.history('carga');") as JSONArray
        assertEquals("charging", h.getJSONObject(0).getString("cause")); assertEquals("ok", h.getJSONObject(0).getString("status"))
        assertEquals("charging", s.obj("return (await Quil.scheduler.result('carga')).result;").getString("causa"))
        // continua na tomada: fica armado para a PRÓXIMA vez, sem repetir
        quil.waitFor(10_000, "rearmado") { js.getPendingJob(job)?.extras?.getBoolean("gone") == true }
        shell("cmd jobscheduler run -f ${c.packageName} $job"); SystemClock.sleep(1500)
        assertEquals(1, ScheduleLog.list(c, key).length())
        // tirou da tomada: volta a esperar o carregador
        shell("cmd battery unplug"); shell("cmd battery set status 3")
        quil.waitFor(20_000, "sem carregador") { !bm.isCharging }
        shell("cmd jobscheduler run -f ${c.packageName} $job")
        quil.waitFor(10_000, "esperando o carregador de novo") { js.getPendingJob(job)?.extras?.getBoolean("gone") == false }
        assertTrue(js.getPendingJob(job)!!.isRequireCharging)
        // o usuário remove: nada fica no Android
        s.js("await Quil.scheduler.cancel('carga'); return 1;")
        assertEquals(null, js.getPendingJob(job))
        s.close()
    }

    @Test
    fun aLateTaskSaysHowLateAndWhyAndCanRunNow() {
        val app = quil.install("Atrasado", listOf("schedule"))
        val s = quil.open(app)
        s.js("await Quil.scheduler.set('a', { inMs: 3600000, repeat: 86400000, script: { code: 'return 1;' } }); await Quil.scheduler.set('f', { inMs: 3600000, script: { code: 'throw new Error(\"quebrou\");' } }); return 1;")
        runBlocking {
            val job = Scheduler.load(c).getJSONObject("${app.id}/a")
            Scheduler.put(c, app.id, "a", job.put("at", System.currentTimeMillis() - 12 * 60_000))
            Scheduler.fire(c, "${app.id}/a")
        }
        val run = (s.js("return await Quil.scheduler.history('a');") as JSONArray).getJSONObject(0)
        assertTrue("$run", run.getLong("delayMs") >= 12 * 60_000 && run.getString("delayReason").isNotEmpty())
        assertTrue("a próxima é no futuro", Scheduler.list(c, app.id).single { it.getString("id") == "a" }.getLong("at") > System.currentTimeMillis())
        s.js("await Quil.scheduler.runNow('f'); return 1;")
        quil.waitFor(60_000, "o script que quebra terminou") { ScheduleLog.list(c, "${app.id}/f").optJSONObject(0)?.optString("status") == "failed" }
        assertTrue(ScheduleLog.list(c, "${app.id}/f").getJSONObject(0).getString("error").contains("quebrou"))
        s.close()
    }

    @Test
    fun theDeviceTierReachesTheAppAndFollowsTheUserChoice() {
        val app = quil.install("Faixa")
        val s = quil.open(app)
        val auto = s.obj("return await Quil.hardware.tier();")
        assertEquals("auto", auto.getString("source")); assertTrue(auto.getString("tier") in DeviceTier.TIERS)
        DeviceTier.choose(c, "basic", app.id)
        val mine = s.obj("return await Quil.hardware.tier();")
        assertEquals("basic", mine.getString("tier")); assertEquals("user", mine.getString("source")); assertEquals(auto.getString("auto"), mine.getString("auto"))
        assertEquals("low", mine.getJSONObject("choices").getString("quality"))
        DeviceTier.forget(c, app.id)
        assertEquals("auto", s.obj("return await Quil.hardware.tier();").getString("source"))
        s.close()
    }

    // ------------------------------------------------------------------ notificações

    @Test
    fun aLiveUpdateIsShownUpdatedAndEnded() {
        grantNotifications()
        val app = quil.install("Entrega", listOf("notifications"))
        val s = quil.open(app)
        val r = s.obj("window.v = await Quil.notifications.live({ tag: 'pedido', title: 'Pedido a caminho', body: 'Chega às 19:40', short: '12 min', progress: { value: 30, max: 100 }, segments: [{ length: 40, color: '#33aa55' }, { length: 60 }], points: [{ position: 40 }] }); return v;")
        quil.waitFor(5_000, "notificação") { active(app.id).size == 1 }
        val n = active(app.id).single()
        assertTrue("fica fixa", n.notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val state = r.getJSONObject("state")
        if (Build.VERSION.SDK_INT >= 36) {
            assertEquals("ProgressStyle", n.notification.extras.getString(Notification.EXTRA_TEMPLATE)?.substringAfterLast('$'))
            assertTrue("cumpre as regras de destaque do Android: $state", n.notification.hasPromotableCharacteristics())
            assertTrue("$state", state.getBoolean("promoted") || state.getString("reason").isNotEmpty())
        } else assertFalse(state.getBoolean("promoted"))
        // vinte atualizações seguidas não batem no limite de notificações novas e não criam outra
        s.js("for (let i = 0; i < 20; i++) await v.update({ progress: { value: 40 + i, max: 100 }, short: (12 - i % 10) + ' min' }); return 1;")
        quil.waitFor(3_000, "a última da rajada aparece, mesmo com o limite do Android") { active(app.id).single().notification.extras.getInt(Notification.EXTRA_PROGRESS) == 59 }
        assertEquals(n.id, active(app.id).single().id)
        s.js("await v.end({ title: 'Entregue' }); return 1;")
        quil.waitFor(5_000, "virou uma notificação comum") { active(app.id).singleOrNull()?.let { it.notification.flags and Notification.FLAG_ONGOING_EVENT == 0 && it.notification.extras.getString(Notification.EXTRA_TITLE) == "Entregue" } == true }
        s.close()
    }

    @Test
    fun aWrittenReplyReachesTheAppAndTheScriptWithoutOpeningAnything() {
        grantNotifications()
        val app = quil.install("Conversa", listOf("notifications", "schedule"))
        val s = quil.open(app)
        s.js("await Quil.scheduler.set('responder', { inMs: 86400000, script: { code: 'return { recebi: input.text, botao: input.action };' } }); " +
            "await Quil.notifications.show({ tag: 'c1', title: 'Ana', body: 'Vem hoje?', actions: [{ id: 'resp', title: 'Responder', reply: { label: 'Escreva', choices: ['Sim', 'Não'] }, run: 'responder' }] }); return 1;")
        quil.waitFor(5_000, "notificação") { active(app.id).size == 1 }
        val action = active(app.id).single().notification.actions.single()
        val input = action.remoteInputs.single()
        assertEquals(listOf("Sim", "Não"), input.choices.map { it.toString() })
        // o mesmo que o Android faz quando o usuário toca em Enviar
        val fill = Intent()
        android.app.RemoteInput.addResultsToIntent(action.remoteInputs, fill, Bundle().apply { putCharSequence(input.resultKey, "Chego às 8") })
        action.actionIntent.send(c, 0, fill)
        var got = JSONArray()
        quil.waitFor(10_000, "a resposta na fila") { got = s.js("return (window.r = (window.r || []).concat(await Quil.notifications.takeActions()));") as JSONArray; got.length() > 0 }
        assertEquals("Chego às 8", got.getJSONObject(0).getString("text")); assertEquals("resp", got.getJSONObject(0).getString("action"))
        quil.waitFor(60_000, "o script recebeu") { (s.js("return JSON.stringify(await Quil.scheduler.result('responder'));") as? String)?.contains("Chego às 8") == true }
        // publicada de novo com a resposta: sem isso o Android ficaria em "enviando…"
        assertEquals("Chego às 8", active(app.id).single().notification.extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)?.firstOrNull()?.toString())
        s.close()
    }

    @Test
    fun touchingANotificationReturnsToTheSameWindow() {
        grantNotifications()
        val app = quil.install("Janela", listOf("notifications"))
        val s = quil.open(app)
        s.js("window.marca = 41; window.acoes = []; Quil.notifications.onAction(a => acoes.push(a.action)); await Quil.notifications.show({ tag: 'a', title: 'Oi', route: '#/x', actions: [{ id: 'ver', title: 'Ver' }, { id: 'mais', title: 'Mais' }] }); return 1;")
        quil.waitFor(5_000, "notificação") { active(app.id).size == 1 }
        assertEquals(1, tasks(app.id))
        val n = active(app.id).single().notification
        n.contentIntent.send(); SystemClock.sleep(1500)
        n.actions[1].actionIntent.send()
        quil.waitFor(10_000, "as duas ações") { (s.js("return acoes;") as JSONArray).length() == 2 }
        assertEquals("[\"abrir\",\"mais\"]", (s.js("return acoes;") as JSONArray).toString())
        assertEquals("uma janela só", 1, tasks(app.id))
        assertEquals("a página é a mesma, sem recarregar", 41, s.js("return window.marca;"))
        s.close()
    }

    // ------------------------------------------------------------------ janela compacta

    @Test
    fun pictureInPictureShowsTheAppOverOthersWithItsOwnButtons() {
        assumeTrue(c.packageManager.hasSystemFeature("android.software.picture_in_picture"))
        val app = quil.install("Compacto")
        val s = quil.open(app)
        s.js("window.ev = []; await Quil.display.onPip((t, d) => ev.push(t + ':' + (d.id || d.active))); return 1;")
        assertEquals("bad_args", s.obj("try { await Quil.display.pip({ actions: [{ id: 'a', title: 'A', icon: 'foguete' }] }); return {}; } catch (e) { return { c: e.code }; }").getString("c"))
        s.js("await Quil.display.pip({ aspect: [16, 9], actions: [{ id: 'pausar', title: 'Pausar', icon: 'pause' }] }); return 1;")
        quil.waitFor(10_000, "janela compacta") { s.activity.isInPictureInPictureMode }
        quil.waitFor(10_000, "a página soube") { (s.js("return ev.join();") as String).contains("mode:true") }
        c.sendBroadcast(Intent(com.santiovox.quilproduction.runtime.PipModule.action(app.id)).setPackage(c.packageName).setData(Uri.parse("quil-pip://${app.id}/pausar")))
        quil.waitFor(10_000, "o botão chegou") { (s.js("return ev.join();") as String).contains("action:pausar") }
        c.startActivity(RunnerActivity.intent(c, app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        quil.waitFor(10_000, "voltou ao tamanho normal") { !s.activity.isInPictureInPictureMode }
        s.close()
    }

    // ------------------------------------------------------------------ compartilhar, atalhos e sites

    private fun shared(name: String, text: String): Uri {
        val f = File(c.cacheDir, "export/$name").apply { parentFile!!.mkdirs(); writeText(text) }
        return ExportIo.uriFor(c, f)
    }

    private fun send(uri: Uri?, mime: String, text: String? = null, direct: String? = null) = Intent(Intent.ACTION_SEND).setClass(c, MainActivity::class.java).setType(mime)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
            if (uri != null) putExtra(Intent.EXTRA_STREAM, uri)
            if (text != null) putExtra(Intent.EXTRA_TEXT, text)
            if (direct != null) putExtra(Intent.EXTRA_SHORTCUT_ID, direct)
        }

    @Test
    fun theShareMenuDeliversFilesAndTextOnlyToAppsThatAcceptThem() {
        val app = quil.installHtml(page("Recebedor", "\"share\":{\"accept\":[\"text/*\"],\"text\":true}"), emptySet())
        val other = quil.installHtml(page("SoImagens", "\"share\":{\"accept\":[\"image/*\"],\"text\":false}"), emptySet())
        val s = quil.open(app)
        s.js("window.itens = []; await Quil.app.shared(x => itens.push(x)); return 1;")
        // com a pergunta na tela: só o app que aceita aparece
        c.startActivity(send(shared("nota.txt", "conteúdo da nota"), "text/plain"))
        quil.waitFor(15_000, "a pergunta") { nodes().any { it.text?.toString() == "Enviar para" } }
        val texts = nodes().mapNotNull { it.text?.toString() }
        assertTrue("$texts", "Recebedor" in texts && "Importar no Quil" in texts && "SoImagens" !in texts)
        tapText("Recebedor")
        quil.waitFor(20_000, "o arquivo chegou ao app aberto") { (s.js("return itens.length;") as Int) == 1 }
        val got = s.obj("const f = itens[0].files[0]; return { nome: f.name, tipo: f.type, texto: await f.text() };")
        assertEquals("nota.txt", got.getString("nome")); assertEquals("conteúdo da nota", got.getString("texto")); assertTrue(got.getString("tipo").startsWith("text/plain"))
        // alvo direto do menu do Android: sem pergunta
        c.startActivity(send(null, "text/plain", "https://exemplo.com/a", Shortcuts.shortcutId(app.id)))
        quil.waitFor(20_000, "o texto chegou") { (s.js("return itens.length;") as Int) == 2 }
        assertEquals("https://exemplo.com/a", s.js("return itens[1].text;"))
        assertEquals("cada item sai uma vez e a cópia é apagada", 0, (s.js("return (await Quil.app.shared()).length;") as Int))
        assertFalse(File(c.filesDir, "compartilhado/${app.id}").walkTopDown().any { it.isFile && it.name != "itens.json" })
        assertEquals(1, tasks(app.id)); assertEquals(0, tasks(other.id))
        s.close()
    }

    @Test
    fun shortcutsOpenAPartOfTheAppAndTheLastAppsAppearInTheSystem() {
        val app = quil.installHtml(page("Atalhado", "\"shortcuts\":[{\"id\":\"nova\",\"name\":\"Nova nota\"},{\"id\":\"lista\",\"name\":\"Lista\",\"url\":\"/?tela=lista\"}],\"share\":{\"text\":true}"), emptySet())
        val s = quil.open(app)
        quil.waitFor(15_000, "o app no menu do ícone") { ShortcutManagerCompat.getDynamicShortcuts(c).any { it.id == Shortcuts.shortcutId(app.id) } }
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(c).first { it.id == Shortcuts.shortcutId(app.id) }.categories!!.contains(Shortcuts.SHARE_CATEGORY))
        s.js("window.l = []; Quil.app.onLaunch(a => l.push(a.action || a)); return 1;")
        val parts = quil.app(app.id).links.shortcuts
        c.startActivity(Shortcuts.partIntent(c, app, parts[0]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        quil.waitFor(10_000, "a ação do atalho") { (s.js("return JSON.stringify(l);") as String).contains("shortcut:nova") }
        c.startActivity(Shortcuts.partIntent(c, app, parts[1]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        quil.waitFor(15_000, "a página do atalho") { s.read("location.search") == "\"?tela=lista\"" }
        assertEquals(1, tasks(app.id))
        s.close()
        Shortcuts.disable(c, app.id)
        quil.waitFor(5_000, "removido do menu") { ShortcutManagerCompat.getDynamicShortcuts(c).none { it.id == Shortcuts.shortcutId(app.id) } }
    }

    @Test
    fun aZippedWebAppInstallsWithItsOwnManifest() {
        val icon = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(192, 192, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3366cc.toInt()) }.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val zip = File(c.cacheDir, "export/pwa.zip").apply { parentFile!!.mkdirs() }
        ZipOutputStream(zip.outputStream()).use { z ->
            fun put(n: String, b: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            put("index.html", "<!doctype html><link rel='manifest' href='manifest.webmanifest'><p>raiz</p>".toByteArray())
            put("app.html", "<!doctype html><meta charset=utf-8><title>App</title><p id=p>app</p>".toByteArray())
            put("icone.png", icon)
            put("manifest.webmanifest", """{"name":"Meu Site Progressivo","short_name":"Site","start_url":"app.html","display":"fullscreen","icons":[{"src":"icone.png","sizes":"192x192"}],"shortcuts":[{"name":"Busca","url":"app.html?busca=1"}],"share_target":{"action":"app.html","params":{"text":"q"}}}""".toByteArray())
        }
        val staged = runBlocking { c.container.stager.stageOwnFile(zip, "pwa.zip") }
        val app: AppEntity = runBlocking { c.container.repository.install(staged.request, InstallMode.New, emptySet()) }.also { quil.installedIds().add(it.id) }
        assertEquals("Meu Site Progressivo", app.name); assertEquals("app.html", app.entry); assertEquals("immersive", app.declaredDisplay)
        assertTrue(app.hasIcon); assertEquals(listOf("Busca"), app.links.shortcuts.map { it.name })
        val s = quil.open(app)
        assertEquals("app", s.js("return document.getElementById('p').textContent;"))
        // "Compartilhar com" de um site: abre a página dele com o texto no parâmetro que ele pediu
        c.startActivity(send(null, "text/plain", "gatos & cães", Shortcuts.shortcutId(app.id)))
        quil.waitFor(15_000, "a página com o texto") { s.read("new URLSearchParams(location.search).get('q')") == "\"gatos & cães\"" }
        s.close()
    }

    // ------------------------------------------------------------------ mídia de outros apps e modelos

    @Test
    fun mediaOfAnotherAppArrivesWhenItChanges() {
        val app = quil.install("Tocando", listOf("controlcenter"))
        shell("cmd notification allow_listener ${QuilNotificationListener.component(c).flattenToString()}")
        quil.waitFor(15_000, "acesso a notificações conectado") { QuilNotificationListener.instance != null }
        val s = quil.open(app)
        s.js("window.m = []; window.w = await Quil.controlCenter.media.watch(l => m.push(l.map(x => x.title).join())); return 1;")
        val pkg = quil.instrumentation.context.packageName
        c.startActivity(Intent().setComponent(ComponentName(pkg, "com.santiovox.quilproduction.AlvoActivity")).putExtra("midia", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        quil.waitFor(20_000, "a primeira faixa") { s.raw("m.join('|')").contains("Faixa um") }
        // a janela do tocador pode ainda estar abrindo: só conta como toque quando o próprio tocador mostra que trocou
        quil.waitFor(15_000, "o tocador trocar de faixa") { tapText("Somar um"); SystemClock.sleep(400); nodes().any { it.text?.toString() == "Faixa dois" } }
        quil.waitFor(15_000, "a troca de faixa sem perguntar") { s.raw("m.join('|')").contains("Faixa dois") }
        val art = s.obj("const u = await Quil.controlCenter.media.art({ package: '$pkg', size: 128 }); const i = new Image(); await new Promise((ok, no) => { i.onload = ok; i.onerror = () => no(new Error('capa')); i.src = u; }); await w.stop(); return { w: i.width, h: i.height };")
        assertEquals(128, art.getInt("w")); assertEquals(128, art.getInt("h"))
        s.close()
    }

    @Test
    fun theModelInventoryReadsRealFilesAndFlagsBrokenOnes() {
        val app = quil.install("Modelos")
        val dir = File(c.container.repository.dataDir(app.id), "ia").apply { mkdirs() }
        File(dir, "ruim.gguf").writeBytes(ByteArray(4096))
        File(dir, "rede.onnx").writeBytes(ByteArray(2048))
        val real = File(c.filesDir, "sonda.gguf")
        if (real.isFile) real.copyTo(File(dir, "bom.gguf")) // o Android recusa link físico a apps
        val repo = c.container.repository
        val list = ModelInventory.scan(c, listOf(quil.app(app.id))) { repo.dataDir(it.id) to repo.wwwDir(it.id) }
        assertEquals(if (real.isFile) 3 else 2, list.size)
        assertNotNull(list.first { it.path == "ia/ruim.gguf" }.problem)
        if (real.isFile) list.first().let { m ->
            assertEquals("ia/bom.gguf", m.path); assertTrue(m.name.isNotEmpty())
            assertTrue("${m.advice}", m.advice!!.getBoolean("ok")); assertEquals("Q4_K_M", m.advice!!.getString("quantization"))
        }
    }
}
