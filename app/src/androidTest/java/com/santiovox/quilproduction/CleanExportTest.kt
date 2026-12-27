package com.santiovox.quilproduction

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.exporter.CleanExport
import com.santiovox.quilproduction.exporter.ExportIo
import com.santiovox.quilproduction.manifest.PackageSignature
import com.santiovox.quilproduction.manifest.SignatureResult
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.runtime.Isolation
import com.santiovox.quilproduction.runtime.WebDataCleaner
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * V5 item 02 — Exportar app limpo. Aceite do comando mestre: plantar valores sentinela em bancos, OPFS, arquivos, tokens, notas
 * privadas, logs e caches; exportar; reimportar sem o original; executar offline e provar a ausência desses valores e das
 * concessões; tratar cancelamento e falta de espaço; conservar a assinatura só se os bytes assinados forem idênticos.
 *
 * "Aparelho limpo" aqui é o MESMO aparelho de teste depois de remover o app original (id novo = origem web nova): não há segundo aparelho.
 */
@RunWith(AndroidJUnit4::class)
class CleanExportTest {
    private val quil = QuilHarness()
    private val token = System.nanoTime().toString(36)
    private val made = ArrayList<File>()
    private val ctx get() = quil.context
    private val repo get() = quil.container.repository

    @After
    fun tearDown() {
        quil.cleanUp()
        made.forEach { it.wipe() }
        ExportIo.clearWork(ctx)
    }

    private fun scratch(name: String): File = File(ctx.externalCacheDir ?: ctx.cacheDir, "limpo-$token-$name").also { it.wipe(); made.add(it) }

