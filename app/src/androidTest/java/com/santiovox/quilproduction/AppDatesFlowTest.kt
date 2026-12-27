package com.santiovox.quilproduction

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppDao
import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.data.QuilDatabase
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * V5 item 11 de ponta a ponta, no aparelho: importar, atualizar, falhar, voltar a uma versão, trocar o fuso e migrar o banco
 * de um Quil antigo. As datas são três coisas diferentes (criação declarada, primeira instalação, última atualização) e a
 * primeira NUNCA é inventada.
 */
@RunWith(AndroidJUnit4::class)
class AppDatesFlowTest {
    private val quil = QuilHarness()
    private val ctx = quil.context
    private val token = UUID.randomUUID().toString().replace("-", "").take(8)
    private lateinit var db: QuilDatabase
    private lateinit var dao: AppDao
    private lateinit var repo: AppRepository
    private val zoneBefore: TimeZone = TimeZone.getDefault()
    private val files = mutableListOf<File>()
    private val ids = mutableListOf<String>()

    @Before
    fun setUp() {
        // banco só de memória: o teste mexe nas regras do repositório sem tocar a lista de apps do aparelho
        db = Room.inMemoryDatabaseBuilder(ctx, QuilDatabase::class.java).build()
        dao = db.appDao()
        repo = AppRepository(ctx, dao)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(zoneBefore)
        ids.forEach { File(ctx.filesDir, "apps/$it").wipe() }
        db.close()
        files.forEach { it.wipe() }
        ctx.deleteDatabase("migracao-$token.db")
        quil.cleanUp()
    }

