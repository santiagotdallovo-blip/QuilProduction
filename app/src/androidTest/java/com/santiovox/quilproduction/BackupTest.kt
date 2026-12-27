package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.agent.AgentStore
import com.santiovox.quilproduction.backup.BackupException
import com.santiovox.quilproduction.backup.EcosystemBackup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * V5 §70 — backup integral e restauração em INSTALAÇÃO LIMPA, em três fases (o PC roda cada uma):
 * 1. `-e fase exportar`: cria estado real (2 apps; localStorage, IndexedDB, Quil.fs e Quil.secrets pela página;
 *    conexão do agente com chave no cofre; projeto do agente; modo de código confiável), exporta COM senha e segredos
 *    para cache/teste.quilbackup; testa senha errada, arquivo adulterado e cancelamento.
 * 2. o PC copia o arquivo, faz `pm clear` (instalação limpa) e devolve o arquivo; `-e fase preparar`: confere e prepara.
 * 3. `-e fase conferir` (processo novo: a restauração é aplicada ao iniciar): tudo voltou?
 * Fora dessas fases o teste é pulado.
 */
@RunWith(AndroidJUnit4::class)
class BackupTest {
    private val fase = InstrumentationRegistry.getArguments().getString("fase")
    private val quil = QuilHarness()
    private val c = quil.context
    private val file get() = File(c.cacheDir, "teste.quilbackup")
    private val pw = "senha-de-teste-123"

    private val html = """
        <!doctype html><meta charset="utf-8"><title>Backup A</title>
        <script type="quil+json">{"id":"com.teste.backup.a","name":"Backup A","version":"1.0.0","permissions":[]}</script>
        <script type="application/quil-limitations+json">{"schemaVersion":1,"appVersion":"1.0.0","targetSdkQuil":"4.7.0","items":[{"id":"l1","feature":"teste.backup.recurso","summary":"recurso que a IA não conseguiu usar (teste de backup)","impact":"o app não segue","evidence":"logcat: falhou","kind":"sdk_gap","confidence":"reported","workaround":"tentar de novo"}]}</script>
        <body>a</body>
    """.trimIndent()

    @Test
    fun ecosystemBackupSurvivesACleanInstall() {
        assumeTrue("só nas fases do PC", fase in setOf("exportar", "preparar", "conferir"))
        when (fase) {
            "exportar" -> exportar()
            "preparar" -> preparar()
            "conferir" -> conferir()
        }
    }

