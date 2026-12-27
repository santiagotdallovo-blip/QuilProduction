package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.wipe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Bancos comuns continuam iguais; bancos cifrados não deixam texto no disco nem são apagados por uma chave errada. */
@RunWith(AndroidJUnit4::class)
class SqlTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private val fill =
        "await db.exec('CREATE TABLE IF NOT EXISTS t (id INTEGER PRIMARY KEY, nome TEXT, dados BLOB, n REAL)'); " +
            "const a = await db.exec('INSERT INTO t (nome, dados, n) VALUES (?, ?, ?)', ['MARCADOR-SECRETO-QUIL', new Uint8Array([1,2,3]), 2.5]); " +
            "await db.batch([{ sql: 'INSERT INTO t (nome) VALUES (?)', params: ['b'] }, { sql: 'UPDATE t SET n = ? WHERE id = ?', params: [7, a.lastInsertId] }]); " +
            "const r = await db.query('SELECT nome, dados, n FROM t ORDER BY id'); await db.close(); "

    @Test
    fun plainAndEncryptedDatabasesKeepData() {
        val app = quil.install("Banco")
        val s = quil.open(app)
        val plain = s.obj(
            "const db = await Quil.sql.open('comum'); $fill " +
                "return { changes: a.changes, linhas: r.length, nome: r[0].nome, n: r[0].n, enc: db.encrypted };",
        )
        assertEquals(1, plain.getInt("changes"))
        assertEquals(2, plain.getInt("linhas"))
        assertEquals("MARCADOR-SECRETO-QUIL", plain.getString("nome"))
        assertEquals(7, plain.getInt("n"))
        for (options in listOf("{ encrypted: true }", "{ password: 'senha-muito-longa-1' }")) {
            val name = if ("password" in options) "porta" else "aparelho"
            val r = s.obj(
                "let db = await Quil.sql.open('$name', $options); $fill db = await Quil.sql.open('$name', $options); " +
                    "const again = await db.query('SELECT count(*) FROM t'); await db.close(); " +
                    "return { enc: db.encrypted, nome: r[0].nome, blob: r[0].dados.length, total: again[0]['count(*)'] };",
            )
            assertTrue(r.toString(), r.getBoolean("enc"))
            assertEquals("MARCADOR-SECRETO-QUIL", r.getString("nome"))
            assertEquals(3, r.getInt("blob"))
            assertEquals(2, r.getInt("total"))
        }
        val dir = File(quil.context.filesDir, "apps/${app.id}/db")
        assertTrue(File(dir, "comum").readBytes().toString(Charsets.ISO_8859_1).contains("MARCADOR-SECRETO-QUIL"))
        for (name in listOf("aparelho", "porta")) {
            for (file in dir.listFiles()!!.filter { it.name.startsWith(name) }) {
                val text = file.readBytes().toString(Charsets.ISO_8859_1)
                assertTrue("${file.name} guarda texto legível", "MARCADOR-SECRETO-QUIL" !in text && "SQLite format 3" !in text)
            }
        }
    }

    /** A cópia feita antes de uma atualização, com o app gravando sem parar: cada uma tem de abrir inteira. */
    @Test
    fun aSafetyCopyOfADatabaseBeingWrittenIsWhole() {
        for ((name, options) in listOf("comum" to "{}", "cifrado" to "{ password: 'senha-muito-longa-1' }")) {
            val app = quil.install("Grava $name"); val s = quil.open(app); s.js(writeForever(options))
            val repo = quil.container.repository; val bad = ArrayList<String>(); val start = s.raw("voltas").toInt()
            repeat(15) { i ->
                val v = kotlinx.coroutines.runBlocking { repo.versions.snapshot(quil.app(app.id)) }!!; assertTrue(v.hasData)
                val f = File(repo.appDir(app.id), "versions/${v.id}/db/vivo")
                val said = whole(f, name == "cifrado")
                if (said != "ok 1500") bad += "cópia $i: ${said.take(160)}"
            }
            // quem grava sem dar trégua é fechado para a cópia sair inteira: raro, e continua sendo uma cópia certa
            val closed = !RunnerActivity.isLive(app.id); val turns = if (closed) -1 else s.raw("voltas").toInt() - start
            android.util.Log.i("QuilTeste", "[sql] $name: ${if (closed) "fechado para copiar" else "$turns gravações durante 15 cópias"}; estragadas: ${bad.size}")
            assertTrue("o app gravou durante as cópias", closed || turns > 15); assertEquals("cópias estragadas", emptyList<String>(), bad)
            if (!closed) s.js("window.parar = true; return 1")
        }
    }

    /** O mesmo com o backup do Quil inteiro, que copiava os bancos dos apps arquivo por arquivo. */
    @Test
    fun theFullBackupTakesWholeDatabasesWhileAnAppWrites() {
        val app = quil.install("Grava sem parar"); val s = quil.open(app); s.js(writeForever("{}")); val c = quil.context; val zip = File(c.cacheDir, "vivo.quilbackup"); val out = File(c.cacheDir, "vivo-aberto").apply { wipe(); mkdirs() }
        val bad = ArrayList<String>(); val start = s.raw("voltas").toInt()
        repeat(4) { i ->
            val r = zip.outputStream().use { com.santiovox.quilproduction.backup.EcosystemBackup.export(c, it, null, com.santiovox.quilproduction.backup.EcosystemBackup.Options()) }
            out.listFiles()!!.forEach { it.delete() }
            java.util.zip.ZipFile(zip).use { z -> z.entries().asSequence().filter { it.name.startsWith("files/apps/${app.id}/db/") }.forEach { e -> z.getInputStream(e).use { x -> File(out, e.name.substringAfterLast('/')).outputStream().use { x.copyTo(it) } } } }
            val said = whole(File(out, "vivo"), false); if (said != "ok 1500") bad += "backup $i: ${said.take(160)} ${r.notes}"
        }
        val closed = !RunnerActivity.isLive(app.id); val turns = if (closed) -1 else s.raw("voltas").toInt() - start; android.util.Log.i("QuilTeste", "[sql] backup inteiro: ${if (closed) "fechado para copiar" else "$turns gravações durante 4 backups"}; estragados: ${bad.size}"); zip.delete(); out.wipe()
        assertTrue("o app gravou durante os backups", closed || turns > 4); assertEquals("bancos estragados", emptyList<String>(), bad); if (!closed) s.js("window.parar = true; return 1")
    }

    private fun writeForever(options: String) =
        "const db = await Quil.sql.open('vivo', $options); await db.exec('CREATE TABLE t (id INTEGER PRIMARY KEY, d BLOB)'); " +
            "await db.exec('WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 1500) INSERT INTO t (d) SELECT randomblob(4000) FROM c'); " +
            "window.voltas = 0; (async () => { while (!window.parar) { await db.exec('UPDATE t SET d = randomblob(3000 + abs(random()) % 2000) WHERE id % 5 = ?', [voltas % 5]); voltas++; } })(); return 1"

    private fun whole(f: File, cipher: Boolean): String = runCatching {
        val e = if (!cipher) com.santiovox.quilproduction.runtime.FrameworkEngine(f, false) else com.santiovox.quilproduction.runtime.CipherEngine(f, "senha-muito-longa-1".toByteArray(), false)
        e.use { it.statement("PRAGMA integrity_check").simpleQueryForString().orEmpty() + " " + it.statement("SELECT count(*) FROM t").simpleQueryForLong() }
    }.getOrElse { it.toString() }

    @Test
    fun wrongKeyNeverDestroysTheFile() {
        val app = quil.install("Cofre")
        val s = quil.open(app)
        s.js("const db = await Quil.sql.open('cofre', { password: 'senha-certa-123' }); await db.exec('CREATE TABLE x (v)'); await db.exec('INSERT INTO x VALUES (42)'); await db.close(); return 1;")
        s.js("const db = await Quil.sql.open('aberto'); await db.exec('CREATE TABLE y (v)'); await db.close(); return 1;")
        val file = File(quil.context.filesDir, "apps/${app.id}/db/cofre")
        val before = file.readBytes()
        val codes = s.obj(
            "async function code(name, o) { try { const d = await Quil.sql.open(name, o); await d.close(); return 'abriu'; } catch (e) { return e.code; } } " +
                "return { errada: await code('cofre', { password: 'senha-errada-999' }), semChave: await code('cofre'), " +
                "chaveDoAparelho: await code('cofre', { encrypted: true }), comumCifrado: await code('aberto', { encrypted: true }), " +
                "curta: await code('novo', { password: '123' }) };",
        )
        assertEquals("wrong_key", codes.getString("errada"))
        assertEquals("wrong_key", codes.getString("semChave"))
        assertEquals("wrong_key", codes.getString("chaveDoAparelho"))
        assertEquals("wrong_key", codes.getString("comumCifrado"))
        assertEquals("bad_args", codes.getString("curta"))
        assertTrue("o arquivo mudou ou sumiu", file.readBytes().contentEquals(before))
        assertEquals(42, s.js("const d = await Quil.sql.open('cofre', { password: 'senha-certa-123' }); const r = await d.query('SELECT v FROM x'); await d.close(); return r[0].v;"))
    }

    @Test
    fun anInteractiveTransactionIsAllOrNothing() {
        val s = quil.open(quil.install("Transacao"))
        val r = s.obj(
            "const db = await Quil.sql.open('caixa'); await db.exec('CREATE TABLE c (id INTEGER PRIMARY KEY, saldo INTEGER)'); await db.exec('INSERT INTO c VALUES (1, 100), (2, 0)'); " +
                "const passar = (v) => db.transaction(async tx => { const a = await tx.get('SELECT saldo FROM c WHERE id = 1'); await tx.exec('UPDATE c SET saldo = saldo - ? WHERE id = 1', [v]); " +
                "if (a.saldo < v) throw new Error('sem saldo'); await tx.exec('UPDATE c SET saldo = saldo + ? WHERE id = 2', [v]); return a.saldo; }); " +
                "const dois = await Promise.all([passar(30), passar(20)]); let erro = ''; try { await passar(500); } catch (e) { erro = e.message; } " +
                "let solto = ''; try { await db.commit(); } catch (e) { solto = e.code; } " +
                "await db.begin(); await db.exec('DELETE FROM c'); await db.close(); const de = await Quil.sql.open('caixa'); " +
                "return { dois, erro, solto, fim: await de.query('SELECT saldo FROM c ORDER BY id') };",
        )
        assertEquals("[100,70]", r.getJSONArray("dois").toString())
        assertEquals("sem saldo", r.getString("erro")); assertEquals("bad_request", r.getString("solto"))
        assertEquals("fechar com a transação aberta desfaz", "[{\"saldo\":50},{\"saldo\":50}]", r.getJSONArray("fim").toString())
    }
}
