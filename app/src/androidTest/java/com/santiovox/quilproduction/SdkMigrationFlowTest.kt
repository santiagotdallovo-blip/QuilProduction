package com.santiovox.quilproduction

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppDao
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.data.QuilDatabase
import com.santiovox.quilproduction.manifest.SdkCatalog
import com.santiovox.quilproduction.manifest.SdkInventory
import com.santiovox.quilproduction.manifest.SdkMigration
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * V5 M-21 no aparelho: um HTML antigo (manifesto com minQuil baixo) e um pacote .quil sem minQuil são inventariados, migrados pelo
 * caminho normal de atualização e voltam à versão anterior com os dados. O id, os dados e as permissões concedidas não mudam.
 */
@RunWith(AndroidJUnit4::class)
class SdkMigrationFlowTest {
    private val quil = QuilHarness()
    private val ctx = quil.context
    private val token = UUID.randomUUID().toString().replace("-", "").take(8)
    private lateinit var db: QuilDatabase
    private lateinit var dao: AppDao
    private lateinit var repo: AppRepository
    private val ids = mutableListOf<String>()
    private val files = mutableListOf<File>()
    private val catalog by lazy { SdkCatalog.load(ctx) }
    /** Uma função do SDK que só existe desde a 3.5.0 (o catálogo real decide, nada digitado à mão). */
    private val fn35 by lazy { catalog.since.entries.first { it.value == "3.5.0" && it.key in catalog.functions }.key }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, QuilDatabase::class.java).build()
        dao = db.appDao()
        repo = AppRepository(ctx, dao)
    }

    @After
    fun tearDown() {
        ids.forEach { File(ctx.filesDir, "apps/$it").wipe() }
        db.close()
        files.forEach { it.wipe() }
        quil.cleanUp()
    }

    private fun manifest(minQuil: String?) = buildString {
        append("""{"id":"com.quil.teste.sdk$token","name":"Sdk","version":"1.0.0","permissions":["storage.files"]""")
        if (minQuil != null) append(""","minQuil":"$minQuil"""")
        append("}")
    }

    private fun html(minQuil: String?) =
        "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>Sdk</title>\n<script type=\"quil+json\">\n${manifest(minQuil)}\n</script></head>" +
            "<body><main>olá ✓</main><script>/* Quil.naoUsado.x() */ Quil.$fn35({});</script></body></html>"

    private fun installHtml(text: String, mode: InstallMode = InstallMode.New, target: AppRepository = repo): AppEntity = runBlocking {
        val staged = quil.container.stager.stageText(text)
        target.install(staged.request, mode, setOf("storage.files")).also { if (mode is InstallMode.New) ids.add(it.id) }
    }

    private fun seedData(app: AppEntity) {
        File(repo.dataDir(app.id), "prefs.json").also { it.parentFile!!.mkdirs() }.writeText("""{"tema":"escuro","n":42}""")
        File(repo.dbDir(app.id), "dados.db").also { it.parentFile!!.mkdirs() }.writeBytes(ByteArray(2048) { (it % 251).toByte() })
    }

    private fun assertDataIntact(app: AppEntity) {
        assertEquals("""{"tema":"escuro","n":42}""", File(repo.dataDir(app.id), "prefs.json").readText())
        assertEquals(2048, File(repo.dbDir(app.id), "dados.db").length())
    }

    private fun inspect(app: AppEntity) = SdkInventory.inspect(ctx, repo.wwwDir(app.id), app.entry, app.isBundle)

    private fun migrate(app: AppEntity, to: String, target: AppRepository = repo) =
        runBlocking { SdkMigration.applyMinQuil(ctx, target, quil.container.stager, app.id, to) }

    @Test
    fun oldHtmlIsInventoriedMigratedAndRestoredKeepingIdDataAndPermissions() {
        val before = html("3.0.0")
        val app = installHtml(before)
        seedData(app)
        assertTrue("o app instalado tem a permissão concedida", "storage.files" in app.grantedPermissions)

        val r = inspect(app)
        assertEquals("3.0.0", r.declaredMinQuil)
        assertEquals("3.5.0", r.inferredMinQuil)
        assertTrue(r.used.single().name == fn35)   // o comentário com Quil.naoUsado.x() não conta
        assertTrue(r.hasErrors)
        val change = r.changes.single()
        assertEquals("3.5.0", change.to)

        val migrated = migrate(app, change.to)
        assertEquals("o id não muda", app.id, migrated.id)
        assertEquals(app.manifestId, migrated.manifestId)
        assertEquals("a primeira instalação não muda", app.installedAt, migrated.installedAt)
        assertEquals("as permissões concedidas ficam", app.grantedPermissions, migrated.grantedPermissions)
        assertDataIntact(migrated)
        val after = File(repo.wwwDir(app.id), "index.html").readText()
        assertEquals("só o minQuil mudou, o resto é igual byte a byte", before.replace("\"minQuil\":\"3.0.0\"", "\"minQuil\": \"3.5.0\""), after)
        assertFalse("depois da migração não há erro", inspect(migrated).hasErrors)

        // volta: a versão anterior (código e dados) foi guardada antes
        val saved = runBlocking { repo.versions.list(app.id) }
        assertTrue("a cópia anterior foi guardada com os dados: $saved", saved.isNotEmpty() && saved.first().hasData)
        File(repo.dataDir(app.id), "prefs.json").writeText("""{"tema":"claro"}""") // o app mexeu nos dados depois da migração
        runBlocking { repo.versions.restore(app.id, saved.first().id, withData = true) }
        assertEquals(before, File(repo.wwwDir(app.id), "index.html").readText())
        assertDataIntact(app)
        assertEquals("3.0.0", inspect(runBlocking { repo.get(app.id)!! }).declaredMinQuil)
    }

    @Test
    fun bundleWithoutMinQuilGetsItInQuilJsonAndEveryOtherFileStaysIdentical() {
        val zip = File(ctx.externalCacheDir!!, "sdk-$token.quil").also { files.add(it) }
        val quilJson = """{"id":"com.quil.teste.sdk$token","name":"Pacote","version":"4.7.0","permissions":["storage.files"]}"""
        val app1 = "Quil.$fn35({});\nconst ok = 1;\n"
        ZipOutputStream(zip.outputStream()).use { z ->
            fun put(n: String, t: String) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
            put("quil.json", quilJson)
            put("index.html", "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>P</title></head><body><script src=\"app.js\"></script></body></html>")
            put("app.js", app1)
            put("lib/dado.txt", "conteúdo ✓")
        }
        val app = runBlocking { repo.install(quil.container.stager.stageUri(Uri.fromFile(zip)).request, InstallMode.New, setOf("storage.files")) }.also { ids.add(it.id) }
        assertTrue(app.isBundle)
        seedData(app)
        val r = inspect(app)
        assertEquals("", r.declaredMinQuil)
        assertEquals("3.5.0", r.inferredMinQuil)
        assertEquals("min_quil_too_low", r.findings.first { it.code == "min_quil_too_low" }.code)

        val migrated = migrate(app, r.changes.single().to)
        assertEquals(app.id, migrated.id)
        assertEquals(app.grantedPermissions, migrated.grantedPermissions)
        assertDataIntact(migrated)
        val www = repo.wwwDir(app.id)
        assertEquals("""{"minQuil": "3.5.0", "id":"com.quil.teste.sdk$token","name":"Pacote","version":"4.7.0","permissions":["storage.files"]}""", File(www, "quil.json").readText())
        assertEquals(app1, File(www, "app.js").readText())
        assertEquals("conteúdo ✓", File(www, "lib/dado.txt").readText())
        assertFalse(inspect(migrated).hasErrors)
        // e volta
        val saved = runBlocking { repo.versions.list(app.id) }
        runBlocking { repo.versions.restore(app.id, saved.first().id, withData = true) }
        assertEquals(quilJson, File(www, "quil.json").readText())
    }

    @Test
    fun failedMigrationLeavesCodeDataVersionsAndRecordUntouched() {
        val app = installHtml(html("3.0.0"))
        seedData(app)
        val codeBefore = File(repo.wwwDir(app.id), "index.html").readText()
        val recordBefore = runBlocking { dao.get(app.id)!! }
        val versionsBefore = runBlocking { repo.versions.list(app.id) }.map { it.id }

        val failing = AppRepository(ctx, object : AppDao by dao {
            override suspend fun update(app: AppEntity) { throw IOException("falha injetada na gravação") }
        })
        try { migrate(app, "3.5.0", failing); fail("deveria falhar") } catch (e: IOException) { assertTrue(e.message, e.message!!.contains("falha injetada")) }

        assertEquals(codeBefore, File(repo.wwwDir(app.id), "index.html").readText())
        assertDataIntact(app)
        assertEquals(recordBefore, runBlocking { dao.get(app.id)!! })
        assertEquals("o histórico de versões fica como estava", versionsBefore, runBlocking { repo.versions.list(app.id) }.map { it.id })
        assertTrue("o app continua inventariável com o minQuil antigo", inspect(app).declaredMinQuil == "3.0.0")
    }

    @Test
    fun signedAppsAndAppsWithoutManifestAreRefusedWithoutAnyChange() {
        val plain = "<!doctype html><html><head><meta charset=\"utf-8\"><title>x</title></head><body><script>Quil.$fn35()</script></body></html>"
        val app = installHtml(plain)
        try { migrate(app, "3.5.0"); fail() } catch (e: SdkMigration.MigrationException) { assertEquals("no_manifest", e.code) }
        assertEquals(plain, File(repo.wwwDir(app.id), "index.html").readText())
        assertTrue("sem manifesto não há mudança proposta", inspect(app).changes.isEmpty())

        val withManifest = installHtml(html("3.0.0").replace("sdk$token", "sdk$token.b"))
        runBlocking { dao.update(dao.get(withManifest.id)!!.copy(signer = "ab:cd")) }
        val codeBefore = File(repo.wwwDir(withManifest.id), "index.html").readText()
        try { migrate(withManifest, "3.5.0"); fail() } catch (e: SdkMigration.MigrationException) { assertEquals("signed", e.code) }
        assertEquals(codeBefore, File(repo.wwwDir(withManifest.id), "index.html").readText())
        assertEquals("nem uma cópia de versão foi criada", 0, runBlocking { repo.versions.list(withManifest.id) }.size)
    }
}
