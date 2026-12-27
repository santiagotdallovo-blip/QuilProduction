package com.santiovox.quilproduction

import android.content.Context
import android.system.Os
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.runtime.LinuxDistro
import com.santiovox.quilproduction.runtime.TermuxInternal
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipFile

/**
 * AD-01: o Linux do Quil do zero, sem o app nem a infraestrutura do Termux e sem internet: compila e roda um projeto, instala um pacote do repositório
 * próprio, e passa um ambiente antigo (o bootstrap que a 4.12 instalava, montado aqui) para o novo, com volta.
 */
@RunWith(AndroidJUnit4::class)
class LinuxBaseTest {
    private val quil = QuilHarness()
    private val ctx get() = quil.context

    @Before fun setUp() { assumeTrue("O Linux do Quil não veio para esta arquitetura", TermuxInternal.available(ctx)); quil.trusted(true) }

    @After fun tearDown() = quil.cleanUp()

    private fun first(s: QuilHarness.Session, key: String, body: String): JSONObject {
        s.start(key, body); s.answerConfirm(true, 60_000)
        return JSONObject((s.result(key, 15 * 60_000) as JSONObject).toString())
    }

    @Test
    fun fromScratchOfflineCompilesAProjectAndInstallsFromTheOwnRepository() {
        // nada do Termux no APK: nem o bootstrap, nem as bibliotecas que o proot de lá pedia
        val libs = File(ctx.applicationInfo.nativeLibraryDir).list().orEmpty().toSet()
        assertTrue(libs.toString(), libs.none { it in setOf("libquiltermuxboot.so", "libqtalloc.so", "libandroid-shmem.so") })
        val app = quil.install("Linux do zero", listOf("termux")) // sem network.internet: nenhum programa consegue abrir um socket de rede
        val s = quil.open(app); val t0 = System.currentTimeMillis()
        val r = first(
            s, "zero",
            "const antes = await Quil.termux.internal.status(); " +
                "await Quil.linux.writeFile('projeto/main.c', '#include <stdio.h>\\nint dobro(int);\\nint main(void){ printf(\"%d\\\\n\", dobro(21)); return 0; }\\n'); " +
                "await Quil.linux.writeFile('projeto/dobro.c', 'int dobro(int x){ return 2 * x; }\\n'); " +
                "await Quil.linux.writeFile('projeto/Makefile', 'programa: main.o dobro.o\\n\\tcc -o \$@ \$^\\n%.o: %.c\\n\\tcc -c -o \$@ \$<\\n'); " +
                "const r = await Quil.linux.exec('cd ~/projeto && make -s && ./programa && head -n 1 /etc/apk/repositories', { timeout: 120000 }); " +
                "return { antes, depois: await Quil.termux.internal.status(), r };",
        )
        Log.i("LinuxBaseTest", "do zero até o programa rodar: ${System.currentTimeMillis() - t0} ms")
        assertFalse(r.getJSONObject("antes").getBoolean("installed"))
        val st = r.getJSONObject("depois")
        assertEquals(st.toString(), listOf("quil", "apk", "musl", "false"), listOf("environment", "packages", "libc", "canMigrate").map { st.get(it).toString() })
        assertTrue(r.toString(), r.getJSONObject("r").getBoolean("ok"))
        assertEquals(listOf("42", "/opt/quil/repo"), r.getJSONObject("r").getString("stdout").trim().lines())

        // o Python e o Git saem do repositório que veio no Quil, sem rede e sem pedir a permissão dela
        s.start("pacotes", "const i = await Quil.packages.install(['python', 'git'], { offline: true, timeout: 600000 }); " +
            "const r = await Quil.linux.exec('python -c \"import sqlite3, ssl; print(6 * 7)\"; git init -q r && cd r && git config user.email a@b && git config user.name a && echo 1 > x && git add x && git commit -qm um && git log --oneline | wc -l', { timeout: 120000 }); return { i, r };")
        s.answerConfirm(true, 60_000)
        val p = s.result("pacotes", 10 * 60_000) as JSONObject
        assertTrue(p.toString(), p.getJSONObject("i").getBoolean("ok"))
        assertEquals(p.toString(), listOf("42", "1"), p.getJSONObject("r").getString("stdout").trim().lines())

        // um pacote adulterado no repositório não entra: a assinatura do índice e o resumo do pacote são conferidos na raiz do app
        val t = LinuxBase.tools(ctx)
        val apk = File(t, "repo/${LinuxBase.arch}").listFiles()!!.first { it.name.startsWith("tree-") }; val good = apk.readBytes()
        try {
            apk.writeBytes(good.clone().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
            val bad = s.obj("const r = await Quil.linux.exec('apk add --no-network --repositories-file /opt/quil/local.txt tree 2>&1; echo codigo=\$?'); return r;", 120_000).getString("stdout")
            assertTrue(bad, "ERROR" in bad && "codigo=0" !in bad)
        } finally { apk.writeBytes(good) }
        // com o repositório certo de volta, o que ficou pela metade é consertado
        val ok = s.obj("const r = await Quil.linux.exec('apk fix --no-network --repositories-file /opt/quil/local.txt tree >/dev/null 2>&1; tree --version | head -c 4'); return r;", 120_000)
        assertEquals(ok.toString(), "tree", ok.getString("stdout").trim())
    }

    /** O ambiente que a 4.12 instalava: o mesmo bootstrap e a mesma segunda etapa (código daquela versão). */
    private fun installOld(c: Context, id: String) = runBlocking {
        val p = TermuxInternal.paths(c, id); p.base.mkdirs()
        val zip = File(c.cacheDir, "bootstrap-antigo.zip")
        val sample = InstrumentationRegistry.getInstrumentation().context.assets
        org.junit.Assume.assumeTrue("NÃO EXECUTADO: a amostra do ambiente antigo só existe para x86_64", "libquiltermuxboot.so" in sample.list("").orEmpty())
        sample.open("libquiltermuxboot.so").use { i -> zip.outputStream().use { i.copyTo(it) } }
        val staging = File(p.base, "usr.novo")
        staging.mkdirs()
        val stagingCanon = staging.canonicalPath
        ZipFile(zip).use { z ->
            var symlinks: String? = null
            val entries = z.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.name == "SYMLINKS.txt") {
                    symlinks = z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
                    continue
                }
                val f = TermuxInternal.safeChild(staging, e.name) ?: throw IOException("entrada recusada no bootstrap: ${e.name.take(120)}")
                if (e.isDirectory) {
                    f.mkdirs()
                    continue
                }
                f.parentFile?.mkdirs()
                z.getInputStream(e).use { i -> FileOutputStream(f).use { o -> i.copyTo(o, 64 * 1024) } }
                Os.chmod(f.path, 448 /* 0700 */)
            }
            // Links por último (como o app Termux): nenhum arquivo é gravado através de um link.
            symlinks?.lineSequence()?.forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split('←')
                if (parts.size != 2) throw IOException("linha inválida em SYMLINKS.txt")
                val link = TermuxInternal.safeChild(staging, parts[1]) ?: throw IOException("link recusado: ${parts[1].take(120)}")
                val parent = link.parentFile ?: throw IOException("link sem pasta")
                parent.mkdirs()
                val pc = parent.canonicalPath
                if (pc != stagingCanon && !pc.startsWith("$stagingCanon/")) throw IOException("link fora do bootstrap: ${parts[1].take(120)}")
                Os.symlink(parts[0], link.path)
            }
        }
        File(staging, "tmp").mkdirs()
        if (!staging.renameTo(p.usr)) throw IOException("não foi possível ativar o bootstrap")
        zip.delete(); listOf(p.home, p.cache, p.tmp, p.root).forEach { it.mkdirs() }
        val r = old(c, id, "bash \$PREFIX/etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh")
        assertEquals(String(r.stderr).takeLast(800), 0, r.code)
        File(p.usr, "var/lib/dpkg/status").copyTo(File(p.usr, "var/lib/dpkg/status.quil-bootstrap"), overwrite = true)
        p.marker.writeText(JSONObject().put("bootstrap", "2026.11.29-r1").toString())
    }

    private suspend fun old(c: Context, id: String, script: String) =
        TermuxInternal.runCapture(c, id, listOf("${TermuxInternal.GUEST_PREFIX}/bin/bash", "-c", script), TermuxInternal.GUEST_HOME, emptyMap(), false, null, 600_000, "teste antigo")

    @Test
    fun anOldEnvironmentIsCopiedCheckedAndCanComeBack() {
        val app = quil.install("Ambiente antigo", listOf("termux")); val base = TermuxInternal.paths(ctx, app.id).base
        installOld(ctx, app.id)
        runBlocking {
            // o que o app tinha: arquivos, links, um roteiro com o caminho do Termux, um programa da libc do Android e pacotes marcados como manuais
            val r = old(ctx, app.id, "mkdir -p quil/dados bin; echo conteudo > quil/dados/a.txt; ln -s quil/dados/a.txt atalho; printf '#!/data/data/com.termux/files/usr/bin/bash\\necho roteiro \"\$PREFIX\"\\n' > bin/r.sh; chmod 755 bin/r.sh; " +
                "cp \$PREFIX/bin/bash bin/antigo; echo 'com espaço' > 'nome com espaço.txt'; " +
                "printf 'Package: tree\\nStatus: install ok installed\\nVersion: 1\\nArchitecture: all\\nMaintainer: q\\nDescription: t\\n\\nPackage: pacote-que-nao-existe\\nStatus: install ok installed\\nVersion: 1\\nArchitecture: all\\nMaintainer: q\\nDescription: t\\n\\n' >> \$PREFIX/var/lib/dpkg/status; bin/r.sh")
            assertEquals(String(r.stderr), "roteiro /data/data/com.termux/files/usr", String(r.stdout).trim())
        }
        val s = quil.open(app)
        val before = first(s, "antes", "const st = await Quil.termux.internal.status(); const r = await Quil.linux.exec('cat ~/atalho; echo \$PREFIX'); return { st, r };")
        assertEquals(before.toString(), "termux", before.getJSONObject("st").getString("environment"))
        assertTrue(before.getJSONObject("st").getBoolean("canMigrate"))
        assertEquals(before.toString(), listOf("conteudo", "/data/data/com.termux/files/usr"), before.getJSONObject("r").getString("stdout").trim().lines())

        // só testar: nada muda
        s.start("teste", "return await Quil.termux.internal.migrate({ dryRun: true });"); s.answerConfirm(true, 60_000)
        val trial = s.result("teste", 15 * 60_000) as JSONObject
        assertTrue(trial.toString(), trial.getBoolean("ok")); assertTrue(LinuxBase.usesOld(base)); assertFalse(File(base, "casa").exists())

        s.start("passar", "return await Quil.termux.internal.migrate();"); s.answerConfirm(true, 60_000)
        val done = s.result("passar", 15 * 60_000) as JSONObject
        Log.i("LinuxBaseTest", "passagem: $done")
        assertEquals(done.toString(), "[\"tree\"]", done.getJSONArray("packages").toString())
        assertEquals(done.toString(), "[\"pacote-que-nao-existe\"]", done.getJSONArray("missing").toString())
        assertEquals(done.toString(), "[\"bin\\/antigo\"]", done.getJSONArray("rebuild").toString())
        val after = s.obj("const st = await Quil.termux.internal.status(); const r = await Quil.linux.exec('cat ~/atalho \"\$HOME/nome com espaço.txt\"; ~/bin/r.sh; command -v tree; echo novo > ~/depois.txt'); return { st, r };", 120_000)
        assertEquals(after.toString(), "quil", after.getJSONObject("st").getString("environment"))
        assertTrue(after.getJSONObject("st").getBoolean("oldKept"))
        assertEquals(after.toString(), listOf("conteudo", "com espaço", "roteiro /usr", "/usr/bin/tree"), after.getJSONObject("r").getString("stdout").trim().lines())

        // voltar: o ambiente antigo está inteiro e não viu o que foi feito no novo
        val back = s.obj("const st = await Quil.termux.internal.rollback(); const r = await Quil.linux.exec('~/bin/antigo -c \"echo roda\"; ls ~/depois.txt 2>&1; echo \$PREFIX'); return { st, r };", 120_000)
        assertEquals(back.toString(), "termux", back.getJSONObject("st").getString("environment"))
        val out = back.getJSONObject("r").getString("stdout").trim().lines()
        assertEquals(back.toString(), "roda", out[0]); assertTrue(back.toString(), "No such file" in out[1]); assertEquals("/data/data/com.termux/files/usr", out[2])

        // de novo para o novo, e agora apagar o antigo
        s.start("outra", "return await Quil.termux.internal.migrate();"); s.answerConfirm(true, 60_000); s.result("outra", 15 * 60_000)
        s.start("apagar", "return await Quil.termux.internal.forgetOld();"); s.answerConfirm(true, 60_000)
        val freed = s.result("apagar", 10 * 60_000) as JSONObject
        assertTrue(freed.toString(), freed.getLong("freedBytes") > 50_000_000)
        assertFalse(File(base, "usr").exists()); assertFalse(File(base, "home").exists())
        assertEquals("conteudo", s.obj("const r = await Quil.linux.exec('cat ~/atalho'); return r;", 60_000).getString("stdout").trim())
    }
}