    private fun exportar() {
        val a = quil.installHtml(html, emptySet())
        val b = quil.install("Backup B")
        val s = quil.open(a)
        s.obj(
            "localStorage.setItem('chave', 'valor-local'); " +
                "await new Promise((ok, erro) => { const r = indexedDB.open('banco', 1); r.onupgradeneeded = () => r.result.createObjectStore('s'); " +
                "r.onsuccess = () => { const t = r.result.transaction('s', 'readwrite'); t.objectStore('s').put('valor-idb', 'k'); t.oncomplete = ok; t.onerror = erro; }; r.onerror = erro; }); " +
                "await Quil.fs.writeText('notas.txt', 'valor-arquivo'); await Quil.secrets.set('token', 'valor-secreto'); return { ok: true };",
        )
        s.close()
        AgentStore.saveProvider(c, AgentStore.Provider("", "Servidor do teste", "https://exemplo.invalid/v1", "m"), "chave-do-agente")
        File(c.filesDir, "agent/projetos/proj/index.html").apply { parentFile!!.mkdirs(); writeText("<p>projeto</p>") }
        quil.trusted(true)
        // 4.8.0: o que as áreas novas guardam também tem de sobreviver (escolhas de janela, limitações do relatório, datas)
        c.container.windowPrefs.setDisplay(a.id, com.santiovox.quilproduction.window.WindowPolicy.UserDisplay.ALWAYS)
        c.container.windowPrefs.setZoom(a.id, com.santiovox.quilproduction.window.WindowPolicy.UserZoom.PAGE)
        assertEquals("o relatório de limitações entrou na instalação", 1, c.container.limitations.countsByApp()[a.id])
        val antes = runBlocking { c.container.repository.observeAll().first() }.single { it.id == a.id }
        assertTrue("o app tem as datas de instalação", antes.installedAt > 0 && antes.updatedAt > 0)
        // um agendamento real (daqui a 1 h): depois de restaurar ele NÃO pode voltar ativo
        com.santiovox.quilproduction.runtime.Scheduler.put(c, a.id, "lembrete", JSONObject().put("at", System.currentTimeMillis() + 3_600_000)
            .put("notification", JSONObject().put("title", "t").put("body", "b")))
        // 4.12.0 (V5 §04 fluxo II): escolhas e histórico do Nexus voltam; a aceitação de rede e o catálogo externo, não
        c.container.nexus.store.update {
            it.setBinding(com.santiovox.quilproduction.nexus.Binding(b.id, "Backup B", "imagem.ocr", a.id, "Backup A", "hash-teste", "1.0.0", networkAccepted = true, at = 1))
            it.externalCatalog = true
        }
        c.container.nexus.store.addHistory(com.santiovox.quilproduction.nexus.HistoryEntry("h-backup", 1, b.id, "Backup B", a.id, "Backup A", "imagem.ocr", "1.0.0", true, "", 12, 3, 4))
        // para a fase 3 saber o que conferir
        File(c.cacheDir, "teste-ids.json").writeText(JSONObject().put("a", a.id).put("b", b.id).put("instalado", antes.installedAt).put("atualizado", antes.updatedAt).toString())

        file.delete()
        val r = file.outputStream().use { EcosystemBackup.export(c, it, pw.toCharArray(), EcosystemBackup.Options(includeSecrets = true)) }
        Log.i("BackupTest", "exportado: ${r.files} arquivos, ${r.bytes} bytes, fora: ${r.omitted.map { it.first }}")
        assertTrue(r.files > 10)

        // negativos: senha errada e arquivo adulterado não preparam nada
        try { file.inputStream().use { EcosystemBackup.stageRestore(c, it, "errada".toCharArray()) }; throw AssertionError("aceitou senha errada") }
        catch (e: BackupException) { assertEquals("bad_password_or_corrupted", e.code) }
        val bad = File(c.cacheDir, "adulterado.quilbackup")
        file.copyTo(bad, overwrite = true)
        java.io.RandomAccessFile(bad, "rw").use { raf -> raf.seek(bad.length() / 2); val x = raf.read(); raf.seek(bad.length() / 2); raf.write(x xor 0x55) }
        try { bad.inputStream().use { EcosystemBackup.stageRestore(c, it, pw.toCharArray()) }; throw AssertionError("aceitou arquivo adulterado") }
        catch (e: BackupException) { assertTrue(e.code, e.code == "bad_password_or_corrupted" || e.code == "corrupted") }
        bad.delete()
        // arquivo cortado (download ou cópia interrompidos): em vários pontos, nada preparado e nada aplicado
        for (fraction in listOf(0.1, 0.5, 0.97)) {
            val cut = File(c.cacheDir, "cortado.quilbackup")
            file.inputStream().use { i -> cut.outputStream().use { o -> val n = (file.length() * fraction).toLong(); val b = ByteArray(n.toInt()); var r = 0; while (r < n) { val k = i.read(b, r, (n - r).toInt()); if (k < 0) break; r += k }; o.write(b, 0, r) } }
            try { cut.inputStream().use { EcosystemBackup.stageRestore(c, it, pw.toCharArray()) }; throw AssertionError("aceitou arquivo cortado em ${(fraction * 100).toInt()}%") }
            catch (e: BackupException) { assertTrue("cortado em ${(fraction * 100).toInt()}%: ${e.code}", e.code in setOf("bad_password_or_corrupted", "corrupted")) }
            assertTrue("o arquivo cortado deixou restauração pendente", EcosystemBackup.pendingRestore(c) == null)
            cut.delete()
        }
        assertTrue("um teste negativo deixou restauração pendente", EcosystemBackup.pendingRestore(c) == null)
        // cancelamento no meio da exportação
        var n = 0
        try {
            File(c.cacheDir, "cancelado.quilbackup").outputStream().use { EcosystemBackup.export(c, it, null, EcosystemBackup.Options(), cancelled = { ++n > 3 }) }
            throw AssertionError("não cancelou")
        } catch (e: EcosystemBackup.Cancelled) { /* esperado */ }
        File(c.cacheDir, "cancelado.quilbackup").delete()
        // de propósito sem cleanUp: o estado vai para o backup e o PC faz a instalação limpa
    }

    private fun preparar() {
        runBlocking { assertTrue("a instalação deveria estar limpa", c.container.repository.observeAll().first().isEmpty()) }
        assertTrue("o PC deveria ter devolvido o arquivo", file.isFile)
        val summary = file.inputStream().use { EcosystemBackup.stageRestore(c, it, pw.toCharArray()) }
        Log.i("BackupTest", "preparado: $summary")
        assertEquals("a aceitação de rede da escolha do Nexus foi retirada na preparação", 1, summary.optInt("nexusNetworkReset"))
        assertTrue(summary.optBoolean("nexusCatalogReset"))
        assertTrue(EcosystemBackup.pendingRestore(c) != null)
    }