    /** PNG real (o importador decodifica o ícone), em base64. */
    private fun iconBase64(color: Int): String {
        val bmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    private fun page(version: String, created: String? = null, body: String = "v$version", icon: Int? = null): String {
        val m = JSONObject().put("id", "com.quil.teste.datas$token").put("name", "Datas").put("version", version)
        if (created != null) m.put("created", created)
        if (icon != null) m.put("icon", "data:image/png;base64," + iconBase64(icon))
        return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>Datas</title><script type=\"quil+json\">$m</script></head><body><h1>$body</h1></body></html>"
    }

    private fun install(html: String, target: AppRepository = repo, mode: InstallMode = InstallMode.New): AppEntity = runBlocking {
        val staged = quil.container.stager.stageText(html)
        target.install(staged.request, mode, emptySet()).also { if (mode is InstallMode.New) ids.add(it.id) }
    }

    private fun update(app: AppEntity, html: String, target: AppRepository = repo) = install(html, target, InstallMode.Update(app.id))

    private fun wwwText(app: AppEntity) = File(ctx.filesDir, "apps/${app.id}/www/index.html").readText()

    @Test
    fun importRecordsThreeDifferentDatesAndNeverInventsTheCreation() {
        val t0 = System.currentTimeMillis()
        val a = install(page("1.0.0", created = "2026-03-01T12:00:00Z"))
        val t1 = System.currentTimeMillis()
        assertEquals(Instant.parse("2026-03-01T12:00:00Z").toEpochMilli(), a.declaredCreatedAt)
        assertTrue("instalada agora, não na data declarada: ${a.installedAt}", a.installedAt in t0..t1)
        assertEquals("sem atualização ainda", a.installedAt, a.updatedAt)

        // sem declaração: desconhecida (0), nunca "agora" nem a data do arquivo
        val b = install(page("1.0.0").replace("datas$token", "datas$token.b"))
        assertEquals(AppDates.UNKNOWN, b.declaredCreatedAt)
        assertEquals(AppDates.UNKNOWN, dao.let { d -> runBlocking { d.get(b.id)!!.declaredCreatedAt } })

        // declaração inválida (sem fuso): o app é instalado e a criação fica desconhecida
        val c = install(page("1.0.0", created = "2026-03-01").replace("datas$token", "datas$token.c"))
        assertEquals(AppDates.UNKNOWN, c.declaredCreatedAt)
    }

    @Test
    fun zipEntryDatesDoNotProveAuthorshipOrInstallation() {
        val dir = ctx.externalCacheDir!!
        val zip = File(dir, "datas-$token.quil").also { files.add(it) }
        val old = Instant.parse("2001-01-01T00:00:00Z").toEpochMilli()
        ZipOutputStream(zip.outputStream()).use { z ->
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name).also { it.time = old; it.creationTime = java.nio.file.attribute.FileTime.fromMillis(old); it.lastModifiedTime = java.nio.file.attribute.FileTime.fromMillis(old) })
                z.write(text.toByteArray()); z.closeEntry()
            }
            put("quil.json", JSONObject().put("id", "com.quil.teste.zip$token").put("name", "Zip").put("version", "1.0.0").toString())
            put("index.html", "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>Zip</title></head><body><main>zip</main></body></html>")
        }
        val t0 = System.currentTimeMillis()
        val staged = runBlocking { quil.container.stager.stageUri(Uri.fromFile(zip)) }
        val app = runBlocking { repo.install(staged.request, InstallMode.New, emptySet()) }.also { ids.add(it.id) }
        assertEquals("a data das entradas do zip (2001) não vira criação", AppDates.UNKNOWN, app.declaredCreatedAt)
        assertTrue("a instalação é de agora, não de 2001", app.installedAt >= t0)
    }

    @Test
    fun updateKeepsTheFirstInstallAndMovesTheLastUpdate() {
        val a = install(page("1.0.0", created = "2026-03-01T12:00:00Z"))
        Thread.sleep(30)
        val u = update(a, page("2.0.0"))
        assertEquals("2.0.0", u.version)
        assertEquals("a primeira instalação não muda", a.installedAt, u.installedAt)
        assertTrue("a última atualização andou: ${a.updatedAt} -> ${u.updatedAt}", u.updatedAt > a.updatedAt)
        assertEquals("sem nova declaração, fica a que existia", a.declaredCreatedAt, u.declaredCreatedAt)

        Thread.sleep(30)
        val v = update(u, page("3.0.0", created = "2026-03-02T08:30:00-03:00"))
        assertEquals("a declaração nova vale", Instant.parse("2026-03-02T11:30:00Z").toEpochMilli(), v.declaredCreatedAt)
        assertEquals(a.installedAt, v.installedAt)
        assertTrue(v.updatedAt > u.updatedAt)
        // o que está no banco é o mesmo que a função devolveu
        assertEquals(v, runBlocking { dao.get(a.id) })
    }

    @Test
    fun failedUpdateChangesNoDateNoVersionNoFileAndNoIcon() {
        val a = install(page("1.0.0", created = "2026-03-01T12:00:00Z", body = "original", icon = android.graphics.Color.RED))
        Thread.sleep(30)
        val ok = update(a, page("2.0.0", body = "segunda", icon = android.graphics.Color.BLUE))
        val before = runBlocking { dao.get(a.id)!! }
        assertEquals(ok, before)
        assertTrue(before.hasIcon)
        val htmlBefore = wwwText(before)
        val iconBefore = repo.iconFile(a.id).readBytes()
        val versionsBefore = runBlocking { repo.versions.list(a.id) }.map { it.id }

        // o banco recusa a gravação NO FIM da atualização, depois de os arquivos já terem sido trocados
        val failing = AppRepository(ctx, object : AppDao by dao {
            override suspend fun update(app: AppEntity) { throw IOException("falha injetada na gravação") }
        })
        Thread.sleep(30)
        repeat(7) { i ->
            try {
                // a versão quebrada traz outro ícone (verde) e nenhum para o caso ímpar: nada disso pode ficar
                update(before, page("9.$i.0", created = "2026-04-01T00:00:00Z", body = "quebrada$i", icon = if (i % 2 == 0) android.graphics.Color.GREEN else null), failing)
                fail("a atualização deveria falhar")
            } catch (e: IOException) {
                assertTrue(e.message, e.message!!.contains("falha injetada"))
            }
        }
        val after = runBlocking { dao.get(a.id)!! }
        assertEquals("nenhum campo muda: datas, versão, hash, criação declarada", before, after)
        assertEquals("os arquivos voltam ao que eram", htmlBefore, wwwText(after))
        assertTrue("o ícone volta ao que era", iconBefore.contentEquals(repo.iconFile(a.id).readBytes()))
        assertFalse("sem sobra de www.old", File(ctx.filesDir, "apps/${a.id}/www.old").exists())
        assertFalse("sem sobra de www.new", File(ctx.filesDir, "apps/${a.id}/www.new").exists())
        // 7 tentativas falhas não gastam o histórico (antes elas empurravam as versões antigas para fora)
        assertEquals(versionsBefore, runBlocking { repo.versions.list(a.id) }.map { it.id })
    }

    @Test
    fun failedUpdateOfABundleRestoresItsFilesToo() {
        fun bundle(version: String, body: String): File {
            val zip = File(ctx.externalCacheDir!!, "bundle-$token-$version.quil").also { files.add(it) }
            ZipOutputStream(zip.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("quil.json")); z.write(JSONObject().put("id", "com.quil.teste.pacote$token").put("name", "Pacote").put("version", version).put("created", "2026-03-01T12:00:00Z").toString().toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("index.html")); z.write("<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>P</title></head><body><main>$body</main></body></html>".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("dados/extra-$version.txt")); z.write(body.toByteArray()); z.closeEntry()
            }
            return zip
        }
        val a = runBlocking { repo.install(quil.container.stager.stageUri(Uri.fromFile(bundle("1.0.0", "bom"))).request, InstallMode.New, emptySet()) }.also { ids.add(it.id) }
        val failing = AppRepository(ctx, object : AppDao by dao {
            override suspend fun update(app: AppEntity) { throw IOException("falha injetada na gravação") }
        })
        try {
            runBlocking { failing.install(quil.container.stager.stageUri(Uri.fromFile(bundle("2.0.0", "ruim"))).request, InstallMode.Update(a.id), emptySet()) }
            fail("a atualização deveria falhar")
        } catch (e: IOException) { /* esperado */ }
        val after = runBlocking { dao.get(a.id)!! }
        assertEquals(a, after)
        assertTrue(wwwText(after).contains("bom"))
        assertTrue("o arquivo do pacote antigo está de volta", File(ctx.filesDir, "apps/${a.id}/www/dados/extra-1.0.0.txt").isFile)
        assertFalse("e o do pacote quebrado não ficou", File(ctx.filesDir, "apps/${a.id}/www/dados/extra-2.0.0.txt").exists())
    }

    @Test
    fun returningToASavedVersionKeepsInstallAndRefreshesTheLastUpdate() {
        val a = install(page("1.0.0", created = "2026-03-01T12:00:00Z", body = "um"))
        Thread.sleep(30)
        val u = update(a, page("2.0.0", body = "dois"))
        val saved = runBlocking { repo.versions.list(a.id) }
        assertEquals(1, saved.size)
        assertEquals("1.0.0", saved[0].version)
        Thread.sleep(30)
        runBlocking { repo.versions.restore(a.id, saved[0].id, withData = false) }
        val r = runBlocking { dao.get(a.id)!! }
        assertEquals("1.0.0", r.version)
        assertTrue(wwwText(r).contains("<h1>um</h1>"))
        assertEquals("o app é o mesmo: a primeira instalação fica", a.installedAt, r.installedAt)
        assertTrue("voltar de versão é uma mudança aplicada: ${u.updatedAt} -> ${r.updatedAt}", r.updatedAt > u.updatedAt)
        assertEquals(a.declaredCreatedAt, r.declaredCreatedAt)
    }

    @Test
    fun changingTheTimeZoneChangesTheTextNeverTheStoredValue() {
        val a = install(page("1.0.0", created = "2026-03-01T12:00:00Z"))
        val stored = runBlocking { dao.get(a.id)!! }
        TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
        val sp = AppDates.lines(stored, ZoneId.systemDefault(), Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        val tokyo = AppDates.lines(stored, ZoneId.systemDefault(), Locale.US)
        assertEquals("Asia/Tokyo", ZoneId.systemDefault().id)
        assertNotEquals("o texto acompanha o fuso", sp[0].value, tokyo[0].value)
        assertNotEquals(sp[1].value, tokyo[1].value)
        assertTrue(sp[3].value, sp[3].value.contains("America/Sao_Paulo"))
        assertTrue(tokyo[3].value, tokyo[3].value.contains("Asia/Tokyo"))
        // 12:00 UTC = 09:00 em São Paulo = 21:00 em Tóquio
        assertTrue(sp[0].value, sp[0].value.contains("9:00:00") && sp[0].value.contains("AM"))
        assertTrue(tokyo[0].value, tokyo[0].value.contains("9:00:00") && tokyo[0].value.contains("PM"))
        // o valor guardado é o mesmo instante nos dois fusos
        assertEquals(Instant.parse("2026-03-01T12:00:00Z").toEpochMilli(), runBlocking { dao.get(a.id)!!.declaredCreatedAt })
        assertEquals(stored.installedAt, runBlocking { dao.get(a.id)!!.installedAt })
    }

    @Test
    fun appsOfAnOlderQuilKeepAnUnknownCreationAfterTheMigration() {
        // banco criado do jeito da versão 5 (antes da coluna nova), com um app dentro
        val name = "migracao-$token.db"
        val path = ctx.getDatabasePath(name).also { it.parentFile?.mkdirs() }
        val raw = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null)
        raw.execSQL(
            "CREATE TABLE IF NOT EXISTS `apps` (`id` TEXT NOT NULL, `manifestId` TEXT NOT NULL, `name` TEXT NOT NULL, `version` TEXT NOT NULL, `description` TEXT NOT NULL, " +
                "`hasManifest` INTEGER NOT NULL, `hasIcon` INTEGER NOT NULL, `declaredPermissions` TEXT NOT NULL, `grantedPermissions` TEXT NOT NULL, `sha256` TEXT NOT NULL, " +
                "`sizeBytes` INTEGER NOT NULL, `utf8` INTEGER NOT NULL, `installedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `lastOpenedAt` INTEGER, " +
                "`tileSize` INTEGER NOT NULL DEFAULT 0, `sortOrder` INTEGER NOT NULL DEFAULT 0, `thumbAt` INTEGER NOT NULL DEFAULT 0, `deniedPermissions` TEXT NOT NULL DEFAULT '', " +
                "`kind` INTEGER NOT NULL DEFAULT 0, `entry` TEXT NOT NULL DEFAULT 'index.html', `signer` TEXT NOT NULL DEFAULT '', `developer` TEXT NOT NULL DEFAULT '', " +
                "`runtimes` TEXT NOT NULL DEFAULT '', `dependencies` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))",
        )
        raw.execSQL("CREATE INDEX IF NOT EXISTS `index_apps_manifestId` ON `apps` (`manifestId`)")
        raw.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        raw.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'f5a28b0f0eaa2a5abbb6d18aeb1e698d')")
        raw.execSQL(
            "INSERT INTO apps (id, manifestId, name, version, description, hasManifest, hasIcon, declaredPermissions, grantedPermissions, sha256, sizeBytes, utf8, installedAt, updatedAt) " +
                "VALUES ('velho', 'com.exemplo.velho', 'Velho', '1.0.0', '', 1, 0, '', '', 'abc', 10, 1, 1700000000000, 1700000500000)",
        )
        raw.version = 5
        raw.close()
        val old = Room.databaseBuilder(ctx, QuilDatabase::class.java, name)
            .addMigrations(*QuilDatabase.MIGRATIONS)
            .allowMainThreadQueries().build()
        try {
            val a = old.appDao().let { runBlocking { it.get("velho")!! } }
            assertEquals("a criação original não foi guardada e não é reconstruída", AppDates.UNKNOWN, a.declaredCreatedAt)
            assertEquals("o que já existia fica como estava", 1700000000000L, a.installedAt)
            assertEquals(1700000500000L, a.updatedAt)
            assertEquals("Velho", a.name)
            // 6 -> 7 (itens 15 e 22): um app antigo nunca declarou tela cheia nem zoom e continua exatamente como era
            assertEquals("", a.declaredDisplay)
            assertEquals("", a.declaredZoom)
            assertNull(AppDates.format(a.declaredCreatedAt, ZoneId.of("UTC"), Locale.US))
        } finally {
            old.close()
        }
    }

    @Test
    fun theAppSeesTheDatesInUtcThroughTheSdk() {
        val html = page("1.0.0", created = "2026-03-01T12:00:00Z")
        val app = quil.installHtml(html, emptySet())
        val s = quil.open(app)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        val r = s.jsConfirming("datas", "const i = await Quil.app.info(); return i.dates;", timeoutMs = 60_000L)
        assertEquals("2026-03-01T12:00:00Z", r.getString("createdDeclared"))
        assertEquals(Instant.ofEpochMilli(app.installedAt).toString(), r.getString("installedAt"))
        assertTrue("nunca atualizado: ${r}", r.isNull("lastUpdateAt"))
        assertTrue("sempre em UTC (Z), em qualquer fuso do aparelho", r.getString("installedAt").endsWith("Z"))
    }
}
