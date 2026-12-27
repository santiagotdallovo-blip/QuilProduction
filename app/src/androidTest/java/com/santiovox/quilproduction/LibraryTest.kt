package com.santiovox.quilproduction

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.data.LibraryStore
import com.santiovox.quilproduction.data.LibraryView
import com.santiovox.quilproduction.data.QuilDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** V5 M-24 no banco de verdade do Quil: pastas não tocam no app, sobrevivem à atualização e somem sem levar nada junto. */
@RunWith(AndroidJUnit4::class)
class LibraryTest {
    private val quil = QuilHarness()
    private val lib get() = quil.container.library
    private val made = ArrayList<String>()

    private fun folder(name: String, parent: String? = null) = runBlocking { lib.create(name, parent) }.also { made += it.id }
    private fun place(appId: String) = runBlocking { lib.places().first().firstOrNull { it.appId == appId } }

    @After
    fun tearDown() { runBlocking { made.forEach { lib.delete(it) } }; quil.cleanUp() }

    @Test
    fun movingAnAppKeepsItsIdentityDataAndPermissionsAndUpdatesKeepTheFolder() {
        val a = quil.install("PastaDados", listOf("notifications"))
        var s = quil.open(a)
        s.js("localStorage.setItem('k', 'guardado'); await Quil.fs.writeText('n.txt', '7'); return 1;")
        s.close()
        val f = folder("Teste ${System.nanoTime()}")
        runBlocking { lib.moveApps(listOf(a.id), f.id); lib.setFavorite(listOf(a.id), true) }
        assertEquals("o registro do app não muda ao mudar de pasta", quil.app(a.id).copy(lastOpenedAt = null, thumbAt = 0), a.copy(lastOpenedAt = null, thumbAt = 0)) // abrir o app marca a hora e guarda a miniatura
        s = quil.open(a)
        assertEquals("guardado", s.js("return localStorage.getItem('k');"))
        assertEquals("7", s.js("return await Quil.fs.readText('n.txt');").toString())
        s.close()
        val u = quil.update(quil.app(a.id), listOf("notifications"))
        assertEquals(a.id, u.id)
        assertEquals("a atualização mantém a pasta", f.id, place(a.id)?.folderId)
        assertTrue(place(a.id)!!.favorite)
    }

    @Test
    fun deletingAFolderLiftsWhatWasInsideAndRemovingTheAppForgetsItsPlace() {
        val a = quil.install("PastaSobe"); val b = quil.install("PastaSobe2")
        val top = folder("Topo ${System.nanoTime()}"); val mid = folder("Meio", top.id); val low = folder("Fundo", mid.id)
        runBlocking { lib.moveApps(listOf(a.id), mid.id); lib.moveApps(listOf(b.id), low.id); lib.delete(mid.id) }
        val folders = runBlocking { lib.folders().first() }
        assertTrue(folders.none { it.id == mid.id })
        assertEquals("a subpasta sobe", top.id, folders.first { it.id == low.id }.parentId)
        assertEquals("o app sobe", top.id, place(a.id)?.folderId)
        assertEquals("quem estava na subpasta fica nela", low.id, place(b.id)?.folderId)
        assertTrue("o app continua instalado", File(quil.container.repository.wwwDir(a.id), "index.html").isFile)
        runBlocking { quil.container.repository.remove(b.id) }
        assertNull("app removido não deixa lugar guardado", place(b.id))
    }

    @Test
    fun invalidFoldersAreRefusedWithAReason() {
        val f = folder("Única ${System.nanoTime()}"); val g = folder("Dentro", f.id)
        fun fails(block: suspend () -> Unit) = assertThrows(Exception::class.java) { runBlocking { block() } }.message.orEmpty()
        assertTrue(fails { lib.create("   ", null) }.contains("nome", true))
        assertTrue("nome repetido, sem diferenciar acento e caixa", fails { lib.create("DENTRO", f.id) }.contains("Já existe"))
        assertTrue("ciclo", fails { lib.moveFolder(f.id, g.id) }.contains("dentro dela"))
        assertTrue(fails { lib.moveFolder(f.id, f.id) }.contains("dentro dela"))
        assertTrue(fails { lib.moveApps(listOf("x"), "nao-existe") }.contains("não existe"))
        var p = g.id
        repeat(LibraryStore.MAX_DEPTH - 2) { p = folder("n$it", p).id }
        assertTrue(fails { lib.create("fundo demais", p) }.contains("níveis"))
    }

