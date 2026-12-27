package com.santiovox.quilproduction.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/**
 * Pasta da tela inicial do Quil (V5 M-24). É só ORGANIZAÇÃO: o app continua com o mesmo id, a mesma pasta de arquivos e os mesmos dados em
 * qualquer pasta. Por isso ela mora em tabelas próprias, e não em `apps`.
 */
@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey val id: String,
    /** null = na tela inicial. */
    val parentId: String?,
    val name: String,
    val emoji: String,
    val sortOrder: Int,
    val createdAt: Long,
)

/** Onde um app está e se é favorito. App sem linha aqui está na tela inicial e não é favorito. */
@Entity(tableName = "app_places")
data class AppPlace(
    @PrimaryKey val appId: String,
    val folderId: String?,
    val favorite: Boolean,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM folders ORDER BY sortOrder ASC, createdAt ASC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun folders(): List<FolderEntity>

    @Query("SELECT * FROM app_places")
    fun observePlaces(): Flow<List<AppPlace>>

    @Query("SELECT * FROM app_places")
    suspend fun places(): List<AppPlace>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putFolder(f: FolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPlaces(p: List<AppPlace>)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolderRow(id: String)

    @Query("UPDATE folders SET parentId = :to WHERE parentId = :from")
    suspend fun reparentFolders(from: String, to: String?)

    @Query("UPDATE app_places SET folderId = :to WHERE folderId = :from")
    suspend fun reparentApps(from: String, to: String?)

    @Query("DELETE FROM app_places WHERE appId = :appId")
    suspend fun forgetApp(appId: String)

    /** Exclui SÓ a pasta: o que havia nela sobe para a pasta de cima. Tudo ou nada. */
    @Transaction
    suspend fun deleteFolder(id: String, parent: String?) {
        reparentFolders(id, parent)
        reparentApps(id, parent)
        deleteFolderRow(id)
    }
}

class LibraryException(message: String) : Exception(message)

/** Pastas, favoritos e ordem manual. Nenhuma operação daqui toca em arquivo, dado ou permissão de app. */
class LibraryStore(private val dao: LibraryDao, private val apps: AppDao) {
    fun folders(): Flow<List<FolderEntity>> = dao.observeFolders()
    fun places(): Flow<List<AppPlace>> = dao.observePlaces()

    suspend fun create(name: String, parentId: String?, emoji: String = DEFAULT_EMOJI): FolderEntity {
        val all = dao.folders()
        if (all.size >= MAX_FOLDERS) throw LibraryException("Limite de $MAX_FOLDERS pastas")
        if (parentId != null && all.none { it.id == parentId }) throw LibraryException("A pasta de cima não existe mais")
        if (LibraryView.path(all, parentId).size >= MAX_DEPTH) throw LibraryException("Limite de $MAX_DEPTH níveis de pastas")
        val clean = validName(all, name, parentId, null)
        val f = FolderEntity(UUID.randomUUID().toString(), parentId, clean, emoji.ifBlank { DEFAULT_EMOJI }, (all.maxOfOrNull { it.sortOrder } ?: 0) + 1, System.currentTimeMillis())
        dao.putFolder(f)
        return f
    }

    suspend fun rename(id: String, name: String, emoji: String) {
        val all = dao.folders()
        val f = all.firstOrNull { it.id == id } ?: throw LibraryException("A pasta não existe mais")
        dao.putFolder(f.copy(name = validName(all, name, f.parentId, id), emoji = emoji.ifBlank { DEFAULT_EMOJI }))
    }

    suspend fun moveFolder(id: String, to: String?) {
        val all = dao.folders()
        val f = all.firstOrNull { it.id == id } ?: throw LibraryException("A pasta não existe mais")
        if (to != null && all.none { it.id == to }) throw LibraryException("A pasta de destino não existe mais")
        if (to == id || LibraryView.path(all, to).any { it.id == id }) throw LibraryException("Uma pasta não cabe dentro dela mesma")
        if (LibraryView.path(all, to).size + LibraryView.height(all, id) > MAX_DEPTH) throw LibraryException("Limite de $MAX_DEPTH níveis de pastas")
        validName(all, f.name, to, id)
        dao.putFolder(f.copy(parentId = to))
    }

    suspend fun delete(id: String) {
        val f = dao.folders().firstOrNull { it.id == id } ?: return
        dao.deleteFolder(id, f.parentId)
    }

    suspend fun moveApps(ids: Collection<String>, to: String?) {
        if (to != null && dao.folders().none { it.id == to }) throw LibraryException("A pasta de destino não existe mais")
        change(ids) { it.copy(folderId = to) }
    }

    suspend fun setFavorite(ids: Collection<String>, on: Boolean) = change(ids) { it.copy(favorite = on) }

    private suspend fun change(ids: Collection<String>, f: (AppPlace) -> AppPlace) {
        val now = dao.places().associateBy { it.appId }
        dao.putPlaces(ids.distinct().map { f(now[it] ?: AppPlace(it, null, false)) })
    }

    suspend fun forgetApp(appId: String) = dao.forgetApp(appId)

    /** Ordem manual: [ids] é a sequência desejada dos cards à vista; os lugares que eles já ocupavam são redistribuídos entre eles. */
    suspend fun reorder(ids: List<String>) {
        val current = ids.mapNotNull { apps.get(it) }
        apps.setOrders(LibraryView.redistribute(current.map { it.id to it.sortOrder }))
    }

    private fun validName(all: List<FolderEntity>, raw: String, parent: String?, self: String?): String {
        val name = raw.trim().replace(Regex("\\s+"), " ")
        if (name.isEmpty()) throw LibraryException("Dê um nome à pasta")
        if (name.length > MAX_NAME) throw LibraryException("Nome longo demais (até $MAX_NAME caracteres)")
        if (all.any { it.id != self && it.parentId == parent && LibraryView.fold(it.name) == LibraryView.fold(name) }) throw LibraryException("Já existe uma pasta \"$name\" aqui")
        return name
    }

    companion object {
        const val DEFAULT_EMOJI = "📁"
        const val MAX_NAME = 40
        const val MAX_DEPTH = 5
        const val MAX_FOLDERS = 300
    }
}

/** O que a tela inicial mostra. Só funções puras: a tela observa o banco e chama [contents]. */
object LibraryView {
    enum class Shelf(val label: String) { HERE("Meus apps"), ALL("Todos"), FAVORITES("Favoritos"), RECENT("Recentes") }
    enum class Layout(val label: String) { GRID("Grade"), LIST("Lista"), TV("Sofá (controle e TV)") }
    enum class Density(val label: String, val minDp: Int) { SMALL("Menor", 80), MEDIUM("Médio", 104), LARGE("Maior", 160) }

    class Contents(val folders: List<FolderEntity>, val apps: List<AppEntity>)

    /** Sem acento, sem caixa: "relogio" acha "Relógio". */
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).trim()
    private val MARKS = Regex("\\p{Mn}+")

    /** Da tela inicial até [id] (inclusive). Um ciclo ou uma pasta que sumiu encerram o caminho em vez de travar. */
    fun path(all: List<FolderEntity>, id: String?): List<FolderEntity> {
        val byId = all.associateBy { it.id }
        val out = ArrayDeque<FolderEntity>()
        var at = id
        while (at != null) {
            val f = byId[at] ?: break
            if (out.any { it.id == f.id }) break
            out.addFirst(f)
            at = f.parentId
        }
        return out
    }

    /** Quantos níveis a pasta [id] ocupa, contando com ela. */
    fun height(all: List<FolderEntity>, id: String, seen: Set<String> = emptySet()): Int =
        if (id in seen) 0 else 1 + (all.filter { it.parentId == id }.maxOfOrNull { height(all, it.id, seen + id) } ?: 0)

    /** Pasta em que o app aparece. Pasta que não existe mais (backup antigo, linha órfã) = tela inicial: app nunca some da vista. */
    fun folderOf(appId: String, places: Map<String, AppPlace>, known: Set<String>): String? = places[appId]?.folderId?.takeIf { it in known }

    fun contents(
        apps: List<AppEntity>, folders: List<FolderEntity>, places: List<AppPlace>,
        folderId: String?, query: String, shelf: Shelf, view: AppDates.View, now: Long = System.currentTimeMillis(),
    ): Contents {
        val byApp = places.associateBy { it.appId }
        val known = folders.mapTo(HashSet()) { it.id }
        val words = fold(query).split(' ').filter { it.isNotEmpty() }
        if (words.isNotEmpty()) {
            val hits = apps.filter { a -> val text = fold("${a.name} ${a.description} ${a.developer} ${a.manifestId}"); words.all { it in text } }
            return Contents(folders.filter { f -> val n = fold(f.name); words.all { it in n } }, AppDates.apply(hits, view, now))
        }
        return when (shelf) {
            Shelf.HERE -> Contents(
                folders.filter { f -> if (folderId == null) f.parentId == null || f.parentId !in known else f.parentId == folderId },
                AppDates.apply(apps.filter { folderOf(it.id, byApp, known) == folderId }, view, now),
            )
            Shelf.ALL -> Contents(emptyList(), AppDates.apply(apps, view, now))
            Shelf.FAVORITES -> Contents(emptyList(), AppDates.apply(apps.filter { byApp[it.id]?.favorite == true }, view, now))
            Shelf.RECENT -> Contents(emptyList(), apps.filter { it.lastOpenedAt != null }.sortedByDescending { it.lastOpenedAt }.take(30))
        }
    }

    /** Quantos apps há na pasta e em tudo que está abaixo dela. */
    fun countInside(id: String, folders: List<FolderEntity>, places: Map<String, AppPlace>, apps: List<AppEntity>): Int {
        val inside = HashSet<String>()
        fun add(f: String) { if (inside.add(f)) folders.filter { it.parentId == f }.forEach { add(it.id) } }
        add(id)
        return apps.count { places[it.id]?.folderId in inside }
    }

    /** Tira [id] do lugar e o põe no lugar de [target] (como arrastar e soltar em cima). */
    fun <T> moved(ids: List<T>, id: T, target: T): List<T> {
        val from = ids.indexOf(id)
        val to = ids.indexOf(target)
        if (from < 0 || to < 0 || from == to) return ids
        return ids.toMutableList().apply { removeAt(from); add(to, id) }
    }

    /** Os mesmos números de ordem, na sequência pedida; empates são desfeitos para a ordem ficar determinada. */
    fun redistribute(wanted: List<Pair<String, Int>>): List<Pair<String, Int>> {
        var last = Int.MIN_VALUE
        val slots = wanted.map { it.second }.sorted().map { n -> (if (n <= last) last + 1 else n).also { last = it } }
        return wanted.mapIndexed { i, (id, _) -> id to slots[i] }
    }
}
