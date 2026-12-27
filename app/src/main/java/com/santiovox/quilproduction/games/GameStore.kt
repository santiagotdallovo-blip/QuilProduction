package com.santiovox.quilproduction.games

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.LibraryView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class Shop(val id: String, val label: String) {
    STEAM("steam", "Steam"), GOG("gog", "GOG"), EPIC("epic", "Epic Games"), LOCAL("local", "Arquivos meus");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: LOCAL }
}

/**
 * O que se sabe, por prova, de um jogo NESTE aparelho (AD-16). Cada estado é um fato diferente: estar na loja não é estar instalado, abrir não é
 * ser jogável. [byPerson]: só a pessoa pode afirmar; o Quil sozinho registra no máximo "iniciou".
 */
enum class CompatState(val id: String, val label: String, val rank: Int, val byPerson: Boolean) {
    UNTESTED("nao-testado", "Não testado", 0, false),
    IDENTIFIED("identificado", "Identificado", 1, false),
    INSTALLED("instalado", "Instalado", 2, false),
    STARTED("iniciou", "Iniciou", 3, false),
    MENU("menu", "Chegou ao menu", 4, true),
    PLAYABLE("jogavel", "Jogável", 5, true),
    VALIDATED("validado", "Validado", 6, true),
    REMOTE("remoto", "Só por transmissão", 1, true),
    BROKEN("incompativel", "Não funciona", 1, true);

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: UNTESTED }
}

/** Uma linha da biblioteca, na visão da conta ativa. Leve de propósito: a tela carrega todas de uma vez. */
data class Game(
    val id: String, val shop: Shop, val shopId: String, val title: String, val fold: String,
    val cover: String, val hero: String, val controller: Int, val deck: Int, val platforms: String, val infoAt: Long, val gone: Boolean,
    val owned: Boolean, val minutes: Int, val lastPlayed: Long,
    val favorite: Boolean, val hidden: Boolean, val appId: String?, val bytes: Long, val addedAt: Long, val compat: CompatState,
) {
    val installed get() = appId != null
}

/** Uma prova: o que aconteceu, com que aparelho e com que motor. */
data class CompatRecord(
    val id: Long, val gameId: String, val appId: String?, val state: CompatState, val engine: String, val setup: JSONObject, val device: JSONObject,
    val seconds: Long, val failure: String, val at: Long, val byPerson: Boolean,
)

class GameQuery(
    val text: String = "", val shop: Shop? = null, val installed: Boolean? = null, val favorites: Boolean = false, val controller: Boolean = false,
    val compat: CompatState? = null, val hidden: Boolean = false, val sort: Sort = Sort.TITLE,
) {
    enum class Sort(val label: String) { TITLE("Nome"), RECENT("Última partida"), PLAYED("Mais jogados"), SIZE("Espaço"), ADDED("Novidades") }

    fun apply(all: List<Game>): List<Game> {
        val words = LibraryView.fold(text).split(' ').filter { it.isNotEmpty() }
        val out = all.filter { g ->
            g.hidden == hidden && (shop == null || g.shop == shop) && (installed == null || g.installed == installed) && (!favorites || g.favorite) &&
                (!controller || g.controller > 0) && (compat == null || g.compat == compat) && words.all { it in g.fold }
        }
        return when (sort) {
            Sort.TITLE -> out // já vem por nome
            Sort.RECENT -> out.sortedByDescending { it.lastPlayed }
            Sort.PLAYED -> out.sortedByDescending { it.minutes }
            Sort.SIZE -> out.sortedByDescending { it.bytes }
            Sort.ADDED -> out.sortedByDescending { it.addedAt }
        }
    }
}

/**
 * Biblioteca de jogos e programas: banco próprio (`jogos.db`), separado do banco dos apps, para que uma sincronização de milhares de linhas não
 * trave a tela inicial. O que é da loja (`games`), de cada conta (`owned`) e da pessoa (`place`) fica em tabelas diferentes: trocar de conta
 * não mistura catálogos, e sincronizar nunca apaga favorito, instalação ou prova de compatibilidade.
 */