    private fun sha(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun sha(f: File): String = sha(f.readBytes())

    private val manifestId get() = "com.quil.teste.limpo$token"
    private val lib = "/* mini */ window.mini = function () { return 'mini-ok'; };".toByteArray()

    /** 300 KB incompressíveis: um app grande tem de poder ser cancelado no meio da cópia. */
    private val big = ByteArray(300 * 1024).also { java.util.Random(42).nextBytes(it) }

    private val sentinels: Map<String, String> =
        listOf("fs", "sql", "sqlc", "opfs", "ls", "idb", "cache", "segredo", "token", "log", "console", "nota", "velho")
            .associateWith { "SENTINELA-${it.uppercase()}-$token" }

    private fun manifest(version: String): ByteArray = JSONObject().put("id", manifestId).put("name", "Limpo").put("version", version)
        .put("permissions", JSONArray(listOf("clipboard", "notifications")))
        .put("created", "2026-03-01T12:00:00Z")
        .put("dependencies", JSONArray().put(JSONObject().put("name", "mini").put("version", "1.0").put("path", "libs/mini.js").put("sha256", sha(lib)).put("license", "MIT")))
        .toString().toByteArray()

    /** A página só LISTA o que existe em cada canal de armazenamento (não conhece nenhum valor plantado) e grava a lista em sonda.json. */
    private val page = """
        <!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Limpo</title></head>
        <body><main><h1>Limpo</h1><p id="s">iniciando</p></main>
        <script src="libs/mini.js"></script>
        <script>
        (async function () {
          const out = {};
          const probe = async (k, fn) => { try { out[k] = await fn(); } catch (e) { out[k] = 'erro: ' + ((e && (e.code || e.name)) || e); } };
          await probe('fs', async () => (await Quil.fs.list('')).entries.map(e => e.name));
          await probe('sql', async () => (await Quil.sql.list()).map(d => d.name));
          await probe('secrets', async () => await Quil.secrets.keys());
          await probe('logs', async () => JSON.stringify(await Quil.logs.read(500)));
          await probe('local', async () => Object.keys(localStorage));
          await probe('idb', async () => (await indexedDB.databases()).map(d => d.name));
          await probe('caches', async () => await caches.keys());
          await probe('opfs', async () => { const r = await navigator.storage.getDirectory(); const n = []; for await (const k of r.keys()) n.push(k); return n; });
          await probe('perms', async () => { const p = await Quil.permissions.list(); return { declared: p.declared.slice().sort(), granted: p.granted, denied: p.denied }; });
          await probe('isolation', async () => (await Quil.app.info()).isolation);
          await probe('mini', async () => window.mini());
          await Quil.fs.writeText('sonda.json', JSON.stringify(out));
          document.getElementById('s').textContent = 'sonda pronta';
        })();
        </script></body></html>
    """.trimIndent()

    private fun files(version: String, extra: Map<String, ByteArray> = emptyMap()): Map<String, ByteArray> =
        mapOf("quil.json" to manifest(version), "index.html" to page.toByteArray(), "libs/mini.js" to lib) + extra

    private fun zip(name: String, entries: Map<String, ByteArray>): File {
        val f = scratch(name)
        ZipOutputStream(f.outputStream()).use { z ->
            for ((path, bytes) in entries.toSortedMap()) { z.putNextEntry(ZipEntry(path)); z.write(bytes); z.closeEntry() }
        }
        return f
    }

    private fun install(zip: File, granted: Set<String> = emptySet(), mode: InstallMode = InstallMode.New): AppEntity {
        val staged = runBlocking { quil.container.stager.stageUri(Uri.fromFile(zip)) }
        val app = runBlocking { repo.install(staged.request, mode, granted) }
        if (app.id !in quil.installedIds()) quil.installedIds().add(app.id)
        return app
    }

    private fun wwwFiles(app: AppEntity): Map<String, String> {
        val www = repo.wwwDir(app.id)
        return www.walkTopDown().filter { it.isFile }.associate { it.relativeTo(www).invariantSeparatorsPath to sha(it) }
    }

    /** Nomes e SHA-256 de cada entrada do arquivo exportado (descompactadas). */
    private fun zipFiles(f: File): Map<String, String> = ZipFile(f).use { z -> z.entries().asSequence().associate { it.name to sha(z.getInputStream(it).readBytes()) } }

    private fun assertNoSentinel(label: String, file: File, values: Collection<String>) {
        val raw = file.readBytes()
        val texts = ArrayList<Pair<String, ByteArray>>().apply { add("arquivo bruto" to raw) }
        if (file.name.endsWith(".quil") || file.name.endsWith(".zip")) {
            ZipFile(file).use { z -> z.entries().asSequence().forEach { e -> texts.add("entrada ${e.name}" to z.getInputStream(e).readBytes()); texts.add("nome da entrada" to e.name.toByteArray()) } }
        }
        for (v in values) {
            val forms = listOf("utf-8" to v.toByteArray(), "utf-16" to v.toByteArray(Charsets.UTF_16LE), "base64" to Base64.getEncoder().encode(v.toByteArray()))
            for ((where, bytes) in texts) for ((enc, needle) in forms) {
                assertFalse("$label: «$v» ($enc) apareceu em $where", indexOf(bytes, needle) >= 0)
            }
        }
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    // ------------------------------------------------------------------------------------------------ aceite principal

    @Test
    fun exportCarriesOnlyThePackageAndTheReimportedAppStartsClean() {
        // v1 do pacote tem um arquivo que a v2 não tem: o histórico guarda o velho, a exportação não leva
        val v1 = install(zip("v1.quil", files("1.0.0", mapOf("dados/antigo.txt" to sentinels.getValue("velho").toByteArray()))), granted = setOf("clipboard", "notifications"))
        val app = install(zip("v2.quil", files("1.1.0", mapOf("midia/grande.bin" to big))), granted = setOf("clipboard", "notifications"), mode = InstallMode.Update(v1.id))
        assertEquals(v1.id, app.id)
        assertEquals(setOf("clipboard", "notifications"), app.grantedPermissions)
        assertTrue("a versão anterior ficou no histórico", File(repo.appDir(app.id), "versions").exists())

        val s = quil.open(app)
        val sn = sentinels
        val planted = s.obj(
            """
            const S = ${JSONObject(sn)};
            await Quil.fs.writeText('nota.txt', S.fs);
            await Quil.fs.mkdir('pasta'); await Quil.fs.writeText('pasta/outra.txt', S.fs + '-2');
            let db = await Quil.sql.open('dados'); await db.exec('CREATE TABLE t (v TEXT)'); await db.exec('INSERT INTO t (v) VALUES (?)', [S.sql]); await db.close();
            db = await Quil.sql.open('cifrado', { encrypted: true }); await db.exec('CREATE TABLE t (v TEXT)'); await db.exec('INSERT INTO t (v) VALUES (?)', [S.sqlc]); await db.close();
            localStorage.setItem('chave', S.ls);
            await new Promise((res, rej) => { const r = indexedDB.open('banco', 1); r.onupgradeneeded = () => r.result.createObjectStore('o');
              r.onsuccess = () => { const tx = r.result.transaction('o', 'readwrite'); tx.objectStore('o').put(S.idb, 'k'); tx.oncomplete = () => { r.result.close(); res(); }; tx.onerror = () => rej(tx.error); };
              r.onerror = () => rej(r.error); });
            const c = await caches.open('c'); await c.put('/item', new Response(S.cache));
            const root = await navigator.storage.getDirectory(); const fh = await root.getFileHandle('opfs.txt', { create: true });
            const w = await fh.createWritable(); await w.write(S.opfs); await w.close();
            await Quil.secrets.set('chave-api', S.segredo); await Quil.secrets.set('token-oauth', S.token);
            await Quil.logs.add(S.log); console.log(S.console);
            // controle positivo: cada valor plantado é lido de volta pelo mesmo canal, senão "ausente depois" não prova nada
            const back = {};
            back.fs = await Quil.fs.readText('nota.txt');
            back.sql = (await (await Quil.sql.open('dados')).query('SELECT v FROM t'))[0].v;
            back.sqlc = (await (await Quil.sql.open('cifrado', { encrypted: true })).query('SELECT v FROM t'))[0].v;
            back.ls = localStorage.getItem('chave');
            back.idb = await new Promise((res, rej) => { const r = indexedDB.open('banco', 1); r.onsuccess = () => { const g = r.result.transaction('o').objectStore('o').get('k'); g.onsuccess = () => { r.result.close(); res(g.result); }; g.onerror = () => rej(g.error); }; r.onerror = () => rej(r.error); });
            back.cache = await (await (await caches.open('c')).match('/item')).text();
            back.opfs = await (await (await (await navigator.storage.getDirectory()).getFileHandle('opfs.txt')).getFile()).text();
            back.segredo = await Quil.secrets.get('chave-api'); back.token = await Quil.secrets.get('token-oauth');
            back.log = JSON.stringify(await Quil.logs.read(200)).includes(S.log);
            return back;
            """.trimIndent(),
            timeoutMs = 90_000,
        )
        for (k in listOf("fs", "sql", "sqlc", "ls", "idb", "cache", "opfs", "segredo", "token")) assertEquals("controle positivo: $k", sn.getValue(k), planted.getString(k))
        assertTrue("controle positivo: log", planted.getBoolean("log"))
        // nota privada (central Feedback e Erros) e o console, no armazenamento do próprio Quil
        quil.container.diagnostics.record(app, "INFO", "feedback", "user", sn.getValue("nota"))
        quil.waitFor(15_000, "nota privada e console registrados") {
            val all = quil.container.diagnostics.query(appId = app.id, limit = 500)
            all.any { sn.getValue("nota") in it.message } && all.any { sn.getValue("console") in it.message }
        }
        // controle positivo no disco: os dados do app estão mesmo nas pastas que a exportação NÃO pode tocar
        assertTrue(File(repo.dataDir(app.id), "nota.txt").readText().contains(sn.getValue("fs")))
        assertTrue(File(repo.dbDir(app.id), "dados").readBytes().toString(Charsets.ISO_8859_1).contains(sn.getValue("sql")))
        assertTrue("o cofre existe fora de www", File(repo.appDir(app.id), "secrets.json").exists())
        s.close()

        // ---- exportar
        val www = wwwFiles(app)
        val built = ExportIo.build(ctx, repo, app, asZip = false) { false }
        assertEquals("v2 tem 1.1.0 no nome", "limpo-1.1.0.quil", built.file.name)
        assertEquals("arquivos exportados = lista do pacote instalado", www, zipFiles(built.file))
        assertFalse("o arquivo antigo da v1 não vai", www.keys.any { it.startsWith("dados/") })
        assertEquals(CleanExport.SignatureState.NONE, built.signature)
        assertNoSentinel("exportado", built.file, sn.values)
        // nenhum caminho de dados, bancos, cofres, registros, prévia ou histórico
        for (name in zipFiles(built.file).keys) {
            assertTrue("caminho de uso no pacote: $name", listOf("data/", "db/", "versions/", "secrets", "dbkeys", "thumb", "audit", "sonda.json").none { name.startsWith(it) })
        }
        // salvar num destino escolhido pelo usuário
        val saved = scratch("saida.quil")
        ExportIo.saveTo(ctx, built.file, Uri.fromFile(saved))
        assertEquals(sha(built.file), sha(saved))
        assertNoSentinel("salvo", saved, sn.values)

        // ---- reimportar em "aparelho limpo": o original sai do aparelho
        val originalId = app.id
        val originalCreated = app.declaredCreatedAt
        runBlocking { AppCleanup.onRemove(ctx, originalId); repo.remove(originalId) }
        quil.instrumentation.runOnMainSync { WebDataCleaner.clear(ctx, originalId) }
        quil.installedIds().remove(originalId)
        assertEquals("o original saiu", null, runBlocking { repo.get(originalId) })

        val staged = runBlocking { quil.container.stager.stageUri(Uri.fromFile(saved)) }
        assertEquals("aparelho limpo: não há app igual instalado", null, staged.existing)
        assertTrue("sem bloqueios de compatibilidade: ${staged.blockers}", staged.blockers.isEmpty())
        val fresh = runBlocking { repo.install(staged.request, InstallMode.New, emptySet()) }.also { quil.installedIds().add(it.id) }
        assertNotEquals("id novo = origem web nova", originalId, fresh.id)
        assertEquals("Limpo", fresh.name)
        assertEquals("1.1.0", fresh.version)
        assertEquals(setOf("clipboard", "notifications"), fresh.declaredPermissions)
        assertEquals("nenhuma concessão veio junto", emptySet<String>(), fresh.grantedPermissions)
        assertEquals(emptySet<String>(), fresh.deniedPermissions)
        assertEquals(PermState.ASK, fresh.stateOf(QuilPermission.fromId("clipboard")!!))
        assertEquals("a criação declarada no pacote segue o pacote", originalCreated, fresh.declaredCreatedAt)
        assertEquals("a dependência redistribuível veio", app.dependencies, fresh.dependencies)
        assertEquals("mesmos arquivos e bytes", www, wwwFiles(fresh))

        // ---- executar offline (processo selado, rede cortada no kernel) e provar a ausência
        // com WebView antigo o app abre no GeckoView, que não tem processo selado: a ausência de dados é provada do mesmo jeito
        val sealed = com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null
        assertEquals("sem permissão de rede, pode ser estrito: ${Isolation.blockedBy(fresh)}", sealed, Isolation.defaultForNewApp(fresh))
        if (sealed) Isolation.setStrict(ctx, fresh.id, true)
        val intent = RunnerActivity.intent(ctx, fresh.id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (sealed) assertEquals(RunnerActivitySealed::class.java.name, intent.component!!.className)
        try {
            ctx.startActivity(intent)
            val dir = repo.dataDir(fresh.id)
            val end = System.currentTimeMillis() + 120_000
            var probe: File? = null
            while (System.currentTimeMillis() < end) {
                probe = File(dir, "sonda.json").takeIf { it.isFile && it.length() > 0 }
                if (probe != null) break
                Thread.sleep(300)
            }
            assertNotNull("o app reimportado não rodou offline (sem sonda.json)", probe)
            Thread.sleep(500)
            val r = JSONObject(probe!!.readText())
            android.util.Log.i("QuilTeste", "CleanExport sonda do reimportado: ${r.toString().take(3000)}")
            val iso = r.getJSONObject("isolation")
            assertEquals(r.toString(), sealed, iso.getBoolean("strictOffline") && iso.getBoolean("sealedProcess"))
            if (sealed) assertEquals("kernel", iso.getString("networkGuarantee"))
            assertEquals("a biblioteca redistribuível roda", "mini-ok", r.getString("mini"))
            for (k in listOf("fs", "sql", "secrets", "local", "idb", "caches", "opfs")) assertEquals("$k deveria estar vazio no aparelho limpo: $r", "[]", r.get(k).toString())
            val perms = r.getJSONObject("perms")
            assertEquals("[]", perms.getJSONArray("granted").toString())
            assertEquals("[]", perms.getJSONArray("denied").toString())
            assertEquals("[\"clipboard\",\"notifications\"]", perms.getJSONArray("declared").toString())
            val logs = r.getString("logs")
            for ((k, v) in sn) assertFalse("log do reimportado tem $k", v in logs)
            // nada plantado existe no disco do reimportado (dados, bancos, cofre, registro de atividade)
            for (f in repo.appDir(fresh.id).walkTopDown().filter { it.isFile && !it.path.contains("${File.separator}www${File.separator}") }) {
                val text = f.readBytes().toString(Charsets.ISO_8859_1)
                for ((k, v) in sn) assertFalse("${f.name} do reimportado tem $k", v in text)
            }
        } finally {
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            am.runningAppProcesses?.filter { it.processName.endsWith(":selado") }?.forEach { android.os.Process.killProcess(it.pid) }
        }
    }

    // ------------------------------------------------------------------------------------------------ HTML único

    @Test
    fun singleHtmlExportsTheOriginalBytes() {
        val app = quil.install("Solo", listOf("clipboard"))
        File(repo.dataDir(app.id), "nota.txt").apply { parentFile?.mkdirs() }.writeText(sentinels.getValue("fs"))
        File(repo.dbDir(app.id), "dados").apply { parentFile?.mkdirs() }.writeText(sentinels.getValue("sql"))
        val built = ExportIo.build(ctx, repo, app, asZip = false) { false }
        assertEquals("solo-1.0.0.html", built.file.name)
        assertEquals("os bytes do arquivo importado", app.sha256, sha(built.file))
        assertTrue(built.identicalToImport)
        assertEquals(1, built.entries)
        assertNoSentinel("html único", built.file, sentinels.values)
        // a opção .zip só vale para pacotes; um HTML único continua HTML
        assertEquals("solo-1.0.0.html", CleanExport.plan(repo, app, asZip = true).fileName)
    }

    @Test
    fun theZipOptionKeepsTheSameBytesWithAnotherExtension() {
        val app = install(zip("z.quil", files("2.0.0")))
        val quilFile = ExportIo.build(ctx, repo, app, asZip = false) { false }
        val quilBytes = quilFile.file.readBytes()
        val zipFile = ExportIo.build(ctx, repo, app, asZip = true) { false }
        assertEquals("limpo-2.0.0.quil", quilFile.file.name)
        assertEquals("limpo-2.0.0.zip", zipFile.file.name)
        assertEquals("a extensão muda, os bytes não", sha(quilBytes), sha(zipFile.file))
        assertEquals(wwwFiles(app), zipFiles(zipFile.file))
    }

    // ------------------------------------------------------------------------------------------------ assinatura

    private fun signedBundle(version: String): File {
        val entries = files(version)
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val hashes = entries.mapValues { sha(it.value) }
        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(PackageSignature.payload(manifestId, version, hashes)) }.sign()
        val enc = Base64.getEncoder()
        val sigJson = JSONObject().put("format", "quil-sig-v1").put("publicKey", enc.encodeToString(pair.public.encoded))
            .put("files", JSONObject(hashes)).put("signature", enc.encodeToString(sig)).toString().toByteArray()
        return zip("assinado-$version.quil", entries + (PackageSignature.FILE to sigJson))
    }

    @Test
    fun theSignatureTravelsOnlyWhenTheSignedBytesAreIdentical() {
        val app = install(signedBundle("3.0.0"))
        assertTrue("a assinatura foi reconhecida na importação", app.signer.isNotEmpty())

        val kept = ExportIo.build(ctx, repo, app, asZip = false) { false }
        assertEquals(CleanExport.SignatureState.KEPT, kept.signature)
        assertTrue(PackageSignature.FILE in zipFiles(kept.file))
        // a assinatura do arquivo exportado confere de verdade, com a mesma chave
        val dir = scratch("extraido").also { it.mkdirs() }
        ZipFile(kept.file).use { z -> z.entries().asSequence().forEach { e -> File(dir, e.name).apply { parentFile?.mkdirs() }.writeBytes(z.getInputStream(e).readBytes()) } }
        val verified = PackageSignature.verify(dir, manifestId, "3.0.0")
        assertTrue(verified.toString(), verified is SignatureResult.Valid)
        assertEquals(app.signer, (verified as SignatureResult.Valid).fingerprint)

        // os bytes instalados deixam de ser os assinados: a assinatura NÃO acompanha (seria uma mentira)
        val index = File(repo.wwwDir(app.id), "index.html")
        index.appendText("\n<!-- alterado depois da instalação -->")
        val plan = CleanExport.plan(repo, app)
        assertEquals(CleanExport.SignatureState.DROPPED, plan.signature)
        assertTrue(plan.signatureNote.orEmpty(), "retirada" in plan.signatureNote.orEmpty())
        val dropped = ExportIo.build(ctx, repo, app, asZip = false) { false }
        assertEquals(CleanExport.SignatureState.DROPPED, dropped.signature)
        assertFalse(PackageSignature.FILE in zipFiles(dropped.file))
        assertEquals("o resto sai como está instalado agora", sha(index), zipFiles(dropped.file).getValue("index.html"))
    }

    // ------------------------------------------------------------------------------------------------ cancelamento e falta de espaço

    @Test
    fun cancellationAndLackOfSpaceLeaveNothingBehind() {
        val app = install(zip("grande.quil", files("4.0.0", mapOf("midia/grande.bin" to big))))
        val out = scratch("saidas").also { it.mkdirs() }.let { File(it, "grande.quil") }
        fun assertClean(why: String) {
            assertFalse("$why: saída", out.exists())
            assertFalse("$why: sobra .part", File(out.path + ".part").exists())
        }

        // cancelado antes de começar
        try { CleanExport.build(repo, app, out, cancelled = { true }); fail("devia cancelar") } catch (e: CleanExport.Cancelled) { /* esperado */ }
        assertClean("cancelado no início")

        // cancelado no meio da cópia (depois de vários blocos do arquivo grande)
        var polls = 0
        try { CleanExport.build(repo, app, out, cancelled = { ++polls > 4 }); fail("devia cancelar no meio") } catch (e: CleanExport.Cancelled) { /* esperado */ }
        assertTrue("o cancelamento veio do meio, não do começo: $polls consultas", polls in 5..40)
        assertClean("cancelado no meio")

        // sem espaço: recusa ANTES de gravar, dizendo quanto falta
        try { CleanExport.build(repo, app, out, freeSpace = { 1024L }); fail("devia recusar") } catch (e: CleanExport.NotEnoughSpace) {
            assertTrue(e.message.orEmpty(), "MB livres" in e.message.orEmpty())
            assertEquals(1024L, e.free)
            assertTrue(e.needed > 300 * 1024)
        }
        assertClean("sem espaço")

        // destino impossível (a "pasta" é um arquivo): erro de E/S claro e nada deixado
        val notADir = scratch("arquivo").also { it.writeText("x") }
        try { CleanExport.build(repo, app, File(notADir, "sub/saida.quil")); fail("devia falhar") } catch (e: IOException) { /* esperado */ }
        assertFalse(File(notADir, "sub/saida.quil.part").exists())

        // sobra de uma tentativa anterior que travou: é descartada, não vira parte do arquivo
        File(out.path + ".part").writeText("lixo de uma exportação que travou")
        val ok = CleanExport.build(repo, app, out)
        assertEquals(wwwFiles(app), zipFiles(ok.file))
        assertFalse(File(out.path + ".part").exists())
    }

    @Test
    fun savingToTheChosenDocumentNeverLeavesAPartialFile() {
        val app = install(zip("salvar.quil", files("5.0.0", mapOf("midia/grande.bin" to big))))
        val built = ExportIo.build(ctx, repo, app, asZip = false) { false }
        assertTrue(built.file.length() > 128 * 1024)

        // cancelado no meio: o documento parcial é apagado
        val dest = scratch("destino.quil")
        var polls = 0
        try { ExportIo.saveTo(ctx, built.file, Uri.fromFile(dest)) { ++polls > 1 }; fail("devia cancelar") } catch (e: CleanExport.Cancelled) { /* esperado */ }
        assertFalse("documento parcial ficou", dest.exists())

        // disco cheio no meio da gravação (erro de E/S do destino): o documento é descartado e o erro chega a quem chamou
        var discarded = false
        val full = object : OutputStream() {
            var n = 0
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > 100 * 1024) throw IOException("No space left on device") }
        }
        try { ExportIo.writeOrDiscard(built.file, { full }, { discarded = true }, { false }); fail("devia falhar") } catch (e: IOException) {
            assertEquals("No space left on device", e.message)
        }
        assertTrue("o documento parcial devia ser descartado", discarded)

        // destino que não aceita gravação
        discarded = false
        try { ExportIo.writeOrDiscard(built.file, { null }, { discarded = true }, { false }); fail("devia falhar") } catch (e: IOException) { /* esperado */ }
        assertTrue(discarded)

        // e o caminho feliz grava tudo
        val good = scratch("bom.quil")
        assertEquals(built.file.length(), ExportIo.saveTo(ctx, built.file, Uri.fromFile(good)))
        assertEquals(sha(built.file), sha(good))
    }

