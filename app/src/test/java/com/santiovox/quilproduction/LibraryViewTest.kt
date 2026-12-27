package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppPlace
import com.santiovox.quilproduction.data.FolderEntity
import com.santiovox.quilproduction.data.LibraryView
import com.santiovox.quilproduction.data.LibraryView.Shelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V5 M-24: o que a tela inicial mostra (pastas, busca, favoritos, recentes e ordem), sem banco. */
class LibraryViewTest {
    private fun app(id: String, name: String = id, opened: Long? = null, order: Int = 0) =
        AppEntity(id, "m.$id", name, "1", "", true, false, emptySet(), emptySet(), "s", 1, true, 1000, 1000, opened, sortOrder = order)
    private fun folder(id: String, parent: String? = null) = FolderEntity(id, parent, id, "📁", 0, 0)

    private val apps = listOf(app("a", "Relógio", 5), app("b", "Mapa"), app("c", "Ábaco", 9), app("d", "Zebra"))
    private val folders = listOf(folder("f1"), folder("f2", "f1"), folder("orfa", "sumiu"))
    private val places = listOf(AppPlace("a", "f1", true), AppPlace("b", "f2", false), AppPlace("d", "apagada", true))

    private fun see(folder: String? = null, query: String = "", shelf: Shelf = Shelf.HERE, view: AppDates.View = AppDates.View()) =
        LibraryView.contents(apps, folders, places, folder, query, shelf, view)

    @Test
    fun everyAppIsReachableEvenWithABrokenFolderReference() {
        assertEquals("app cuja pasta sumiu aparece no Início", listOf("c", "d"), see().apps.map { it.id })
        assertEquals("pasta cujo pai sumiu aparece no Início", listOf("f1", "orfa"), see().folders.map { it.id })
        assertEquals(listOf("a"), see("f1").apps.map { it.id }); assertEquals(listOf("f2"), see("f1").folders.map { it.id })
        val all = (listOf(null) + folders.map { it.id }).flatMap { see(it).apps }.map { it.id }
        assertEquals("cada app em exatamente um lugar", apps.map { it.id }.sorted(), all.sorted())
    }

    @Test
    fun searchIgnoresAccentsAndFoldersAndShelvesFilter() {
        assertEquals(listOf("a"), see(query = "relogio").apps.map { it.id })
        assertEquals(listOf("c"), see("f2", "ABACO").apps.map { it.id })
        assertEquals(emptyList<String>(), see(query = "relogio mapa").apps.map { it.id })
        assertEquals(listOf("f2"), see(query = "F2").folders.map { it.id })
        assertEquals(listOf("a", "d"), see(shelf = Shelf.FAVORITES).apps.map { it.id })
        assertEquals("mais recente primeiro; nunca aberto fica fora", listOf("c", "a"), see(shelf = Shelf.RECENT).apps.map { it.id })
        assertEquals(4, see(shelf = Shelf.ALL).apps.size)
    }

    @Test
    fun sortsByNameAndLastUse() {
        val az = see(shelf = Shelf.ALL, view = AppDates.View(AppDates.SortBy.NAME, descending = false)).apps.map { it.name }
        assertEquals("acento não vai para o fim", listOf("Ábaco", "Mapa", "Relógio", "Zebra"), az)
        assertEquals(az.reversed(), see(shelf = Shelf.ALL, view = AppDates.View(AppDates.SortBy.NAME, descending = true)).apps.map { it.name })
        assertEquals("nunca usado no fim nos dois sentidos", listOf("a", "c", "b", "d"), see(shelf = Shelf.ALL, view = AppDates.View(AppDates.SortBy.OPENED, descending = false)).apps.map { it.id })
    }

    @Test
    fun pathsAndCountsSurviveACycle() {
        assertEquals(listOf("f1", "f2"), LibraryView.path(folders, "f2").map { it.id })
        val loop = listOf(folder("x", "y"), folder("y", "x"))
        assertTrue(LibraryView.path(loop, "x").size <= 2)
        assertTrue(LibraryView.height(loop, "x") in 1..3)
        assertEquals(2, LibraryView.countInside("f1", folders, places.associateBy { it.appId }, apps))
        assertEquals(0, LibraryView.countInside("x", loop, emptyMap(), apps))
    }

    @Test
    fun movingRewritesOnlyTheSlotsTheCardsAlreadyHad() {
        assertEquals(listOf("b", "c", "a"), LibraryView.moved(listOf("a", "b", "c"), "a", "c"))
        assertEquals(listOf("c", "a", "b"), LibraryView.moved(listOf("a", "b", "c"), "c", "a"))
        assertEquals(listOf("a"), LibraryView.moved(listOf("a"), "a", "sumiu"))
        val r = LibraryView.redistribute(listOf("b" to 7, "a" to -3, "c" to 2))
        assertEquals(listOf("b" to -3, "a" to 2, "c" to 7), r)
        assertEquals("empates viram ordem determinada", listOf("a" to 0, "b" to 1, "c" to 2), LibraryView.redistribute(listOf("a" to 0, "b" to 0, "c" to 0)))
    }
}