class GameStore(private val context: Context, name: String? = "jogos.db") {
    private val helper = object : SQLiteOpenHelper(context, name, null, 1) {
        override fun onConfigure(db: SQLiteDatabase) { if (name != null) db.enableWriteAheadLogging() }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE games (id TEXT PRIMARY KEY, shop TEXT NOT NULL, shop_id TEXT NOT NULL, title TEXT NOT NULL, fold TEXT NOT NULL, cover TEXT NOT NULL DEFAULT '', hero TEXT NOT NULL DEFAULT '', controller INTEGER NOT NULL DEFAULT -1, deck INTEGER NOT NULL DEFAULT 0, platforms TEXT NOT NULL DEFAULT '', info_at INTEGER NOT NULL DEFAULT 0, gone INTEGER NOT NULL DEFAULT 0, added_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE owned (account TEXT NOT NULL, game_id TEXT NOT NULL, minutes INTEGER NOT NULL DEFAULT 0, last_played INTEGER NOT NULL DEFAULT 0, visible INTEGER NOT NULL DEFAULT 1, PRIMARY KEY (account, game_id))")
            db.execSQL("CREATE TABLE place (game_id TEXT PRIMARY KEY, favorite INTEGER NOT NULL DEFAULT 0, hidden INTEGER NOT NULL DEFAULT 0, kept INTEGER NOT NULL DEFAULT 0, app_id TEXT, bytes INTEGER NOT NULL DEFAULT 0, minutes INTEGER NOT NULL DEFAULT 0, last_played INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE compat (id INTEGER PRIMARY KEY AUTOINCREMENT, game_id TEXT NOT NULL, app_id TEXT, state TEXT NOT NULL, engine TEXT NOT NULL, setup TEXT NOT NULL, device TEXT NOT NULL, seconds INTEGER NOT NULL, failure TEXT NOT NULL, at INTEGER NOT NULL, by_person INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX compat_game ON compat (game_id, at)")
            db.execSQL("CREATE INDEX place_app ON place (app_id)")
        }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}
    }
    private val db get() = helper.writableDatabase
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes
    private fun changed() { changes.value++ }
    private suspend fun <T> write(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        val d = db; d.beginTransactionNonExclusive()
        try { block(d).also { d.setTransactionSuccessful() } } finally { d.endTransaction() }
    }.also { changed() }
    private fun Cursor.text(i: Int) = getString(i) ?: ""
    fun close() = helper.close()

    // ------------------------------------------------------------------------------------------------ leitura
    /** Tudo o que [account] pode ver: os jogos dela e o que está neste aparelho. Ordenado por nome. */
    suspend fun all(account: String?): List<Game> = withContext(Dispatchers.IO) {
        val best = states()
        db.rawQuery(
            "SELECT g.id, g.shop, g.shop_id, g.title, g.fold, g.cover, g.hero, g.controller, g.deck, g.platforms, g.info_at, g.gone OR IFNULL(o.visible, 1) = 0, o.game_id IS NOT NULL, " +
                "MAX(IFNULL(o.minutes, 0), IFNULL(p.minutes, 0)), MAX(IFNULL(o.last_played, 0), IFNULL(p.last_played, 0)), IFNULL(p.favorite, 0), IFNULL(p.hidden, 0), p.app_id, IFNULL(p.bytes, 0), g.added_at " +
                "FROM games g LEFT JOIN owned o ON o.game_id = g.id AND o.account = ? LEFT JOIN place p ON p.game_id = g.id " +
                "WHERE o.game_id IS NOT NULL OR p.app_id IS NOT NULL OR p.kept = 1 ORDER BY g.fold", arrayOf(account ?: ""),
        ).use { c ->
            val out = ArrayList<Game>(c.count)
            while (c.moveToNext()) {
                val id = c.getString(0); val app = c.getString(17)
                out += Game(
                    id, Shop.of(c.getString(1)), c.text(2), c.text(3), c.text(4), c.text(5), c.text(6), c.getInt(7), c.getInt(8), c.text(9), c.getLong(10), c.getInt(11) != 0,
                    c.getInt(12) != 0, c.getInt(13), c.getLong(14), c.getInt(15) != 0, c.getInt(16) != 0, app, c.getLong(18), c.getLong(19),
                    best[id] ?: if (app != null) CompatState.INSTALLED else CompatState.UNTESTED,
                )
            }
            out
        }
    }

    suspend fun get(id: String, account: String?): Game? = all(account).firstOrNull { it.id == id }
    suspend fun byApp(appId: String): String? = withContext(Dispatchers.IO) { byAppNow(db, appId) }
    private fun byAppNow(d: SQLiteDatabase, appId: String): String? = d.rawQuery("SELECT game_id FROM place WHERE app_id = ?", arrayOf(appId)).use { if (it.moveToFirst()) it.getString(0) else null }

    /** O que a pessoa disse vale mais que o que o Quil mediu; entre iguais, o mais recente (dela) ou o melhor (do Quil). */
    private fun states(): Map<String, CompatState> {
        val person = HashMap<String, CompatState>(); val measured = HashMap<String, CompatState>()
        db.rawQuery("SELECT game_id, state, by_person FROM compat ORDER BY at", null).use { c ->
            while (c.moveToNext()) {
                val s = CompatState.of(c.getString(1)); val id = c.getString(0)
                if (c.getInt(2) != 0) person[id] = s else if (s.rank >= (measured[id]?.rank ?: 0)) measured[id] = s
            }
        }
        return measured + person
    }

    suspend fun records(gameId: String): List<CompatRecord> = withContext(Dispatchers.IO) {
        db.rawQuery("SELECT id, game_id, app_id, state, engine, setup, device, seconds, failure, at, by_person FROM compat WHERE game_id = ? ORDER BY at DESC LIMIT 200", arrayOf(gameId)).use { c ->
            generateSequence { if (c.moveToNext()) c else null }.map {
                CompatRecord(it.getLong(0), it.getString(1), it.getString(2), CompatState.of(it.getString(3)), it.text(4), JSONObject(it.text(5)), JSONObject(it.text(6)), it.getLong(7), it.text(8), it.getLong(9), it.getInt(10) != 0)
            }.toList()
        }
    }

    /** Quantos TÍTULOS estão em cada estado (cada título conta uma vez). */
    suspend fun counts(): Map<CompatState, Int> = withContext(Dispatchers.IO) { states().values.groupingBy { it }.eachCount() }

    // ------------------------------------------------------------------------------------------------ escrita
    private fun upsert(d: SQLiteDatabase, shop: Shop, shopId: String, title: String): String {
        val id = "${shop.id}:$shopId"; val clean = title.trim().ifEmpty { "Sem nome ($shopId)" }.take(200); val fold = LibraryView.fold(clean)
        d.execSQL("INSERT OR IGNORE INTO games (id, shop, shop_id, title, fold, added_at) VALUES (?,?,?,?,?,?)", arrayOf<Any>(id, shop.id, shopId, clean, fold, System.currentTimeMillis()))
        if (title.isNotBlank()) d.execSQL("UPDATE games SET title = ?, fold = ? WHERE id = ? AND title <> ?", arrayOf(clean, fold, id, clean))
        return id
    }
    private fun place(d: SQLiteDatabase, id: String) = d.execSQL("INSERT OR IGNORE INTO place (game_id) VALUES (?)", arrayOf(id))

    class Owned(val shopId: String, val title: String, val minutes: Int, val lastPlayed: Long)

    /** Grava a lista de uma conta. O que não veio desta vez continua no banco, marcado como não visível: a loja esconde e devolve jogos. */
    suspend fun saveOwned(account: String, shop: Shop, list: List<Owned>): Int = write { d ->
        d.execSQL("UPDATE owned SET visible = 0 WHERE account = ?", arrayOf(account))
        for (o in list) {
            val id = upsert(d, shop, o.shopId, o.title)
            d.execSQL("INSERT OR REPLACE INTO owned (account, game_id, minutes, last_played, visible) VALUES (?,?,?,?,1)", arrayOf<Any>(account, id, o.minutes, o.lastPlayed))
        }
        list.size
    }

    class Info(val id: String, val title: String?, val cover: String, val hero: String, val controller: Int, val deck: Int, val platforms: String, val gone: Boolean)

    suspend fun saveInfo(list: List<Info>) = write { d ->
        val now = System.currentTimeMillis()
        for (i in list) {
            d.execSQL("UPDATE games SET cover = CASE WHEN ? = '' THEN cover ELSE ? END, hero = CASE WHEN ? = '' THEN hero ELSE ? END, controller = ?, deck = ?, platforms = ?, gone = ?, info_at = ? WHERE id = ?",
                arrayOf<Any>(i.cover, i.cover, i.hero, i.hero, i.controller, i.deck, i.platforms, if (i.gone) 1 else 0, now, i.id))
            if (!i.title.isNullOrBlank()) d.execSQL("UPDATE games SET title = ?, fold = ? WHERE id = ?", arrayOf(i.title, LibraryView.fold(i.title), i.id))
        }
    }

    /** Os da Steam cuja ficha (capa, controle, selo do Deck) falta ou envelheceu. */
    suspend fun needInfo(account: String?, olderThan: Long): List<String> = withContext(Dispatchers.IO) {
        db.rawQuery("SELECT g.shop_id FROM games g LEFT JOIN owned o ON o.game_id = g.id AND o.account = ? LEFT JOIN place p ON p.game_id = g.id WHERE g.shop = 'steam' AND g.info_at < ? AND (o.game_id IS NOT NULL OR p.game_id IS NOT NULL) ORDER BY g.info_at, IFNULL(o.last_played, 0) DESC",
            arrayOf(account ?: "", olderThan.toString())).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
    }

    /** Põe na biblioteca um jogo que não veio de conta (pasta da Steam, GOG, Epic, programa importado). */
    suspend fun add(shop: Shop, shopId: String, title: String): String = write { d ->
        upsert(d, shop, shopId, title).also { place(d, it); d.execSQL("UPDATE place SET kept = 1 WHERE game_id = ?", arrayOf(it)) }
    }

    suspend fun setFavorite(id: String, on: Boolean) = write { d -> place(d, id); d.execSQL("UPDATE place SET favorite = ? WHERE game_id = ?", arrayOf<Any>(if (on) 1 else 0, id)) }
    suspend fun setHidden(id: String, on: Boolean) = write { d -> place(d, id); d.execSQL("UPDATE place SET hidden = ? WHERE game_id = ?", arrayOf<Any>(if (on) 1 else 0, id)) }

    suspend fun link(id: String, appId: String, bytes: Long) = write { d ->
        d.execSQL("UPDATE place SET app_id = NULL WHERE app_id = ? AND game_id <> ?", arrayOf(appId, id))
        if (id != "local:$appId") drop(d, "local:$appId") // o app apareceu na lista de apps antes de a instalação terminar e ganhou um título provisório
        place(d, id); d.execSQL("UPDATE place SET app_id = ?, bytes = ?, kept = 1 WHERE game_id = ?", arrayOf<Any>(appId, bytes, id))
    }

    /** O app saiu do aparelho: o jogo fica na biblioteca (se é de uma loja) ou sai com ele (se era só um arquivo da pessoa). */
    suspend fun unlink(appId: String) = write { d ->
        val id = byAppNow(d, appId) ?: return@write
        d.execSQL("UPDATE place SET app_id = NULL, bytes = 0 WHERE game_id = ?", arrayOf(id))
        if (id.startsWith("local:")) drop(d, id)
    }
    private fun drop(d: SQLiteDatabase, id: String) { for (t in listOf("place" to "game_id", "compat" to "game_id", "games" to "id")) d.delete(t.first, "${t.second} = ?", arrayOf(id)) }

    suspend fun forgetAccount(account: String) = write { d ->
        d.delete("owned", "account = ?", arrayOf(account))
        d.execSQL("DELETE FROM games WHERE id NOT IN (SELECT game_id FROM owned) AND id NOT IN (SELECT game_id FROM place)")
    }

    suspend fun played(appId: String, seconds: Long, at: Long) {
        if (byApp(appId) == null) return // não é um jogo: nada mudou, e a biblioteca não precisa ser lida de novo
        write { d -> d.execSQL("UPDATE place SET minutes = minutes + ?, last_played = ? WHERE app_id = ?", arrayOf<Any>((seconds + 30) / 60, at, appId)) }
    }

    suspend fun record(gameId: String, appId: String?, state: CompatState, engine: String, setup: JSONObject, device: JSONObject, seconds: Long, failure: String, byPerson: Boolean, /** Continua este registro, se for do mesmo app e não for da pessoa. */ same: Long = 0): Long = write { d ->
        val line = ContentValues().apply {
            put("game_id", gameId); put("app_id", appId); put("state", state.id); put("engine", engine.take(60)); put("setup", setup.toString().take(8000)); put("device", device.toString().take(4000))
            put("seconds", seconds); put("failure", failure.take(500)); put("at", System.currentTimeMillis()); put("by_person", if (byPerson) 1 else 0)
        }
        if (same > 0 && appId != null && d.update("compat", line, "id = ? AND app_id = ? AND game_id = ? AND by_person = 0", arrayOf(same.toString(), appId, gameId)) == 1) same
        else d.insertOrThrow("compat", null, line).also { d.execSQL("DELETE FROM compat WHERE game_id = ? AND by_person = 0 AND id NOT IN (SELECT id FROM compat WHERE game_id = ? AND by_person = 0 ORDER BY at DESC LIMIT 100)", arrayOf(gameId, gameId)) }
    }

    /**
     * Os programas do Windows e do DOS já importados entram sozinhos; os que foram removidos saem. A lista de apps ([now]) é lida DEPOIS do que o banco
     * conhece e cada entrada é conferida dentro da própria gravação: uma instalação que termina ao mesmo tempo não perde o título dela.
     */
    suspend fun followApps(now: suspend () -> List<AppEntity>) {
        val known = withContext(Dispatchers.IO) { db.rawQuery("SELECT app_id FROM place WHERE app_id IS NOT NULL", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet() } }
        val apps = now(); val live = apps.mapTo(HashSet()) { it.id }
        for (gone in known - live) unlink(gone)
        val fresh = apps.filter { a -> a.id !in known && a.runtimes.any { it == "windows" || it == "dos" } }; if (fresh.isEmpty()) return
        write { d -> for (a in fresh) if (byAppNow(d, a.id) == null) { val id = upsert(d, Shop.LOCAL, a.id, a.name); place(d, id); d.execSQL("UPDATE place SET app_id = ?, bytes = ?, kept = 1 WHERE game_id = ?", arrayOf<Any>(a.id, a.sizeBytes, id)) } }
    }
}