    private fun conferir() {
        assertTrue("a restauração não foi aplicada ao iniciar", EcosystemBackup.hasRollback(c))
        val ids = JSONObject(File(c.cacheDir, "teste-ids.json").takeIf { it.isFile }?.readText() ?: error("ids sumiram"))
        val nexus = c.container.nexus.store
        val escolha = nexus.state().binding(ids.getString("b"), "imagem.ocr")
        assertTrue("a escolha de ferramenta do Nexus voltou", escolha != null && escolha.provider == ids.getString("a"))
        assertTrue("a aceitação de rede NÃO volta concedida", !escolha!!.networkAccepted)
        assertTrue("o catálogo na .skill externa volta desligado", !nexus.state().externalCatalog)
        assertTrue("o histórico do Nexus voltou", nexus.history(consumer = ids.getString("b")).any { it.id == "h-backup" })
        val apps = runBlocking { c.container.repository.observeAll().first() }
        Log.i("BackupTest", "apps restaurados: ${apps.map { it.name }}")
        assertTrue(apps.toString(), apps.any { it.id == ids.getString("a") } && apps.any { it.id == ids.getString("b") })
        assertTrue("modo de código confiável voltou", com.santiovox.quilproduction.runtime.TrustedMode.enabled(c))
        val p = AgentStore.providers(c).single { it.name == "Servidor do teste" }
        assertTrue("chave do agente recifrada neste aparelho", AgentStore.hasKey(c, p.id))
        assertTrue(File(c.filesDir, "agent/projetos/proj/index.html").readText().contains("projeto"))
        // V5 §50: automações restauradas ficam pausadas até o usuário reativar
        assertEquals("agendamento restaurado deveria estar pausado", 1, EcosystemBackup.pausedSchedules(c))
        assertTrue("agendamento restaurado ficou ativo", com.santiovox.quilproduction.runtime.Scheduler.load(c).length() == 0)
        EcosystemBackup.discardSchedules(c)
        val a = apps.single { it.id == ids.getString("a") }
        // 4.8.0: datas, escolhas de janela e limitações voltaram com o app (nada recalculado, nada perdido)
        assertEquals("primeira instalação preservada", ids.getLong("instalado"), a.installedAt)
        assertEquals("última atualização preservada", ids.getLong("atualizado"), a.updatedAt)
        assertEquals("escolha de tela cheia preservada", com.santiovox.quilproduction.window.WindowPolicy.UserDisplay.ALWAYS, c.container.windowPrefs.display(a.id))
        assertEquals("escolha de zoom preservada", com.santiovox.quilproduction.window.WindowPolicy.UserZoom.PAGE, c.container.windowPrefs.zoom(a.id))
        val lim = c.container.limitations.list(com.santiovox.quilproduction.limitations.LimitationFilter(feature = "teste.backup.recurso", includeAppDefects = true))
        assertEquals("a limitação do app A voltou", 1, lim.size)
        assertEquals("e a ocorrência continua ligada ao app A", 1, c.container.limitations.occurrences(lim.single().id).count { it.appId == a.id })
        c.container.limitations.delete(lim.single().id)
        c.container.windowPrefs.forget(a.id)
        val s = quil.open(a)
        val r = s.obj(
            "const idb = await new Promise((ok, erro) => { const q = indexedDB.open('banco', 1); q.onsuccess = () => { " +
                "const g = q.result.transaction('s').objectStore('s').get('k'); g.onsuccess = () => ok(g.result); g.onerror = erro; }; q.onerror = erro; }); " +
                "return { local: localStorage.getItem('chave'), idb, arquivo: await Quil.fs.readText('notas.txt'), segredo: await Quil.secrets.get('token') };",
        )
        Log.i("BackupTest", "dados do app A depois da restauração: $r")
        assertEquals("valor-local", r.getString("local"))
        assertEquals("valor-idb", r.getString("idb"))
        assertEquals("valor-arquivo", r.getString("arquivo"))
        assertEquals("valor-secreto", r.getString("segredo"))
        s.close()
        apps.forEach { quil.installedIds().add(it.id) }
        quil.cleanUp()
        AgentStore.deleteProvider(c, p.id)
        EcosystemBackup.discardRollback(c)
    }
}
