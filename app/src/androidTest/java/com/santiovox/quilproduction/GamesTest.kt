package com.santiovox.quilproduction

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.games.CompatState
import com.santiovox.quilproduction.games.DiskSaveFolder
import com.santiovox.quilproduction.games.GameInstaller
import com.santiovox.quilproduction.games.GameSaves
import com.santiovox.quilproduction.games.GameStore
import com.santiovox.quilproduction.games.InstallJob
import com.santiovox.quilproduction.games.SaveFolder
import com.santiovox.quilproduction.games.Shop
import com.santiovox.quilproduction.games.Steam
import com.santiovox.quilproduction.games.SteamException
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * AD-08, AD-09, AD-10, AD-15 e AD-16. A Steam daqui é um servidor de mentira neste aparelho que responde como a de verdade (formatos conferidos com a
 * real em 23/12/2026): prova o comportamento do Quil, não o de uma conta. O login com uma conta real depende da pessoa.
 */
@RunWith(AndroidJUnit4::class)
class GamesTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val c: Context = inst.targetContext
    private val quil = QuilHarness(); private val games = c.container.games
    private val server = MockWebServer(); private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private val me = "76561190000000001"; private val other = "76561190000000002"; private val key = "0123456789ABCDEF0123456789ABCDEF"
    @Volatile private var keyWorks = true; @Volatile private var owned: JSONObject = library(3); @Volatile private var signatureOk = true; @Volatile private var who = me
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO); private val made = CopyOnWriteArrayList<String>()

    private fun library(n: Int) = JSONObject().put("response", JSONObject().put("game_count", n).put("games", JSONArray((1..n).map { JSONObject().put("appid", it * 10).put("name", "Jogo ${it * 10}").put("playtime_forever", it * 7).put("rtime_last_played", 1_700_000_000 + it) })))
    private fun json(o: JSONObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(o.toString())

    private fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                seen += r; val u = r.requestUrl!!
                return when (u.encodedPath) {
                    "/openid/login" -> MockResponse().setBody(if (signatureOk && r.body.readUtf8().contains("check_authentication")) "ns:http://specs.openid.net/auth/2.0\nis_valid:true\n" else "is_valid:false\n")
                    "/profiles/$me/" -> MockResponse().setBody("<profile><steamID64>$me</steamID64><steamID><![CDATA[Conta A]]></steamID><avatarFull><![CDATA[]]></avatarFull></profile>")
                    "/profiles/$other/" -> MockResponse().setBody("<profile><steamID64>$other</steamID64><steamID><![CDATA[Conta B]]></steamID></profile>")
                    "/ISteamUser/GetPlayerSummaries/v2/" -> if (!keyWorks) MockResponse().setResponseCode(401) else json(JSONObject().put("response", JSONObject().put("players", JSONArray().put(JSONObject().put("personaname", if (u.queryParameter("steamids") == me) "Conta A" else "Conta B")))))
                    "/IPlayerService/GetOwnedGames/v1/" -> if (!keyWorks) MockResponse().setResponseCode(401) else json(owned)
                    "/IStoreBrowseService/GetItems/v1/" -> {
                        val ids = JSONObject(u.queryParameter("input_json")!!).getJSONArray("ids")
                        json(JSONObject().put("response", JSONObject().put("store_items", JSONArray((0 until ids.length()).map { ids.getJSONObject(it).getLong("appid") }.filter { it != 30L }.map { id ->
                            JSONObject().put("id", id).put("success", 1).put("visible", true).put("assets", JSONObject().put("asset_url_format", "steam/apps/$id/\${FILENAME}?t=1").put("library_capsule", "library_600x900.jpg"))
                                .put("categories", JSONObject().put("controller_categoryids", JSONArray().put(28))).put("platforms", JSONObject().put("windows", true).put("steam_deck_compat_category", 3))
                        }))))
                    }
                    "/pacote.zip" -> {
                        val range = r.getHeader("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0; val part = pack.copyOfRange(range.coerceAtMost(pack.size), pack.size)
                        MockResponse().setResponseCode(if (range > 0) 206 else 200).setHeader("ETag", "\"v1\"").setHeader("Accept-Ranges", "bytes").apply { if (range > 0) setHeader("Content-Range", "bytes $range-${pack.size - 1}/${pack.size}") }
                            .setBody(okio.Buffer().write(part)).apply { if (range == 0 && slow) throttleBody(200_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }
    @Volatile private var slow = false
    private val pack: ByteArray by lazy { ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.setLevel(0); z.putNextEntry(ZipEntry("Jogo/ola32.exe")); z.write(exe("ola32.exe")); z.closeEntry(); z.putNextEntry(ZipEntry("Jogo/dados.bin")); z.write(ByteArray(6_000_000) { (it * 31).toByte() }); z.closeEntry() } }.toByteArray() }
    private fun exe(name: String) = inst.context.assets.open("programas/$name").use { it.readBytes() }

    private fun steam(store: GameStore) = Steam(c, store, Steam.Endpoints(server.url("/openid/login").toString(), server.url("").toString().trimEnd('/'), "https://exemplo.invalid/"))
    /** O navegador: recebe o pedido, "entra" e volta para o Quil com a resposta assinada (ou com [mode]/[change]). */
    private fun browser(url: String, mode: String = "id_res", change: (MutableMap<String, String>) -> Unit = {}): Int {
        val back = okhttp3.HttpUrl.Companion.run { url.toHttpUrl() }.queryParameter("openid.return_to")!!
        val f = linkedMapOf("openid.ns" to "http://specs.openid.net/auth/2.0", "openid.mode" to mode)
        if (mode == "id_res") f += mapOf("openid.op_endpoint" to server.url("/openid/login").toString(), "openid.claimed_id" to "https://steamcommunity.com/openid/id/$who", "openid.identity" to "https://steamcommunity.com/openid/id/$who", "openid.return_to" to back,
            "openid.response_nonce" to "2026-12-23T00:00:00Zabc", "openid.assoc_handle" to "1", "openid.signed" to "signed,op_endpoint,claimed_id,identity,return_to,response_nonce,assoc_handle", "openid.sig" to "x")
        change(f)
        return (URL(back + "?" + f.entries.joinToString("&") { it.key + "=" + URLEncoder.encode(it.value, "UTF-8") }).openConnection() as HttpURLConnection).run { responseCode.also { inputStream.readBytes() } }
    }
    private fun code(block: suspend () -> Unit): String? = runBlocking { try { block(); null } catch (e: SteamException) { e.code } }

    @After fun tearDown() {
        runBlocking { val s = games.steam; s.accounts().filter { it.id == me || it.id == other }.forEach { s.disconnect(it.id) }; made.forEach { a -> runCatching { games.installer.uninstall(a, false) } }; games.store.forgetAccount("steam:$me") }
        runCatching { server.shutdown() }; quil.cleanUp(); File(c.filesDir, "teste-jogos").wipe()
    }

    // ------------------------------------------------------------------------------------------------ conta
    @Test fun steamAccountLinkingRefusalExpiryRevocationAndSwitching() {
        start(); val store = GameStore(c, null); val s = steam(store)
        // sucesso: a identidade vem confirmada pela Steam, e nenhuma senha passa pelo Quil
        val a = runBlocking { s.login({ url -> scope.async { browser(url) } }) }
        assertEquals(me, a.id); assertEquals("Conta A", a.name); assertFalse(a.hasKey)
        // recusa, assinatura que a Steam não reconhece, resposta para outro pedido, identidade trocada, prazo
        assertEquals("denied", code { s.login({ url -> scope.async { browser(url, "cancel") } }) })
        signatureOk = false; assertEquals("not_valid", code { s.login({ url -> scope.async { browser(url) } }) }); signatureOk = true
        assertEquals("bad_response", code { s.login({ url -> scope.async { browser(url) { it["openid.return_to"] = "http://127.0.0.1:1/outro" } } }) })
        assertEquals("bad_response", code { s.login({ url -> scope.async { browser(url) { it["openid.identity"] = "https://steamcommunity.com/openid/id/$other" } } }) })
        assertEquals("bad_response", code { s.login({ url -> scope.async { browser(url) { it["openid.signed"] = "signed,return_to" } } }) })
        assertEquals("expired", code { s.login({ }, timeoutMs = 700) })
        assertEquals("cancelled", code { s.login({ scope.async { Thread.sleep(300); s.cancelLogin() } }) })
        assertEquals("nada disso trocou a conta", listOf(me), s.accounts().map { it.id }.filter { it == me || it == other })
        // chave: recusada não fica; aceita traz a lista; não aparece em lugar nenhum das preferências
        keyWorks = false; assertEquals("key_refused", code { s.setKey(me, key) }); assertFalse(s.accounts().first { it.id == me }.hasKey); keyWorks = true
        assertEquals("bad_key", code { s.setKey(me, "curta") })
        runBlocking { s.setKey(me, key) }; assertTrue(s.accounts().first { it.id == me }.hasKey)
        assertFalse(File(c.applicationInfo.dataDir, "shared_prefs").listFiles()!!.any { key in it.readText() }); assertFalse(File(c.filesDir, "steam/segredos.json").readText().contains(key))
        val r = runBlocking { s.sync(s.accounts().first { it.id == me }) }; assertEquals(3, r.games); assertNull(r.warning)
        val list = runBlocking { store.all("steam:$me") }; assertEquals(listOf("Jogo 10", "Jogo 20", "Jogo 30"), list.map { it.title })
        assertEquals("https://exemplo.invalid/steam/apps/10/library_600x900.jpg?t=1", list[0].cover); assertEquals(2, list[0].controller); assertEquals(3, list[0].deck); assertTrue("ficha que a loja não tem mais", list[2].gone)
        // revogada na Steam durante o uso: diz o que fazer, e a lista guardada continua
        keyWorks = false; assertEquals("key_refused", code { s.sync(s.accounts().first { it.id == me }) }); assertEquals(3, runBlocking { store.all("steam:$me") }.size); keyWorks = true
        // perfil com jogos escondidos não vira "zero jogos"
        owned = JSONObject().put("response", JSONObject()); assertEquals("private", code { s.sync(s.accounts().first { it.id == me }) }); assertEquals(3, runBlocking { store.all("steam:$me") }.size)
        // segunda conta: catálogos separados, favoritos da pessoa valem nas duas
        runBlocking { store.setFavorite("steam:10", true) }; who = other; owned = library(1)
        runBlocking { s.login({ url -> scope.async { browser(url) } }); s.setKey(other, key); s.sync(s.accounts().first { it.id == other }) }
        assertEquals(other, s.active()!!.id); assertEquals(listOf("steam:10"), runBlocking { store.all("steam:$other") }.map { it.id }); assertTrue(runBlocking { store.all("steam:$other") }.single().favorite)
        s.choose(me); assertEquals(me, s.active()!!.id); assertEquals(3, runBlocking { store.all("steam:$me") }.size)
        // desligar apaga a chave, o nome e a lista só daquela conta
        runBlocking { s.disconnect(me) }; assertEquals(listOf(other), s.accounts().map { it.id }.filter { it == me || it == other }); assertEquals(0, runBlocking { store.all("steam:$me") }.count { it.owned }); assertEquals(1, runBlocking { store.all("steam:$other") }.size)
        assertEquals("no_key", code { s.sync(com.santiovox.quilproduction.games.SteamAccount(me, "", "", 0, 0, true)) })
        assertTrue("a chave só foi para a Web API", seen.none { it.requestUrl!!.encodedPath.startsWith("/openid") && it.requestUrl.toString().contains(key) })
        store.close()
    }

    // ------------------------------------------------------------------------------------------------ instalar
    private fun source(): File = File(c.filesDir, "teste-jogos/origem/Meu Jogo").apply { mkdirs(); File(this, "ola32.exe").writeBytes(exe("ola32.exe")); File(this, "dados").mkdirs(); repeat(8) { i -> File(this, "dados/$i.bin").writeBytes(ByteArray(12_000_000) { b -> (b * (i + 3)).toByte() }) } }
    private fun GameInstaller.until(id: String, seconds: Int = 90, what: (InstallJob) -> Boolean): InstallJob { val end = SystemClock.elapsedRealtime() + seconds * 1000; while (true) { val j = job(id); if (j != null && what(j)) return j; assertTrue("instalação parada em ${j?.state} ${j?.note}", SystemClock.elapsedRealtime() < end); SystemClock.sleep(20) } }

    @Test fun installPauseResumeRepairUpdateAndUninstallKeepingSaves() {
        val from = source(); val i = games.installer; val id = runBlocking { games.store.add(Shop.LOCAL, "teste-meu-jogo", "Meu Jogo") }
        val job = i.start(id, "Meu Jogo", "pasta", from.path)
        i.until(job.id) { it.state == InstallJob.State.COPYING || it.state == InstallJob.State.DONE }; i.pause(job.id)
        val paused = i.until(job.id) { !it.state.live }; Log.i("QuilTeste", "pausado em ${paused.done} de ${paused.total}: ${paused.state}")
        if (paused.state == InstallJob.State.PAUSED) i.resume(job.id)
        i.until(job.id) { it.state == InstallJob.State.DONE || it.state == InstallJob.State.FAILED }.let { assertEquals(it.note, InstallJob.State.DONE, it.state) }
        val g = runBlocking { games.store.get(id, null) }!!; val app = g.appId!!; made += app
        assertEquals(CompatState.INSTALLED, g.compat); assertEquals("cada título uma vez", 1, runBlocking { SystemClock.sleep(800); games.store.all(null).count { it.appId == app || it.title == "Meu Jogo" } })
        // conferir e consertar
        val www = File(c.container.repository.wwwDir(app), com.santiovox.quilproduction.importer.Wrappers.FOLDER); assertEquals(0, runBlocking { i.check(app, true) }.bad.size)
        File(www, "dados/2.bin").writeBytes(ByteArray(10)); File(www, "dados/4.bin").delete()
        runBlocking { i.check(app, true) }.let { assertEquals(listOf("dados/2.bin", "dados/4.bin"), it.bad.sorted()); assertEquals(2, it.fixed) }; assertEquals(0, runBlocking { i.check(app, false) }.bad.size)
        // progresso, atualização interrompida (a versão de antes continua inteira) e retomada
        val save = File(c.container.repository.dataDir(app), "programas/fase.sav").apply { parentFile!!.mkdirs(); writeText("fase 3") }
        File(from, "dados/5.bin").writeBytes(ByteArray(4_000_000) { 7 }); File(from, "novo.txt").writeText("v2")
        val up = i.start(id, "Meu Jogo", "pasta", from.path, updateOf = app); i.pause(up.id); val stopped = i.until(up.id) { !it.state.live }
        if (stopped.state == InstallJob.State.PAUSED) { assertFalse(File(www, "novo.txt").exists()); assertEquals("a versão instalada não foi tocada", 0, runBlocking { i.check(app, false) }.bad.size); i.resume(up.id) }
        i.until(up.id) { it.state == InstallJob.State.DONE || it.state == InstallJob.State.FAILED }.let { assertEquals(it.note, InstallJob.State.DONE, it.state) }
        assertTrue(File(www, "novo.txt").isFile); assertEquals("fase 3", save.readText()); assertEquals(app, runBlocking { games.store.get(id, null) }!!.appId)
        // desinstalar guardando o progresso; instalar de novo o traz de volta
        runBlocking { i.uninstall(app, true) }; assertFalse(www.exists()); assertTrue(runBlocking { games.saves.history(id) }.any { it.kept })
        val again = runBlocking { games.store.add(Shop.LOCAL, "teste-meu-jogo", "Meu Jogo") }; val j2 = i.start(again, "Meu Jogo", "pasta", from.path)
        i.until(j2.id) { it.state == InstallJob.State.DONE || it.state == InstallJob.State.FAILED }.let { assertEquals(it.note, InstallJob.State.DONE, it.state) }
        val app2 = runBlocking { games.store.get(again, null) }!!.appId!!; made += app2; assertEquals("fase 3", File(c.container.repository.dataDir(app2), "programas/fase.sav").readText())
        // faltou a pasta de origem no meio: erro claro, nada pela metade
        val lost = i.start(again, "Meu Jogo", "pasta", File(from.parentFile, "não existe").path, updateOf = app2); assertEquals(InstallJob.State.FAILED, i.until(lost.id) { !it.state.live }.state); i.discard(lost.id)
        assertEquals(0, runBlocking { i.check(app2, false) }.bad.size)
    }

    @Test fun aLinkResumesWhereItStoppedAndRefusesTheWrongFile() {
        start(); val i = GameInstaller(c, games.store, games.saves, scope, loopback = true); val id = runBlocking { games.store.add(Shop.LOCAL, "teste-link", "Jogo do link") }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(pack).joinToString("") { "%02x".format(it) }
        val wrong = i.start(id, "Jogo do link", "link", server.url("/pacote.zip").toString(), sha256 = "0".repeat(64)); i.until(wrong.id) { !it.state.live }.let { assertEquals(InstallJob.State.FAILED, it.state); Log.i("QuilTeste", "arquivo errado: ${it.note}") }; i.discard(wrong.id)
        assertNull(runBlocking { games.store.get(id, null) }?.appId)
        slow = true; val j = i.start(id, "Jogo do link", "link", server.url("/pacote.zip").toString(), sha256 = sha)
        i.until(j.id) { it.done > 1_000_000 }; i.pause(j.id); val p = i.until(j.id) { !it.state.live }; assertEquals(InstallJob.State.PAUSED, p.state); slow = false; seen.clear(); i.resume(j.id)
        i.until(j.id) { !it.state.live }.let { assertEquals(it.note, InstallJob.State.DONE, it.state) }
        val range = seen.first { it.requestUrl!!.encodedPath == "/pacote.zip" }.getHeader("Range"); Log.i("QuilTeste", "retomou com $range"); assertNotNull("continuou de onde parou", range); assertTrue(range!!.removePrefix("bytes=").substringBefore('-').toLong() >= 1_000_000)
        val app = runBlocking { games.store.get(id, null) }!!.appId!!; made += app; assertTrue(File(c.container.repository.wwwDir(app), com.santiovox.quilproduction.importer.Wrappers.FOLDER + "/ola32.exe").isFile)
        assertTrue("fora deste teste, um endereço deste aparelho é recusado", runCatching { games.installer.start(id, "x", "link", "http://127.0.0.1:1/x.zip") }.isFailure)
    }

    /** Começar e desistir logo em seguida derrubava o processo: o serviço era parado antes de se apresentar ao Android. */
    @Test fun startingAndGivingUpAtOnceNeverKillsTheApp() {
        val k = c.container.keeper; val a = inst.startActivitySync(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        repeat(60) { i -> assertTrue(k.acquire("teste:rapido", "Teste")); if (i % 3 == 0) SystemClock.sleep(i.toLong()); k.release("teste:rapido") }
        SystemClock.sleep(12_000) // o Android dá 10 s ao serviço antes de derrubar o processo
        assertFalse(k.isActive("teste:rapido")); a.finish()
    }

    // ------------------------------------------------------------------------------------------------ progresso
    @Test fun divergedProgressIsNeverOverwrittenSilently() {
        val app = quil.install("Jogo com progresso"); val id = "local:${app.id}"; val s = games.saves; val root = File(c.filesDir, "teste-jogos/pasta"); root.mkdirs(); val side = DiskSaveFolder(root)
        fun write(t: String) = File(c.container.repository.dataDir(app.id), "salvo.dat").apply { parentFile!!.mkdirs() }.writeText(t)
        fun read() = File(c.container.repository.dataDir(app.id), "salvo.dat").readText()
        fun sync(ch: GameSaves.Choice? = null, to: SaveFolder = side) = runBlocking { s.sync(id, app.id, "Jogo", ch, to, "teste") }
        val pc = File(root, "saves/salvo.dat")
        write("fase 1"); assertEquals(GameSaves.Outcome.SENT, sync()); assertEquals("fase 1", pc.readText()); assertEquals(GameSaves.Outcome.SAME, sync())
        pc.writeText("fase 2, no PC"); assertEquals(GameSaves.Outcome.RECEIVED, sync()); assertEquals("fase 2, no PC", read()); assertTrue(runBlocking { s.history(id) }.isNotEmpty())
        write("fase 3, no telefone"); assertEquals(GameSaves.Outcome.SENT, sync())
        // os dois lados andaram: nada muda até a pessoa escolher
        write("fase 4 telefone"); pc.writeText("fase 4 PC"); assertEquals(GameSaves.Outcome.CONFLICT, sync()); assertEquals("fase 4 telefone", read()); assertEquals("fase 4 PC", pc.readText()); assertEquals(listOf("salvo.dat"), s.conflictsFlow.value[id]!!.different)
        assertEquals(GameSaves.Outcome.RECEIVED, sync(GameSaves.Choice.THERE)); assertEquals("fase 4 PC", read()); assertNull(s.conflictsFlow.value[id])
        val lost = runBlocking { s.history(id) }.first(); runBlocking { s.restore(id, app.id, lost.id) }; assertEquals("o que foi trocado voltou pelo histórico", "fase 4 telefone", read())
        // a pasta caiu no meio do envio: o próximo envio termina, sem tratar o pedaço como progresso novo
        write("fase 5 telefone"); File(c.container.repository.dataDir(app.id), "extra.dat").writeText("mais")
        val broken = object : SaveFolder by side { override fun write(path: String, input: InputStream) { if (path.endsWith("salvo.dat")) { input.close(); throw IOException("sem conexão") }; side.write(path, input) } }
        assertTrue(runCatching { sync(GameSaves.Choice.HERE, broken) }.isFailure); assertTrue(JSONObject(File(root, "quil-save.json").readText()).getBoolean("gravando"))
        assertEquals(GameSaves.Outcome.SENT, sync()); assertEquals("fase 5 telefone", pc.readText()); assertFalse(JSONObject(File(root, "quil-save.json").readText()).getBoolean("gravando"))
        // outro aparelho parou no meio: o Quil espera, não junta pedaços
        File(root, "quil-save.json").writeText(JSONObject().put("gravando", true).put("device", "Outro").put("deviceId", "outro").toString()); write("fase 6"); assertTrue(runCatching { sync() }.exceptionOrNull()!!.message!!.contains("Outro"))
        s.forget(id)
    }

    // ------------------------------------------------------------------------------------------------ estante
    @Test fun aLibraryOfFiveThousandIsBrowsedWithAController() {
        val n = 5000; val prefs = c.getSharedPreferences("steam", Context.MODE_PRIVATE)
        runBlocking { games.store.saveOwned("steam:$me", Shop.STEAM, (1..n).map { GameStore.Owned("${900_000_000L + it}", "Título ${it.toString().padStart(4, '0')}", it % 900, 1_700_000_000_000 + it) }) }
        prefs.edit().putString("contas", JSONArray().put(JSONObject().put("id", me).put("name", "Teste").put("linkedAt", 1)).toString()).putString("ativa", me).commit()
        games.steam.choose(me)
        val t0 = SystemClock.elapsedRealtime(); val a = inst.startActivitySync(Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "jogos").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val ui = TestScreen(); ui.see("Título 0001", 30_000); Log.i("QuilTeste", "5.000 títulos na tela em ${SystemClock.elapsedRealtime() - t0} ms")
        val shown = ui.texts().firstNotNullOf { Regex("(\\d+) títulos").find(it)?.groupValues?.get(1)?.toInt() }; assertTrue("$shown títulos", shown >= n) // os programas já importados também entram
        // o controle anda pela grade e abre a ficha; B volta para o mesmo cartão
        repeat(14) { ui.pad(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }
        val here = ui.focused(); Log.i("QuilTeste", "foco depois de 14 passos: $here"); assertTrue("o foco está num título: $here", here.startsWith("Título ")); assertTrue(here > "Título 0010")
        ui.pad(android.view.KeyEvent.KEYCODE_BUTTON_A); ui.see("Instalar no aparelho", 10_000); ui.pad(android.view.KeyEvent.KEYCODE_BUTTON_B)
        val back = SystemClock.elapsedRealtime() + 10_000; var now = ""; while (now != here && SystemClock.elapsedRealtime() < back) { SystemClock.sleep(250); now = ui.focused() }
        assertEquals("volta com o foco no mesmo título; na tela: " + ui.texts().joinToString(" | ").take(700), here, now)
        // R1 e L1 trocam de área
        ui.pad(android.view.KeyEvent.KEYCODE_BUTTON_R1); ui.see("Que app você quer?", 10_000); ui.pad(android.view.KeyEvent.KEYCODE_BUTTON_L1); ui.see("Jogos", 10_000)
        // busca
        ui.tap("Buscar jogo"); ui.type("titulo 4321"); ui.see("Título 4321", 10_000); assertFalse("Título 0001" in ui.texts())
        a.finish()
    }
}