    // ------------------------------------------------------------------------------------------------ prévia

    @Test
    fun thePreviewShowsSizeExternalAddressesAndEmbeddedSecretsWithoutTheirValues() {
        val secretValue = "sk-" + "abcdefghijklmnopqrstuvwx" + token.filter { it.isLetterOrDigit() }.padEnd(8, 'a')
        val code = "const KEY = \"$secretValue\";\nfetch('https://api.exemplo.com/v1');\n".toByteArray()
        val app = install(zip("previa.quil", files("6.0.0", mapOf("app.js" to code))))
        val p = CleanExport.preview(repo, app)
        assertEquals(wwwFiles(app).size, p.plan.items.size)
        assertTrue(p.plan.rawBytes > code.size)
        assertEquals(listOf("api.exemplo.com"), p.external.map { it.host })
        assertEquals(listOf("app.js"), p.external.single().files)
        assertEquals(1, p.secrets.size)
        assertEquals("app.js", p.secrets.single().file)
        assertEquals(1, p.secrets.single().line)
        assertEquals("chave de serviço conhecida", p.secrets.single().kind)
        // o valor do segredo não aparece em lugar nenhum da prévia
        val shown = p.secrets.joinToString { "${it.file}:${it.line}:${it.kind}" } + p.external.joinToString { it.host } + p.notIncluded.joinToString() + p.licenseNotes.joinToString()
        assertFalse(secretValue in shown)
        assertTrue("o que não vai é dito por extenso", p.notIncluded.any { "senhas" in it })
        assertEquals("a dependência com licença MIT não gera aviso", emptyList<String>(), p.licenseNotes)
    }