    @Test
    fun manualOrderInsideAFolderDoesNotShuffleTheOthers() {
        val inside = (1..3).map { quil.install("Ordem$it") }; val outside = quil.install("OrdemFora")
        val f = folder("Ordem ${System.nanoTime()}")
        runBlocking { lib.moveApps(inside.map { it.id }, f.id) }
        fun order() = runBlocking {
            LibraryView.contents(quil.container.repository.observeAll().first(), lib.folders().first(), lib.places().first(), f.id, "", LibraryView.Shelf.HERE, AppDates.View()).apps.map { it.id }
        }
        val before = order(); val outBefore = quil.app(outside.id).sortOrder
        val wanted = LibraryView.moved(before, before.first(), before.last())
        runBlocking { lib.reorder(wanted) }
        assertEquals(wanted, order())
        assertEquals(outBefore, quil.app(outside.id).sortOrder)
    }

    /**
     * Quem atualiza vem de qualquer versão antiga: monta cada banco pelo esquema que o Room exportou NA ÉPOCA (app/schemas), com um app dentro, e
     * abre com o Quil de hoje. O próprio Room confere tabela por tabela depois de migrar e recusa diferença.
     */
    @Test
    fun everyOldDatabaseOpensWithoutLosingApps() {
        val a = quil.install("Migrada")
        val memory = Room.inMemoryDatabaseBuilder(quil.context, QuilDatabase::class.java).build()
        val row = try {
            runBlocking { memory.appDao().insert(a) }
            memory.openHelper.readableDatabase.query("SELECT * FROM apps").use { c ->
                assertTrue(c.moveToFirst())
                android.content.ContentValues().also { android.database.DatabaseUtils.cursorRowToContentValues(c, it) }
            }
        } finally { memory.close() }
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
        for (version in 1..7) {
            val name = "migracao-$version-${System.nanoTime()}.db"
            try {
                val schema = org.json.JSONObject(assets.open("${QuilDatabase::class.java.name}/$version.json").use { it.readBytes().toString(Charsets.UTF_8) }).getJSONObject("database")
                quil.context.openOrCreateDatabase(name, 0, null).use { db ->
                    val tables = schema.getJSONArray("entities")
                    for (t in 0 until tables.length()) {
                        val e = tables.getJSONObject(t); val table = e.getString("tableName")
                        db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                        val ix = e.optJSONArray("indices") ?: org.json.JSONArray()
                        for (i in 0 until ix.length()) db.execSQL(ix.getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                    val fields = tables.getJSONObject(0).getJSONArray("fields")
                    val known = (0 until fields.length()).mapTo(HashSet()) { fields.getJSONObject(it).getString("columnName") }
                    val old = android.content.ContentValues(row); for (k in row.keySet()) if (k !in known) old.remove(k)
                    db.insertOrThrow("apps", null, old)
                    db.version = version
                }
                val again = Room.databaseBuilder(quil.context, QuilDatabase::class.java, name).addMigrations(*QuilDatabase.MIGRATIONS).build()
                try {
                    val b = runBlocking { again.appDao().get(a.id) }
                    assertEquals("versão $version: o app sumiu ou mudou", listOf(a.id, a.name, a.sha256, a.installedAt), b?.let { listOf(it.id, it.name, it.sha256, it.installedAt) })
                    if (version == 7) assertEquals(a, b)
                    assertTrue(runBlocking { again.libraryDao().folders() }.isEmpty())
                    assertTrue("ninguém entra em pasta sozinho", runBlocking { again.libraryDao().places() }.isEmpty())
                } finally { again.close() }
            } finally { quil.context.deleteDatabase(name) }
        }
    }
}
