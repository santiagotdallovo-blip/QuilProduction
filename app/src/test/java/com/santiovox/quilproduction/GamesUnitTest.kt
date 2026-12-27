package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.LibraryView
import com.santiovox.quilproduction.games.CompatState
import com.santiovox.quilproduction.games.DiskFolder
import com.santiovox.quilproduction.games.Game
import com.santiovox.quilproduction.games.GameFinder
import com.santiovox.quilproduction.games.GameQuery
import com.santiovox.quilproduction.games.GameSaves
import com.santiovox.quilproduction.games.Shop
import com.santiovox.quilproduction.games.Steam
import com.santiovox.quilproduction.games.Vdf
import com.santiovox.quilproduction.perf.DeviceMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GamesUnitTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun readsValveText() {
        val n = Vdf.parse("// comentário\n\"AppState\"\n{\n \"appid\" \"620\"\n \"name\" \"Portal \\\"2\\\"\"\n \"UserConfig\" { language brazilian }\n}")
        assertEquals("620", n["appstate"]!!.string("AppID")); assertEquals("Portal \"2\"", n["AppState"]!!.string("name")); assertEquals("brazilian", n["AppState"]!!["userconfig"]!!.string("language"))
        for (bad in listOf("\"a\" {", "\"a", "}", "\"a\"", "{".repeat(80))) assertTrue(bad, runCatching { Vdf.parse(bad) }.isFailure)
    }

    private fun game(id: Int, title: String, installed: Boolean = false, fav: Boolean = false, pad: Int = 0, minutes: Int = 0, hidden: Boolean = false, state: CompatState = CompatState.UNTESTED, shop: Shop = Shop.STEAM) =
        Game("steam:$id", shop, "$id", title, LibraryView.fold(title), "", "", pad, 0, "", 0, false, true, minutes, minutes.toLong(), fav, hidden, if (installed) "app$id" else null, id * 10L, id.toLong(), state)

    @Test fun findsAndSorts() {
        val all = listOf(game(1, "Ação Total", installed = true, pad = 2), game(2, "Bússola", fav = true, minutes = 9), game(3, "Corrida acao", minutes = 50, state = CompatState.PLAYABLE), game(4, "Escondido", hidden = true), game(5, "Solto", shop = Shop.LOCAL))
        fun ids(q: GameQuery) = q.apply(all).map { it.shopId.toInt() }
        assertEquals(listOf(1, 2, 3, 5), ids(GameQuery())); assertEquals("sem acento e em qualquer ordem", listOf(1, 3), ids(GameQuery("ACAO"))); assertEquals(listOf(3), ids(GameQuery("acao corrida")))
        assertEquals(listOf(1), ids(GameQuery(installed = true))); assertEquals(listOf(2), ids(GameQuery(favorites = true))); assertEquals(listOf(1), ids(GameQuery(controller = true)))
        assertEquals(listOf(4), ids(GameQuery(hidden = true))); assertEquals(listOf(5), ids(GameQuery(shop = Shop.LOCAL))); assertEquals(listOf(3), ids(GameQuery(compat = CompatState.PLAYABLE)))
        assertEquals(listOf(3, 2, 1, 5), ids(GameQuery(sort = GameQuery.Sort.PLAYED)))
    }

    private fun put(root: File, path: String, text: String = "x") = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test fun recognizesGamesInFolders() {
        val lib = tmp.newFolder("SteamLibrary")
        put(lib, "steamapps/appmanifest_620.acf", "\"AppState\" { \"appid\" \"620\" \"name\" \"Portal 2\" \"StateFlags\" \"4\" \"installdir\" \"Portal 2\" \"SizeOnDisk\" \"123\" }")
        put(lib, "steamapps/appmanifest_70.acf", "\"AppState\" { \"appid\" \"70\" \"name\" \"Half-Life\" \"StateFlags\" \"1026\" \"installdir\" \"Half-Life\" }")
        put(lib, "steamapps/appmanifest_9.acf", "\"AppState\" { \"appid\" \"9\" \"name\" \"Fuga\" \"StateFlags\" \"4\" \"installdir\" \"../../fora\" }")
        put(lib, "steamapps/common/Portal 2/portal2.exe"); put(lib, "steamapps/common/Half-Life/hl.exe")
        val s = GameFinder.find(DiskFolder(lib), "SteamLibrary").associateBy { it.shopId }
        assertEquals(Shop.STEAM, s["620"]!!.shop); assertTrue(s["620"]!!.complete); assertTrue("download pela metade", s["70"]?.complete == false); assertNull("pasta que sai da biblioteca", s["9"])
        val gog = tmp.newFolder("Jogo GOG"); put(gog, "goggame-1207658924.info", "{\"gameId\":\"1207658924\",\"name\":\"Um Jogo\",\"playTasks\":[{\"isPrimary\":true,\"type\":\"FileTask\",\"path\":\"bin\\\\jogo.exe\"}]}"); put(gog, "bin/jogo.exe")
        GameFinder.find(DiskFolder(gog), "Jogo GOG").single().let { assertEquals(Shop.GOG, it.shop); assertEquals("1207658924", it.shopId); assertEquals("bin/jogo.exe", it.main) }
        val own = tmp.newFolder("Minha Aventura"); put(own, "setup.exe"); put(own, "unins000.exe"); File(own, "aventura.exe").writeBytes(ByteArray(5000))
        GameFinder.find(DiskFolder(own), "Minha Aventura").single().let { assertEquals(Shop.LOCAL, it.shop); assertEquals("Minha Aventura", it.title) }
        assertEquals("aventura.exe", GameFinder.guessMain(DiskFolder(own).list(), "Minha Aventura"))
        assertTrue(GameFinder.find(DiskFolder(tmp.newFolder("vazia")), "vazia").isEmpty())
    }

    @Test fun namesAndAddresses() {
        assertEquals("A B C", GameSaves.folderName(" A:B/C. ").replace(Regex(" +"), " ")); assertEquals("jogo", GameSaves.folderName("???"))
        assertEquals("620", Steam.appId("https://store.steampowered.com/app/620/Portal_2/")); assertEquals("620", Steam.appId(" 620 ")); assertNull(Steam.appId("portal"))
    }

    @Test fun metersNeverInvent() {
        assertEquals(10L, DeviceMeter.stat("123 (nome com ) e espaço) S 1 1 1 0 -1 0 0 0 0 0 1 2 3 4 20 0")); assertNull(DeviceMeter.stat(null)); assertNull(DeviceMeter.stat("lixo"))
        assertEquals(4.0f, DeviceMeter.watts(-1_000_000, 4000)!!, 0.01f); assertEquals("fabricante que diz mA", 4.0f, DeviceMeter.watts(1000, 4000)!!, 0.01f)
        assertNull(DeviceMeter.watts(Int.MIN_VALUE, 4000)); assertNull(DeviceMeter.watts(0, 4000)); assertNull(DeviceMeter.watts(500_000, 0))
    }
}