    @Test
    fun theSentinelCheckerWouldCatchALeakInAnyEncoding() {
        // controle negativo do próprio teste: um pacote que VAZA (dados dentro do arquivo) tem de ser pego, em UTF-8, UTF-16 e Base64
        val fs = sentinels.getValue("fs")
        val variants = mapOf(
            "utf-8" to fs.toByteArray(),
            "utf-16" to fs.toByteArray(Charsets.UTF_16LE),
            "base64" to Base64.getEncoder().encode(fs.toByteArray()),
        )
        for ((name, bytes) in variants) {
            val leaky = zip("vazado-$name.quil", files("7.0.0", mapOf("data/nota.bin" to bytes)))
            try {
                assertNoSentinel("controle negativo $name", leaky, sentinels.values)
                fail("o verificador não pegou um vazamento em $name")
            } catch (e: AssertionError) {
                assertTrue(e.message.orEmpty(), "apareceu" in e.message.orEmpty())
            }
        }
        // e um pacote limpo passa
        assertNoSentinel("controle limpo", zip("limpo.quil", files("7.0.0")), sentinels.values)
    }

    @Test
    fun theShareAddressServesExactlyTheExportedFileAndNothingElse() {
        val app = install(zip("compartilhar.quil", files("8.0.0")))
        val built = ExportIo.build(ctx, repo, app, asZip = false) { false }
        val uri = ExportIo.uriFor(ctx, built.file)
        assertEquals("content", uri.scheme)
        ctx.contentResolver.openInputStream(uri)!!.use { assertEquals(sha(built.file), sha(it.readBytes())) }
        // a pasta do app (dados, cofre) não é exposta pelo FileProvider
        val secret = File(repo.appDir(app.id), "secrets.json").apply { writeText("{}") }
        try { ExportIo.uriFor(ctx, secret); fail("o FileProvider expôs a pasta interna do app") } catch (e: IllegalArgumentException) { /* esperado */ }
    }

    @Test
    fun aPackageWithUnexpectedExtraFilesIsNeverCollapsedIntoOneHtml() {
        val app = quil.install("Estranho", emptyList())
        File(repo.wwwDir(app.id), "extra.txt").writeText("arquivo a mais dentro do pacote instalado")
        val plan = CleanExport.plan(repo, app)
        assertFalse("nada é descartado em silêncio", plan.single)
        assertEquals(setOf("index.html", "extra.txt"), plan.items.map { it.path }.toSet())
        assertEquals("estranho-1.0.0.quil", plan.fileName)
    }
}
