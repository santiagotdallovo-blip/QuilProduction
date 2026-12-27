package com.santiovox.quilproduction

import org.junit.Assert.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AppCleanup
import kotlinx.coroutines.runBlocking
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * V5 F01/F02 (Nexus) no emulador, com apps de verdade: dois provedores de OCR (Tesseract real, num processo Node isolado por chamada),
 * um app que usa a ferramenta de outro, a escolha do usuário no diálogo do Quil, remoção do provedor sem reiniciar, revogação de
 * permissão no meio de uma chamada, atualização do provedor e chamadas encadeadas. Nada é simulado: ponte, permissões, banco,
 * isolamento e OCR são os do Quil.
 */
@RunWith(AndroidJUnit4::class)
class NexusTest {
    private val quil = QuilHarness()
    private val ua get() = quil.instrumentation.uiAutomation

    @Before
    fun setUp() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
    }

    @After
    fun tearDown() = quil.cleanUp()

    // ------------------------------------------------------------------ apps

    /** Um app que oferece a ferramenta [toolId] (código no próprio HTML, em blocos inertes) e a executa em Node isolado. */
    private fun providerHtml(
        name: String, via: String, version: String = "1.0.0", toolVersion: String = "1.0.0", toolId: String = "imagem.ocr",
        permissions: List<String> = emptyList(), toolPermissions: List<String> = emptyList(), network: Boolean = false,
        code: String? = null, upper: Boolean = false, outputExtra: Boolean = false, runtime: String = "node",
    ): String {
        val manifestId = "com.quil.teste.nexus" + name.lowercase().filter { it.isLetterOrDigit() }
        val manifest = JSONObject().put("id", manifestId).put("name", name).put("version", version).put("permissions", JSONArray(permissions))
        val props = JSONObject()
            .put("imagem", JSONObject().put("type", "string"))
            .put("lang", JSONObject().put("type", "string"))
            .put("espera", JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 60000))
        val outProps = JSONObject().put("text", JSONObject().put("type", "string")).put("via", JSONObject().put("type", "string"))
        if (outputExtra) outProps.put("extra", JSONObject().put("type", "string"))
        val tool = JSONObject()
            .put("id", toolId).put("version", toolVersion).put("title", "Reconhecer texto ($name)")
            .put("description", "Extrai o texto de uma imagem emprestada pelo chamador, no aparelho.")
            .put("entry", "#ferramenta").put("handler", "extract").put("runtime", runtime)
            .put("inputSchema", JSONObject().put("type", "object").put("required", JSONArray(listOf("imagem"))).put("properties", props).put("additionalProperties", false))
            .put("outputSchema", JSONObject().put("type", "object").put("required", JSONArray(listOf("text", "via"))).put("properties", outProps))
            .put("effects", JSONArray(listOf("read_granted_file", "compute")))
            .put("network", network).put("timeoutMs", 60000)
            .put("permissions", JSONArray(toolPermissions))
            .put("cost", JSONObject().put("kind", if (network) "network" else "local").put("estimatedMs", 1500).put("memoryMb", 120))
            .put("locality", if (network) "internet" else "device").put("idempotent", true)
        val contract = JSONObject().put("schemaVersion", 1).put("tools", JSONArray(listOf(tool)))
        val text = if (upper) "r.text.trim().toUpperCase()" else "r.text.trim()"
        val body = code ?: """
            export async function extract(input, ctx) {
              ctx.progress(0.1, 'lendo a imagem');
              if (input.espera) { ctx.progress(0.2, 'esperando'); Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, input.espera); }
              const r = await ctx.ocr(input.imagem, { lang: input.lang || 'por+eng' });
              ctx.progress(1);
              return { text: $text, via: '$via' };
            }
        """.trimIndent()
        return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>$name</title>" +
            "<script type=\"quil+json\">$manifest</script></head><body><h1>$name</h1>" +
            "<script type=\"application/quil-exports+json\">$contract</script>" +
            "<script type=\"application/quil-tool\" id=\"ferramenta\">$body</script></body></html>"
    }

    private fun installProvider(html: String, granted: Set<String> = emptySet()): AppEntity = quil.installHtml(html, granted)

    /** Um app que usa ferramentas de outros: tem a permissão nexus em Permitir e uma foto com texto na pasta privada. */
    private lateinit var consumerApp: AppEntity

    private fun consumer(name: String = "Consumidor"): QuilHarness.Session {
        val app = quil.install(name, listOf("nexus"))
        consumerApp = app
        val s = quil.open(app)
        s.js(
            "const c = document.createElement('canvas'); c.width = 900; c.height = 260; const g = c.getContext('2d'); " +
                "g.fillStyle = '#fff'; g.fillRect(0, 0, 900, 260); g.fillStyle = '#000'; g.font = '52px sans-serif'; g.fillText('Relatório de produção 1234', 30, 120); " +
                "await Quil.fs.writeFile('foto.png', await new Promise(r => c.toBlob(r, 'image/png'))); return 1;",
        )
        return s
    }

    private val callOcr =
        "const r = await Quil.nexus.invoke('imagem.ocr', { lang: 'por+eng' }, { files: { imagem: { path: 'foto.png' } } }); return r;"

    private fun tryCall(body: String) =
        "try { $body } catch (e) { return { erro: e.code, mensagem: e.message }; }"

    /** Chama a ferramenta já com escolha guardada (sem diálogo) e devolve o resultado. */
    private fun call(s: QuilHarness.Session, timeoutMs: Long = 120_000): JSONObject = s.obj(callOcr, timeoutMs)

    private fun pendingChoice(s: QuilHarness.Session): Boolean {
        var open = false
        quil.instrumentation.runOnMainSync { open = s.activity.pendingToolChoice != null }
        return open
    }

    private fun removeApp(app: AppEntity) {
        runBlocking {
            AppCleanup.onRemove(quil.context, app.id)
            quil.container.repository.remove(app.id)
        }
        quil.installedIds().remove(app.id)
    }

    private fun nexusProcesses() = com.santiovox.quilproduction.runtime.ProcessRegistry.list().filter { it.kind == "nexus-tool" }

    // ------------------------------------------------------------------ a tela, pela acessibilidade (o que o usuário vê)

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = ua.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    private class Node(val text: String, val desc: String, val bounds: Rect, val enabled: Boolean, val selected: Boolean, val clickable: Boolean)

    private fun dump(): List<Node> {
        val info = ua.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ua.serviceInfo = info
        }
        val out = ArrayList<Node>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            out += Node(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(), Rect().also { n.getBoundsInScreen(it) }, n.isEnabled, n.isSelected || n.isChecked, n.isClickable)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        val roots = runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(ua.fresh().rootInActiveWindow) }
        roots.filter { it.packageName?.toString() == quil.context.packageName }.forEach { walk(it, 0) }
        return out
    }

    private fun waitNode(what: String, timeoutMs: Long = 30_000, pred: (Node) -> Boolean): Node {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var last: List<Node> = emptyList()
        while (SystemClock.elapsedRealtime() < end) {
            last = dump()
            // o menor nó que casa: a linha da opção, não a janela inteira que a contém
            last.filter(pred).minByOrNull { it.bounds.width().toLong() * it.bounds.height() }?.let { return it }
            SystemClock.sleep(400)
        }
        throw AssertionError("Não achei na tela: $what; vi: " + last.filter { it.text.isNotBlank() || it.desc.isNotBlank() }.joinToString(" | ") { "${it.text}/${it.desc}" }.take(1200))
    }

    /** O botão do diálogo: o nó clicável com o texto (a acessibilidade pode expor também o texto solto dentro dele). */
    private fun useButton(): Node? = dump().filter { it.text == "Usar este app" }.let { l -> l.firstOrNull { it.clickable } ?: l.firstOrNull() }

    /** Captura da tela do teste (evidência da entrega): fica em getExternalFilesDir/nexus-<nome>.png. */
    private fun shot(name: String) {
        runCatching {
            ua.takeScreenshot()?.let { bmp ->
                java.io.File(quil.context.getExternalFilesDir(null), "nexus-$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    private fun tap(n: Node) {
        shell("input tap ${n.bounds.centerX()} ${n.bounds.centerY()}")
    }

    private fun has(n: Node, s: String) = n.text.contains(s) || n.desc.contains(s)

    // ================================================================== os cenários

    @Test
    fun twoOcrProvidersTheUserChoosesOnTheRealDialogAndTheCallRuns() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val b = installProvider(providerHtml("Leitor B", "B", upper = true))
        val s = consumer()

        // o catálogo mostra os dois, prontos, com o que prometem
        val list = s.obj("return await Quil.nexus.list({ tool: 'imagem.ocr', schemas: true });")
        val tools = list.getJSONArray("tools")
        assertEquals(list.toString(), 2, tools.length())
        val byApp = (0 until tools.length()).associate { tools.getJSONObject(it).getJSONObject("app").getString("name") to tools.getJSONObject(it) }
        for (name in listOf("Leitor A", "Leitor B")) {
            val t = byApp.getValue(name)
            assertTrue(t.toString(), t.getBoolean("ready") && t.getString("status") == "active" && t.getString("runtime") == "node")
            assertEquals("local", t.getJSONObject("cost").getString("kind"))
            assertTrue(t.has("inputSchema") && t.has("outputSchema"))
        }
        assertEquals("sem escolha ainda, nada vem escolhido", 0, s.obj("return { n: (await Quil.nexus.bindings()).length };").getInt("n"))

        // a chamada para na pergunta; nada é executado antes da resposta do usuário
        s.start(
            "c1",
            "window.prog = []; " + tryCall("const r = await Quil.nexus.invoke('imagem.ocr', { lang: 'por+eng' }, { files: { imagem: { path: 'foto.png' } }, onProgress: p => window.prog.push(p.text) }); return r;"),
        )
        waitNode("título da escolha") { it.text.contains("Qual app deve atender") }
        assertTrue("nenhum app foi executado antes de o usuário escolher", nexusProcesses().isEmpty())
        val optA = waitNode("opção Leitor A") { has(it, "Leitor A · versão 1.0.0") }
        val optB = waitNode("opção Leitor B") { has(it, "Leitor B · versão 1.0.0") }
        assertFalse("com dois provedores nenhum vem marcado", optA.selected || optB.selected)
        shot("01-dialogo-de-escolha")
        quil.waitFor(20_000, "botão Usar este app") { useButton() != null }
        // sem escolher, tocar em "Usar este app" não faz nada: o diálogo continua aberto e nenhum app é executado
        tap(useButton()!!)
        SystemClock.sleep(1500)
        assertTrue("o botão não vale sem uma escolha", pendingChoice(s))
        assertTrue(nexusProcesses().isEmpty())
        assertTrue("o diálogo mostra para onde vão os dados", dump().any { has(it, "os dados ficam no aparelho") })
        tap(optB)
        SystemClock.sleep(700)
        // guardar a escolha é uma decisão à parte: vem desmarcada (K55)
        val always = waitNode("caixa Sempre usar este app") { has(it, "Sempre usar este app") }
        assertFalse("vem desmarcada", always.selected)
        tap(always)
        SystemClock.sleep(500)
        shot("02-provedor-marcado")
        // o botão passa a valer depois da escolha: toca até o diálogo fechar
        quil.waitFor(30_000, "o diálogo fechou depois de escolher e confirmar") {
            if (pendingChoice(s)) { useButton()?.let { tap(it) }; SystemClock.sleep(700) }
            !pendingChoice(s)
        }

        val first = s.result("c1", 180_000) as JSONObject
        assertFalse(first.toString(), first.has("erro"))
        assertEquals(b.id, first.getJSONObject("provider").getString("id"))
        assertEquals("B", first.getJSONObject("output").getString("via"))
        val text = first.getJSONObject("output").getString("text")
        assertTrue("OCR de verdade: $text", text.contains("1234") && text.uppercase() == text)
        assertEquals("persistent", first.getString("binding"))
        val progress = s.js("return window.prog;") as JSONArray
        assertTrue("o progresso do provedor chegou ao app: $progress", (0 until progress.length()).map { progress.getString(it) }.containsAll(listOf("lendo a imagem")))
        quil.waitFor(10_000, "processo da ferramenta encerrado") { nexusProcesses().isEmpty() }

        // com a escolha guardada, a próxima chamada não pergunta
        val second = call(s)
        assertEquals("B", second.getJSONObject("output").getString("via"))
        assertFalse("com a escolha guardada o Quil não pergunta de novo", pendingChoice(s))
        val history = s.js("return await Quil.nexus.history({ tool: 'imagem.ocr' });") as JSONArray
        assertEquals(history.toString(), 2, history.length())
        assertTrue((0 until 2).all { history.getJSONObject(it).getBoolean("ok") && history.getJSONObject(it).getString("provider") == b.id })

        // trocar de ideia: choose() pergunta de novo mesmo com escolha guardada
        s.start("c2", "return await Quil.nexus.choose('imagem.ocr');")
        val asked = s.answerToolChoice(a.id, remember = true)
        assertEquals("multiple", asked.reason)
        assertEquals(setOf(a.id, b.id), asked.candidates.map { it.app.id }.toSet())
        assertEquals(a.id, (s.result("c2", 30_000) as JSONObject).getJSONObject("provider").getString("id"))
        assertEquals("A", call(s).getJSONObject("output").getString("via"))

        // desfazer a escolha e cancelar o diálogo: erro claro, nada executado
        assertTrue(s.js("return await Quil.nexus.unbind('imagem.ocr');") as Boolean)
        s.start("c3", tryCall(callOcr))
        s.answerToolChoice(null)
        val cancelled = s.result("c3", 30_000) as JSONObject
        assertEquals(cancelled.toString(), "not_chosen", cancelled.getString("erro"))
    }

    /** Quem pergunta logo depois de instalar ou remover recebe o catálogo de agora, mesmo que o aviso do banco esteja refazendo a lista no mesmo instante. */
    @Test
    fun whoAsksRightAfterInstallingSeesTheNewTool() = runBlocking {
        val broker = quil.container.nexus; broker.refresh()
        val heavy = (1..6).map { installProvider(providerHtml("Peso $it", "$it", toolId = "peso.p$it")) }
        repeat(12) { n ->
            val id = "corrida.n$n"; val app = installProvider(providerHtml("Corrida $n", "$n", toolId = id))
            val seen = (1..4).map { async(Dispatchers.Default) { broker.refresh(); broker.snapshot().entry(app.id, id) != null } }.awaitAll()
            assertTrue("rodada $n: ${seen.count { !it }} de 4 perguntas viram a lista velha", seen.all { it })
            removeApp(app); broker.refresh(); assertNull("rodada $n: o app removido continua na lista", broker.snapshot().entry(app.id, id))
        }
        assertEquals(6, heavy.count { broker.snapshot().provider(it.id) != null })
    }

    @Test
    fun uninstallingTheChosenProviderUpdatesTheCatalogAndTheWatcherWithoutRestart() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val b = installProvider(providerHtml("Leitor B", "B", upper = true))
        val s = consumer()
        s.js("window.eventos = []; window.w = await Quil.nexus.watch(e => window.eventos.push(e)); return 1;")
        s.start("c1", tryCall(callOcr))
        s.answerToolChoice(b.id, remember = true)
        assertEquals("B", (s.result("c1", 180_000) as JSONObject).getJSONObject("output").getString("via"))
        val before = s.obj("return await Quil.nexus.list({ tool: 'imagem.ocr' });")
        assertEquals(2, before.getJSONArray("tools").length())

        removeApp(b)

        quil.waitFor(15_000, "o aviso de remoção chegou ao app, sem reiniciar nada") {
            (s.js("return window.eventos.some(e => e.changes.some(c => c.kind === 'removed' && c.app === 'Leitor B'));") as Boolean)
        }
        val after = s.obj("return await Quil.nexus.list({ tool: 'imagem.ocr' });")
        assertEquals(after.toString(), 1, after.getJSONArray("tools").length())
        assertEquals(a.id, after.getJSONArray("tools").getJSONObject(0).getJSONObject("app").getString("id"))
        assertTrue("a revisão do catálogo mudou", before.getString("revision") != after.getString("revision"))
        assertEquals("a escolha do app removido saiu", 0, s.js("return (await Quil.nexus.bindings()).length;"))
        // a mesma página, sem reabrir: a próxima chamada pergunta de novo (o escolhido saiu) e só oferece o que sobrou
        s.start("c2", tryCall(callOcr))
        val asked = s.answerToolChoice(a.id, remember = true)
        assertEquals(listOf(a.id), asked.candidates.map { it.app.id })
        assertEquals("A", (s.result("c2", 180_000) as JSONObject).getJSONObject("output").getString("via"))
    }

    @Test
    fun revokingTheProvidersPermissionInTheMiddleOfACallInterruptsItWithAClearError() {
        val c = installProvider(
            providerHtml("Leitor C", "C", permissions = listOf("storage.files"), toolPermissions = listOf("storage.files")),
            granted = setOf("storage.files"),
        )
        val s = consumer()
        assertEquals("active", s.obj("return await Quil.nexus.list();").getJSONArray("tools").getJSONObject(0).getString("status"))
        s.start("lenta", "window.prog = ''; " + tryCall("const r = await Quil.nexus.invoke('imagem.ocr', { espera: 40000 }, { files: { imagem: { path: 'foto.png' } }, onProgress: p => { window.prog = p.text; } }); return { ok: true, r };"))
        s.answerToolChoice(c.id, remember = true)
        quil.waitFor(120_000, "a ferramenta começou a esperar") { s.raw("window.prog") == "\"esperando\"" }
        assertEquals("o processo da ferramenta está rodando", 1, nexusProcesses().size)

        val revokedAt = SystemClock.elapsedRealtime()
        quil.set(c, QuilPermission.STORAGE_FILES, PermState.DENY)
        val r = s.result("lenta", 20_000) as JSONObject
        assertTrue("demorou ${SystemClock.elapsedRealtime() - revokedAt} ms para interromper", SystemClock.elapsedRealtime() - revokedAt < 10_000)
        assertEquals(r.toString(), "revoked", r.getString("erro"))
        assertTrue("o erro diz quem perdeu o quê: ${r.getString("mensagem")}", r.getString("mensagem").contains("Leitor C") && r.getString("mensagem").contains("permiss"))
        quil.waitFor(10_000, "o processo da ferramenta foi encerrado") { nexusProcesses().isEmpty() }
        val last = (s.js("return await Quil.nexus.history({ limit: 1 });") as JSONArray).getJSONObject(0)
        assertTrue(last.toString(), !last.getBoolean("ok") && last.getString("code") == "revoked")

        // sem a permissão a ferramenta fica bloqueada, com o motivo, e uma nova chamada recusa na hora (sem perguntar nem executar)
        quil.waitFor(10_000, "catálogo bloqueado") { s.obj("return await Quil.nexus.list();").getJSONArray("tools").getJSONObject(0).getString("status") == "blocked" }
        val blocked = s.obj("return await Quil.nexus.list();").getJSONArray("tools").getJSONObject(0)
        assertTrue(blocked.toString(), blocked.getString("reason").contains("storage.files") || blocked.getString("reason").contains("Permit"))
        val again = s.obj(tryCall(callOcr))
        assertEquals(again.toString(), "provider_unavailable", again.getString("erro"))
        assertTrue(nexusProcesses().isEmpty())

        // devolver a permissão reativa a ferramenta, sem reiniciar nada; a escolha guardada continua valendo
        quil.set(c, QuilPermission.STORAGE_FILES, PermState.ALLOW)
        quil.waitFor(10_000, "catálogo ativo de novo") { s.obj("return await Quil.nexus.list();").getJSONArray("tools").getJSONObject(0).getString("status") == "active" }
        assertTrue(call(s).getJSONObject("output").getString("text").contains("1234"))
    }

    @Test
    fun revokingTheCallersNexusPermissionInTheMiddleOfACallInterruptsItToo() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val s = consumer()
        s.start("lenta", "window.prog = ''; " + tryCall("const r = await Quil.nexus.invoke('imagem.ocr', { espera: 40000 }, { files: { imagem: { path: 'foto.png' } }, onProgress: p => { window.prog = p.text; } }); return { ok: true, r };"))
        s.answerToolChoice(a.id, remember = true)
        quil.waitFor(120_000, "a ferramenta começou a esperar") { s.raw("window.prog") == "\"esperando\"" }
        val revokedAt = SystemClock.elapsedRealtime()
        quil.set(consumerApp, QuilPermission.NEXUS, PermState.DENY)
        val r = s.result("lenta", 20_000) as JSONObject
        assertTrue("demorou ${SystemClock.elapsedRealtime() - revokedAt} ms", SystemClock.elapsedRealtime() - revokedAt < 10_000)
        assertTrue(r.toString(), r.getString("erro") in setOf("permission_denied", "revoked"))
        quil.waitFor(10_000, "o processo da ferramenta foi encerrado") { nexusProcesses().isEmpty() }
        assertEquals("permission_denied", s.obj(tryCall("return await Quil.nexus.list();")).getString("erro"))
    }

    /** Instala um PACOTE (.quil em zip) com os arquivos dados, pelo mesmo caminho da importação. */
    private fun installBundle(files: Map<String, ByteArray>): AppEntity = runBlocking {
        val zip = File(quil.context.externalCacheDir!!, "nexus-pacote-${System.nanoTime()}.quil")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z -> for ((n, b) in files) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b); z.closeEntry() } }
        val staged = quil.container.stager.stageUri(android.net.Uri.fromFile(zip))
        quil.container.repository.install(staged.request, InstallMode.New, emptySet()).also { quil.installedIds().add(it.id); zip.delete() }
    }

    @Test
    fun wasmToolsRunWithoutDiskOrNetworkAndTheDeadlineStopsAModuleThatNeverEnds() {
        // V5 F02 / K52: ABI quil-wasm/1 — função pura (contar.c), comando WASI (eco.c), laço infinito (laco.c) e importação alheia (alheio.c)
        fun asset(n: String) = quil.instrumentation.context.assets.open("nexus-wasm/$n").readBytes()
        fun t(id: String, entry: String, handler: String, timeoutMs: Int = 30000) = JSONObject()
            .put("id", id).put("version", "1.0.0").put("title", id).put("description", "Ferramenta wasm de teste ($id).")
            .put("entry", entry).put("handler", handler).put("runtime", "wasm")
            .put("inputSchema", JSONObject().put("type", "object")).put("outputSchema", JSONObject().put("type", "object"))
            .put("effects", JSONArray(listOf("compute"))).put("network", false).put("timeoutMs", timeoutMs)
        val contract = JSONObject().put("schemaVersion", 1).put("tools", JSONArray(listOf(
            t("texto.contar", "tools/contar.wasm", "contar"), t("texto.eco", "tools/eco.wasm", "_start"),
            t("texto.girar", "tools/laco.wasm", "girar", 3000), t("texto.alheio", "tools/alheio.wasm", "usar"),
        )))
        val manifest = JSONObject().put("id", "com.quil.teste.nexuswasm").put("name", "Ferramentas Wasm").put("version", "1.0.0").put("entry", "index.html").put("permissions", JSONArray())
        val p = installBundle(mapOf(
            "quil.json" to manifest.toString().toByteArray(), "index.html" to "<!doctype html><title>Wasm</title><h1>Ferramentas Wasm</h1>".toByteArray(),
            "quil.exports.json" to contract.toString().toByteArray(),
            "tools/contar.wasm" to asset("contar.wasm"), "tools/eco.wasm" to asset("eco.wasm"), "tools/laco.wasm" to asset("laco.wasm"), "tools/alheio.wasm" to asset("alheio.wasm"),
        ))
        val s = consumer()
        val list = s.obj("return await Quil.nexus.list();")
        val ready = (0 until list.getJSONArray("tools").length()).map { list.getJSONArray("tools").getJSONObject(it) }.filter { it.getString("runtime") == "wasm" }
        assertEquals(list.toString(), 4, ready.count { it.getBoolean("ready") })

        fun first(tool: String, input: String): JSONObject {
            s.start(tool, "window.prog = []; " + tryCall("return await Quil.nexus.invoke('$tool', $input, { onProgress: p => window.prog.push(p.fraction) });"))
            s.answerToolChoice(p.id, remember = true)
            return s.result(tool, 120_000) as JSONObject
        }
        val contar = first("texto.contar", "{ texto: 'Relatório de produção 1234 ok' }")
        assertEquals(contar.toString(), 5, contar.getJSONObject("output").getInt("palavras"))
        assertEquals(29, contar.getJSONObject("output").getInt("caracteres"))
        assertTrue("o progresso importado (quil.progress) chegou: ${s.raw("window.prog")}", s.raw("window.prog").contains("0.5"))

        val eco = first("texto.eco", "{ a: 1 }")
        assertEquals(eco.toString(), 7, eco.getJSONObject("output").getInt("bytes"))
        assertEquals("sem disco: path_open devolve ENOTCAPABLE (76)", 76, eco.getJSONObject("output").getInt("abrirArquivo"))

        val t0 = SystemClock.elapsedRealtime()
        val girar = first("texto.girar", "{}")
        assertTrue("o prazo de 3 s encerrou o laço: $girar (${SystemClock.elapsedRealtime() - t0} ms)", girar.has("erro") && girar.getString("erro") in setOf("timeout", "tool_failed"))
        quil.waitFor(10_000, "o processo da ferramenta que não terminava foi encerrado") { nexusProcesses().isEmpty() }

        val alheio = first("texto.alheio", "{}")
        assertTrue(alheio.toString(), alheio.has("erro") && alheio.getString("mensagem").contains("env.abrir_socket"))
        shot("nexus-wasm")
    }

    @Test
    fun shellToolsRunAsTheIsolatedUidWithoutNetworkAndTheDeadlineKillsTheScriptAndItsChildren() {
        // V5 F02 / K52: runtime shell (/system/bin/sh -c, filho do Node isolado)
        fun t(id: String, entry: String, timeoutMs: Int = 30000) = JSONObject()
            .put("id", id).put("version", "1.0.0").put("title", id).put("description", "Ferramenta shell de teste ($id).")
            .put("entry", entry).put("handler", "main").put("runtime", "shell")
            .put("inputSchema", JSONObject().put("type", "object")).put("outputSchema", JSONObject().put("type", "object"))
            .put("effects", JSONArray(listOf("compute"))).put("network", false).put("timeoutMs", timeoutMs)
        val contar = """
            entrada=${'$'}(cat)
            echo "quil-progress 0.5 contando" >&2
            uid=${'$'}(id -u)
            dados=${'$'}(ls /data/data/com.santiovox.quilproduction.debug >/dev/null 2>&1 && echo sim || echo nao)
            cartao=${'$'}(ls /sdcard/ >/dev/null 2>&1 && echo sim || echo nao)
            rede=${'$'}(toybox nc -w 2 1.1.1.1 80 </dev/null >/dev/null 2>&1 && echo sim || echo nao)
            printf '{"bytes":%s,"tool":"%s","handler":"%s","uid":%s,"dadosDoQuil":"%s","cartao":"%s","rede":"%s","home":"%s"}\n' "${'$'}(printf %s "${'$'}entrada" | wc -c | tr -d ' ')" "${'$'}1" "${'$'}2" "${'$'}uid" "${'$'}dados" "${'$'}cartao" "${'$'}rede" "${'$'}{HOME:-}"
        """.trimIndent()
        val falha = "echo 'deu errado de propósito' >&2\nexit 3\n"
        val dorme = "sleep 600 & wait\necho '{}'\n" // um filho que nunca termina sozinho: o prazo tem de matar sh e sleep
        val manifest = JSONObject().put("id", "com.quil.teste.nexusshell").put("name", "Ferramentas Shell").put("version", "1.0.0").put("entry", "index.html").put("permissions", JSONArray())
        val contract = JSONObject().put("schemaVersion", 1).put("tools", JSONArray(listOf(t("sh.contar", "tools/contar.sh"), t("sh.falhar", "tools/falha.sh"), t("sh.dormir", "tools/dorme.sh", 3000))))
        val p = installBundle(mapOf(
            "quil.json" to manifest.toString().toByteArray(), "index.html" to "<!doctype html><title>Shell</title><h1>Ferramentas Shell</h1>".toByteArray(),
            "quil.exports.json" to contract.toString().toByteArray(),
            "tools/contar.sh" to contar.toByteArray(), "tools/falha.sh" to falha.toByteArray(), "tools/dorme.sh" to dorme.toByteArray(),
        ))
        val s = consumer()
        val list = s.obj("return await Quil.nexus.list();")
        val shells = (0 until list.getJSONArray("tools").length()).map { list.getJSONArray("tools").getJSONObject(it) }.filter { it.getString("runtime") == "shell" }
        assertEquals(list.toString(), 3, shells.count { it.getBoolean("ready") })
        fun first(tool: String, input: String): JSONObject {
            s.start(tool, "window.prog = []; " + tryCall("return await Quil.nexus.invoke('$tool', $input, { onProgress: p => window.prog.push(p.fraction) });"))
            s.answerToolChoice(p.id, remember = true)
            return s.result(tool, 120_000) as JSONObject
        }
        val r = first("sh.contar", "{ texto: 'abc' }")
        assertTrue(r.toString(), r.has("output")); val out = r.getJSONObject("output")
        assertEquals(r.toString(), """{"texto":"abc"}""".length, out.getInt("bytes"))
        assertEquals("sh.contar", out.getString("tool"))
        assertEquals("main", out.getString("handler"))
        assertTrue("UID isolado (99000–99999): $out", out.getInt("uid") in 99000..99999)
        assertEquals("os dados do Quil não são visíveis: $out", "nao", out.getString("dadosDoQuil"))
        assertEquals("o armazenamento compartilhado não é visível: $out", "nao", out.getString("cartao"))
        assertEquals("sem rede: $out", "nao", out.getString("rede"))
        assertEquals("sem HOME no ambiente: $out", "", out.getString("home"))
        assertTrue("a linha quil-progress virou progresso: ${s.raw("window.prog")}", s.raw("window.prog").contains("0.5"))

        val f = first("sh.falhar", "{}")
        assertEquals(f.toString(), "tool_failed", f.getString("erro"))
        assertTrue(f.toString(), f.getString("mensagem").contains("código 3") && f.getString("mensagem").contains("deu errado de propósito"))

        val t0 = SystemClock.elapsedRealtime()
        val d = first("sh.dormir", "{}")
        assertTrue("o prazo de 3 s encerrou o script: $d (${SystemClock.elapsedRealtime() - t0} ms)", d.has("erro") && d.getString("erro") in setOf("timeout", "tool_failed"))
        quil.waitFor(10_000, "o processo da ferramenta shell foi encerrado") { nexusProcesses().isEmpty() }
        SystemClock.sleep(1000)
        val orfaos = shell("ps -A -o PID,USER,ARGS").lines().filter { it.contains("sleep 600") }
        assertTrue("nenhum sh/sleep órfão depois do prazo: $orfaos", orfaos.isEmpty())
        shot("nexus-shell")
    }

    @Test
    fun anAppWithoutTheNexusPermissionIsRefusedByTheBridgeButStillReadsItsOwnExports() {
        // V5 N2: o validador avisa antes; aqui é a ponte que recusa de verdade (Negar), sem pergunta e sem executar nada
        installProvider(providerHtml("Leitor A", "A"))
        val app = quil.install("Sem Nexus", emptyList())
        quil.set(app, QuilPermission.NEXUS, PermState.DENY)
        val s = quil.open(quil.app(app.id))
        assertEquals("permission_denied", s.obj(tryCall("return await Quil.nexus.list();")).getString("erro"))
        assertEquals("permission_denied", s.obj(tryCall("return await Quil.nexus.invoke('imagem.ocr', {});")).getString("erro"))
        assertTrue("nada foi executado", nexusProcesses().isEmpty())
        // exports() só lê o que ESTE app oferece: não exige a permissão
        assertFalse(s.obj("return await Quil.nexus.exports();").getBoolean("declares"))
    }

    @Test
    fun cancellingWhileTheLentFileIsStillOpeningSendsNothingAndTheCounterProviderRecordsZeroEffects() {
        // V5 N1: o provedor CONTA cada execução num arquivo privado dele; o efeito é visível na chamada seguinte
        val counter = """
            export async function extract(input, ctx) {
              let n = 0;
              try { const [, data] = ctx.quil.call('fs.read', { path: 'contador.txt' }); n = Number(new TextDecoder().decode(data)) || 0; } catch (e) { n = 0; }
              n += 1;
              ctx.quil.call('fs.write', { path: 'contador.txt' }, new TextEncoder().encode(String(n)));
              return { text: String(n), via: 'C' };
            }
        """.trimIndent()
        val p = installProvider(providerHtml("Contador", "C", code = counter))
        val s = consumer()
        s.start("c1", tryCall(callOcr))
        s.answerToolChoice(p.id, remember = true)
        assertEquals("1", (s.result("c1", 180_000) as JSONObject).getJSONObject("output").getString("text"))
        assertEquals(1, (s.js("return await Quil.nexus.history();") as JSONArray).length())

        // cancelado ANTES: nada sai
        val before = s.obj(
            "const ac = new AbortController(); ac.abort(); " +
                "try { await Quil.nexus.invoke('imagem.ocr', {}, { files: { imagem: { path: 'foto.png' } }, signal: ac.signal }); return { r: 'resolveu' }; } catch (e) { return { r: e.code }; }",
        )
        assertEquals(before.toString(), "cancelled", before.getString("r"))
        // cancelado DURANTE a abertura do arquivo emprestado: abort() logo depois de invoke(), com fs.openRead ainda a caminho
        // da ponte (a resposta nativa nunca é síncrona); vários arquivos, para cobrir o cancelamento entre aberturas
        val during = s.obj(
            "const k = document.createElement('canvas'); k.width = 8; k.height = 8; " +
                "await Quil.fs.writeFile('b.png', await new Promise(r => k.toBlob(r, 'image/png'))); " +
                "const ac = new AbortController(); " +
                "const pr = Quil.nexus.invoke('imagem.ocr', {}, { files: { imagem: { path: 'foto.png' }, b: { path: 'b.png' } }, signal: ac.signal }); ac.abort(); " +
                "try { await pr; return { r: 'resolveu' }; } catch (e) { return { r: e.code, m: e.message }; }",
        )
        assertEquals(during.toString(), "cancelled", during.getString("r"))
        // tempo para um despacho atrasado aparecer, se existisse
        Thread.sleep(2_000)
        assertTrue("nenhum processo de ferramenta ficou de pé", nexusProcesses().isEmpty())
        assertEquals("os cancelados antes do despacho não entram no histórico", 1, (s.js("return await Quil.nexus.history();") as JSONArray).length())
        // a chamada normal seguinte é a 2ª execução do provedor: as duas canceladas tiveram ZERO efeitos
        assertEquals("2", call(s).getJSONObject("output").getString("text"))
        assertEquals(2, (s.js("return await Quil.nexus.history();") as JSONArray).length())
    }

    @Test
    fun updatingTheProviderKeepsTheHistoryAndTheChoiceUnlessThePromiseChanges() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val s = consumer()
        s.start("c1", tryCall(callOcr))
        s.answerToolChoice(a.id, remember = true)
        assertEquals("A", (s.result("c1", 180_000) as JSONObject).getJSONObject("output").getString("via"))
        assertEquals(1, (s.js("return await Quil.nexus.history();") as JSONArray).length())

        // atualização compatível (mesma promessa, versões novas): a escolha e o histórico continuam, e a chamada não pergunta
        fun update(html: String): AppEntity = runBlocking {
            val staged = quil.container.stager.stageText(html)
            quil.container.repository.install(staged.request, InstallMode.Update(a.id), emptySet())
        }
        update(providerHtml("Leitor A", "A2", version = "2.0.0", toolVersion = "1.1.0"))
        quil.waitFor(15_000, "o catálogo viu a versão nova") {
            s.obj("return await Quil.nexus.list();").getJSONArray("tools").getJSONObject(0).getString("version") == "1.1.0"
        }
        val kept = call(s)
        assertEquals("A2", kept.getJSONObject("output").getString("via"))
        assertEquals("1.1.0", kept.getJSONObject("tool").getString("version"))
        val history = s.js("return await Quil.nexus.history();") as JSONArray
        assertEquals("o histórico não se perdeu na atualização: $history", 2, history.length())
        assertTrue((0 until 2).all { history.getJSONObject(it).getString("provider") == a.id })
        assertEquals(1, (s.js("return await Quil.nexus.bindings();") as JSONArray).length())

        // atualização que muda a promessa (a saída ganha um campo): o usuário confirma de novo antes de qualquer execução
        update(providerHtml("Leitor A", "A3", version = "3.0.0", toolVersion = "2.0.0", outputExtra = true))
        quil.waitFor(15_000, "o catálogo viu a promessa nova") {
            s.obj("return await Quil.nexus.list();").getJSONArray("tools").getJSONObject(0).getString("version") == "2.0.0"
        }
        s.start("c2", tryCall(callOcr))
        val asked = s.answerToolChoice(a.id, remember = true)
        assertEquals("contract_changed", asked.reason)
        assertEquals("A3", (s.result("c2", 180_000) as JSONObject).getJSONObject("output").getString("via"))
        assertEquals(3, (s.js("return await Quil.nexus.history();") as JSONArray).length())
    }

    @Test
    fun aToolCallsAnotherAppsToolAndACycleIsRefusedWithAClearError() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val composer = installProvider(
            providerHtml(
                "Compositor", "X", toolId = "texto.relatorio", permissions = listOf("nexus"),
                code = """
                    export async function extract(input, ctx) {
                      const r = await ctx.invoke('imagem.ocr', { lang: 'por+eng' }, { files: { imagem: input.imagem } });
                      return { text: 'Relatório: ' + r.output.text, via: 'X<' + r.output.via };
                    }
                """.trimIndent(),
            ),
            granted = setOf("nexus"),
        )
        val ping = installProvider(
            providerHtml(
                "Pingue", "P", toolId = "ciclo.ping", permissions = listOf("nexus"),
                code = "export async function extract(input, ctx) { const r = await ctx.invoke('ciclo.ping', {}, { files: { imagem: input.imagem } }); return { text: 'x', via: 'P' }; }",
            ),
            granted = setOf("nexus"),
        )
        val s = consumer()

        // consumidor -> Compositor -> Leitor A (o arquivo do consumidor atravessa as duas chamadas)
        s.start("c1", tryCall("const r = await Quil.nexus.invoke('texto.relatorio', {}, { files: { imagem: { path: 'foto.png' } } }); return r;"))
        s.answerToolChoice(composer.id, remember = true)
        s.answerToolChoice(a.id, remember = true) // a pergunta do segundo nível também é do usuário, no mesmo diálogo
        val r = s.result("c1", 240_000) as JSONObject
        assertFalse(r.toString(), r.has("erro"))
        assertEquals("X<A", r.getJSONObject("output").getString("via"))
        assertTrue(r.getJSONObject("output").getString("text").contains("1234"))
        quil.waitFor(10_000, "nenhum processo sobrou") { nexusProcesses().isEmpty() }

        // uma ferramenta que chama a si mesma: ciclo na primeira volta, com o caminho no erro
        s.start("c2", tryCall("const r = await Quil.nexus.invoke('ciclo.ping', {}, { files: { imagem: { path: 'foto.png' } } }); return r;"))
        s.answerToolChoice(ping.id, remember = true)
        val e = s.result("c2", 120_000) as JSONObject
        assertEquals(e.toString(), "tool_failed", e.getString("erro"))
        assertTrue("o erro mostra o ciclo: ${e.getString("mensagem")}", e.getString("mensagem").contains("Ciclo de chamadas") && e.getString("mensagem").contains("Pingue"))
        assertTrue(nexusProcesses().isEmpty() || run { quil.waitFor(10_000, "sem processos") { nexusProcesses().isEmpty() }; true })
    }

    @Test
    fun theProviderSeesOnlyWhatWasLentAndTheAppShowsItsOwnToolsAndProblems() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val broken = installProvider(providerHtml("Leitor Quebrado", "Q", toolId = "imagem.quebrada", code = "export function outra() {}"))
        val s = consumer()
        // um contrato que promete um handler que o módulo não tem: o Quil não anuncia a ferramenta como pronta, e diz o motivo
        val list = s.obj("return await Quil.nexus.list();")
        val byTool = (0 until list.getJSONArray("tools").length()).associate { list.getJSONArray("tools").getJSONObject(it).getString("id") to list.getJSONArray("tools").getJSONObject(it) }
        assertTrue(list.toString(), byTool.getValue("imagem.ocr").getBoolean("ready"))
        assertEquals(a.id, byTool.getValue("imagem.ocr").getJSONObject("app").getString("id"))
        assertFalse(list.toString(), byTool.getValue("imagem.quebrada").getBoolean("ready"))
        // o provedor vê o que o Quil leu do pacote dele (sem permissão nexus: o consumidor não precisaria)
        // (instalar e chamar logo em seguida: o catálogo já tem de saber do app novo)
        val sp = quil.open(quil.app(broken.id))
        val own = sp.obj("return await Quil.nexus.exports();")
        assertTrue(own.toString(), own.getBoolean("declares") && own.getJSONArray("tools").length() == 1)
        // arquivo que ninguém emprestou: a ferramenta não alcança o do consumidor por caminho nem por handle inventado
        val c = installProvider(
            providerHtml("Leitor Curioso", "K", toolId = "imagem.curiosa", code = "export async function extract(input, ctx) { let erro = ''; try { ctx.file('nxh_000000'); } catch (e) { erro = String(e.message || e); } return { text: erro, via: 'K' }; }"),
        )
        s.start("c1", tryCall("const r = await Quil.nexus.invoke('imagem.curiosa', {}, { files: { imagem: { path: 'foto.png' } } }); return r;"))
        s.answerToolChoice(c.id, remember = false)
        val r = s.result("c1", 120_000) as JSONObject
        assertEquals("session", r.getString("binding"))
        assertTrue("um handle que não foi emprestado é recusado: ${r.getJSONObject("output").getString("text")}", r.getJSONObject("output").getString("text").isNotBlank())
    }

    /**
     * O `:selado` guarda em memória as preferências do isolamento (gravadas pelo processo principal): um processo velho não enxerga o
     * app novo. Por isso ele é encerrado antes (para ler o estado de agora) e depois (para não atrapalhar `StrictOfflineTest` & cia.).
     */
    private fun killSealedProcess() {
        val am = quil.context.getSystemService(android.app.ActivityManager::class.java)
        am.runningAppProcesses?.filter { it.processName.endsWith(":selado") }?.forEach { android.os.Process.killProcess(it.pid) }
        SystemClock.sleep(500)
    }

    @Test
    fun aStrictOfflineAppInTheSealedProcessUsesLocalToolsAndNeverReachesANetworkOne() {
        org.junit.Assume.assumeTrue("o processo sem rede precisa de um WebView atual", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        killSealedProcess()
        try {
            strictOfflineScenario()
        } finally {
            killSealedProcess()
        }
    }

    private fun strictOfflineScenario() {
        val local = installProvider(providerHtml("Leitor A", "A"))
        val net = installProvider(
            providerHtml(
                "Tradutor Nuvem", "N", toolId = "texto.traduzir", permissions = listOf("network.internet"), toolPermissions = listOf("network.internet"), network = true,
                code = "export function extract(input, ctx) { return { text: 'traduzido', via: 'N' }; }",
            ),
            granted = setOf("network.internet"),
        )
        val html = """
            <!doctype html><meta charset="utf-8"><title>Estrito Nexus</title>
            <script type="quil+json">{"id":"com.quil.teste.estritonexus","name":"Estrito Nexus","version":"1.0.0","permissions":["nexus"]}</script>
            <body>estrito<script>
            (async function () {
              const out = { passos: [] };
              const passo = async (n) => { out.passos.push(n); await Quil.fs.writeText('progresso.json', JSON.stringify(out)); };
              window.addEventListener('error', (ev) => { out.erroPagina = String(ev.message); });
              await passo('inicio');
              try { out.isolation = (await Quil.app.info()).isolation; } catch (e) { out.info = e.code; }
              await passo('info');
              try {
                const c = document.createElement('canvas'); c.width = 900; c.height = 260; const g = c.getContext('2d');
                g.fillStyle = '#fff'; g.fillRect(0, 0, 900, 260); g.fillStyle = '#000'; g.font = '52px sans-serif'; g.fillText('Relatório de produção 1234', 30, 120);
                await Quil.fs.writeFile('foto.png', await new Promise(r => c.toBlob(r, 'image/png')));
              } catch (e) { out.foto = e.code; }
              await passo('foto');
              try { const l = await Quil.nexus.list(); out.catalogo = l.tools.map(t => t.id + ':' + t.status + ':' + t.ready).sort(); } catch (e) { out.catalogoErro = e.code + ':' + e.message; }
              await passo('catalogo');
              try { const r = await Quil.nexus.invoke('imagem.ocr', {}, { files: { imagem: { path: 'foto.png' } } }); out.ocr = r.output; out.provider = r.provider.name; } catch (e) { out.ocrErro = e.code + ':' + e.message; }
              await passo('ocr');
              try { await Quil.nexus.invoke('texto.traduzir', { imagem: 'x' }, { files: { imagem: { path: 'foto.png' } } }); out.rede = 'executou'; } catch (e) { out.rede = e.code; out.redeMensagem = e.message; }
              await Quil.fs.writeText('resultado.json', JSON.stringify(out));
            })();
            </script>
        """.trimIndent()
        val app = quil.installHtml(html, setOf("nexus"))
        assertTrue("um app sem rede pode ser estrito", com.santiovox.quilproduction.runtime.Isolation.defaultForNewApp(app))
        com.santiovox.quilproduction.runtime.Isolation.setStrict(quil.context, app.id, true)

        // as escolhas do usuário já existem em arquivo (o processo principal as gravou; o `:selado` as lê): a do OCR local e
        // uma ANTIGA, da rede, aceita quando o app ainda podia usar a rede (hoje ele é estrito: nem assim os dados podem sair)
        runBlocking { quil.container.nexus.refresh() }
        val snap = quil.container.nexus.snapshot()
        fun bind(provider: AppEntity, tool: String, networkAccepted: Boolean) {
            val e = snap.entry(provider.id, tool)!!
            quil.container.nexus.store.update {
                it.setBinding(com.santiovox.quilproduction.nexus.Binding(app.id, app.name, tool, provider.id, provider.name, e.contract.hash, e.contract.version, networkAccepted, System.currentTimeMillis()))
            }
        }
        bind(local, "imagem.ocr", false)
        bind(net, "texto.traduzir", true)

        quil.context.startActivity(com.santiovox.quilproduction.RunnerActivity.intent(quil.context, app.id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        val dir = quil.container.repository.dataDir(app.id)
        val end = System.currentTimeMillis() + 240_000
        var file: java.io.File? = null
        while (System.currentTimeMillis() < end) {
            file = dir.walkTopDown().firstOrNull { it.name == "resultado.json" && it.length() > 0 }
            if (file != null) break
            Thread.sleep(500)
        }
        val progress = dir.walkTopDown().firstOrNull { it.name == "progresso.json" }?.readText()
        assertNotNull("o app estrito não terminou (a ponte do Nexus não respondeu no processo selado?); chegou até: $progress", file)
        val out = JSONObject(file!!.readText())
        android.util.Log.i("QuilTeste", "nexus estrito: $out")
        assertTrue("o app rodou mesmo no processo selado: $out", out.getJSONObject("isolation").getBoolean("sealedProcess"))
        val catalog = out.getJSONArray("catalogo")
        assertEquals(out.toString(), listOf("imagem.ocr:active:true", "texto.traduzir:active:true"), (0 until catalog.length()).map { catalog.getString(it) })
        assertEquals(out.toString(), "A", out.getJSONObject("ocr").getString("via"))
        assertTrue(out.toString(), out.getJSONObject("ocr").getString("text").contains("1234"))
        assertEquals("a rede não é alcançada nem por escolha antiga: $out", "network_blocked", out.getString("rede"))
        assertTrue(out.getString("redeMensagem"), out.getString("redeMensagem").contains("estrito"))
        quil.waitFor(10_000, "nenhum processo de ferramenta sobrou") { nexusProcesses().isEmpty() }
    }

    @Test
    fun aPythonToolRunsInTheIsolatedPythonAndReadsTheLentFile() {
        val py = installProvider(
            providerHtml(
                "Leitor Python", "PY", runtime = "python",
                code = "def extract(input, ctx):\n    ctx.progress(0.5, 'lendo')\n    f = ctx.file(input['imagem'])\n    dados = f.read_all()\n    return {'text': 'bytes=%d nome=%s tipo=%s' % (len(dados), f.name, f.mime), 'via': 'PY'}\n",
            ),
        )
        val s = consumer()
        s.start("c1", tryCall(callOcr))
        val asked = s.answerToolChoice(py.id, remember = true)
        assertEquals("first_use", asked.reason)
        val r = s.result("c1", 180_000) as JSONObject
        assertFalse(r.toString(), r.has("erro"))
        val text = r.getJSONObject("output").getString("text")
        val size = quil.container.repository.dataDir(consumerApp.id).walkTopDown().first { it.name == "foto.png" }.length()
        assertEquals("o Python leu os bytes que o app emprestou (e só eles): $text", "bytes=$size nome=foto.png tipo=image/png", text)
        assertEquals("PY", r.getJSONObject("output").getString("via"))
        quil.waitFor(10_000, "processo encerrado") { nexusProcesses().isEmpty() }
    }

    @Test
    fun theNexusScreenShowsTheCatalogTheChoiceAndTheHistoryAfterACall() {
        val a = installProvider(providerHtml("Leitor A", "A"))
        val b = installProvider(providerHtml("Leitor B", "B", upper = true))
        val s = consumer()
        s.start("c1", tryCall(callOcr))
        s.answerToolChoice(b.id, remember = true)
        val r = s.result("c1", 180_000) as JSONObject
        assertFalse(r.toString(), r.has("erro"))
        assertEquals(b.id, r.getJSONObject("provider").getString("id"))
        s.close()

        // Ferramentas > Ferramentas dos apps
        quil.context.getSharedPreferences("boas_vindas", android.content.Context.MODE_PRIVATE).edit().putInt("fechada", com.santiovox.quilproduction.BuildConfig.VERSION_CODE).commit()
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        quil.context.startActivity(android.content.Intent(quil.context, com.santiovox.quilproduction.MainActivity::class.java).putExtra(com.santiovox.quilproduction.MainActivity.EXTRA_ROUTE, "painel").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        TestScreen().reach("Ferramentas dos apps"); waitNode("título Catálogo") { it.text == "Catálogo" }
        waitNode("ferramenta do Leitor A no catálogo") { has(it, "Leitor A") }
        waitNode("ferramenta do Leitor B no catálogo") { has(it, "Leitor B") }
        waitNode("a escolha guardada") { it.text.contains("Consumidor usa «imagem.ocr» de Leitor B") }
        // numa tela menor o histórico fica abaixo da dobra
        repeat(6) { if (dump().none { it.text == "Consumidor → Leitor B" }) { val m = quil.context.resources.displayMetrics; shell("input swipe ${m.widthPixels / 2} ${m.heightPixels * 7 / 10} ${m.widthPixels / 2} ${m.heightPixels * 4 / 10} 300"); SystemClock.sleep(700) } }
        waitNode("a chamada no histórico") { it.text == "Consumidor → Leitor B" }; waitNode("como a chamada terminou") { it.text.startsWith("imagem.ocr 1.0.0") && it.text.contains(" · certo · ") }
        repeat(6) { if (dump().none { it.text == "Incluir o catálogo na skill exportada" }) { val m = quil.context.resources.displayMetrics; shell("input swipe ${m.widthPixels / 2} ${m.heightPixels * 7 / 10} ${m.widthPixels / 2} ${m.heightPixels * 4 / 10} 300"); SystemClock.sleep(700) } }
        assertTrue("a chave do catálogo externo existe e vem desligada", dump().any { it.text == "Incluir o catálogo na skill exportada" })
        shot("03-tela-ferramentas-dos-apps")
        assertNotNull(a)
        shell("input keyevent KEYCODE_BACK")
    }
}
