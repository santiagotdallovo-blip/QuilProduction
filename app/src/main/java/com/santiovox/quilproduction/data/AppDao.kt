package com.santiovox.quilproduction.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {
    @Query("SELECT * FROM apps ORDER BY sortOrder ASC, installedAt DESC")
    fun observeAll(): Flow<List<AppEntity>>

    @Query("SELECT COALESCE(MIN(sortOrder), 0) FROM apps")
    suspend fun minOrder(): Int

    @Query("UPDATE apps SET tileSize = :size WHERE id = :id")
    suspend fun setTileSize(id: String, size: Int)

    @Query("UPDATE apps SET sortOrder = :order WHERE id = :id")
    suspend fun setOrder(id: String, order: Int)

    @Query("UPDATE apps SET thumbAt = :time WHERE id = :id")
    suspend fun setThumbAt(id: String, time: Long)

    /** Grava várias posições de uma vez (ordem manual). */
    @androidx.room.Transaction
    suspend fun setOrders(orders: List<Pair<String, Int>>) {
        orders.forEach { (id, order) -> setOrder(id, order) }
    }

    @Query("SELECT * FROM apps WHERE id = :id")
    fun observe(id: String): Flow<AppEntity?>

    @Query("SELECT * FROM apps WHERE id = :id")
    suspend fun get(id: String): AppEntity?

    @Query("SELECT * FROM apps WHERE manifestId = :manifestId ORDER BY installedAt ASC LIMIT 1")
    suspend fun findByManifestId(manifestId: String): AppEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(app: AppEntity)

    @Update
    suspend fun update(app: AppEntity)

    @Query("UPDATE apps SET grantedPermissions = :granted WHERE id = :id")
    suspend fun setGranted(id: String, granted: Set<String>)

    @Query("UPDATE apps SET grantedPermissions = :granted, deniedPermissions = :denied WHERE id = :id")
    suspend fun setPermissionLists(id: String, granted: Set<String>, denied: Set<String>)

    @Query("UPDATE apps SET lastOpenedAt = :time WHERE id = :id")
    suspend fun touch(id: String, time: Long)

    @Query("DELETE FROM apps WHERE id = :id")
    suspend fun delete(id: String)
}

@Database(entities = [AppEntity::class, FolderEntity::class, AppPlace::class], version = 8, exportSchema = true)
@TypeConverters(Converters::class)
abstract class QuilDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao
    abstract fun libraryDao(): LibraryDao

    companion object {
        /** Todas, em ordem: a mesma lista serve o app e os testes, para nenhuma ficar de fora de um dos dois. */
        val MIGRATIONS get() = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)

        /** v1 -> v2: tamanho do card, ordem na grade e prévia. Apps existentes ficam do mais novo para o mais antigo. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN tileSize INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN thumbAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "UPDATE apps SET sortOrder = (SELECT COUNT(*) FROM apps AS a2 WHERE a2.installedAt > apps.installedAt " +
                        "OR (a2.installedAt = apps.installedAt AND a2.id < apps.id))",
                )
            }
        }

        /**
         * v2 -> v3 (Quil 2.0): permissões em três estados, e pacotes com vários arquivos.
         * O que o usuário JÁ tinha desligado na importação (declarado e não concedido) vira "negado para sempre":
         * a escolha dele é respeitada, o app não passa a perguntar de novo.
         */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN deniedPermissions TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE apps ADD COLUMN kind INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN entry TEXT NOT NULL DEFAULT 'index.html'")
                val updates = mutableListOf<Pair<String, String>>()
                db.query("SELECT id, declaredPermissions, grantedPermissions FROM apps").use { c ->
                    while (c.moveToNext()) {
                        val declared = c.getString(1).split('\n').filter { it.isNotEmpty() }.toSet()
                        val granted = c.getString(2).split('\n').filter { it.isNotEmpty() }.toSet()
                        updates += c.getString(0) to (declared - granted).joinToString("\n")
                    }
                }
                for ((id, denied) in updates) {
                    db.execSQL("UPDATE apps SET deniedPermissions = ? WHERE id = ?", arrayOf(denied, id))
                }
            }
        }

        /** v4 -> v5 (Quil 3.5): runtimes embutidos e dependências declaradas. */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN runtimes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE apps ADD COLUMN dependencies TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v5 -> v6 (Quil 4.8): criação declarada pelo autor. Os apps que já existem ficam com 0 ("desconhecida"): a data original
         * deles não foi guardada e NÃO é reconstruída (nem pela data do arquivo, nem pela instalação).
         */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN declaredCreatedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v6 -> v7 (Quil 4.8.0, itens 15 e 22): o que o manifesto declara sobre tela cheia (`display`) e zoom (`zoom`). Vazio = o app
         * nunca declarou nada: continua exatamente como era (barras do sistema visíveis, escala fixa). Nada é deduzido de apps antigos.
         */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN declaredDisplay TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE apps ADD COLUMN declaredZoom TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v7 -> v8 (Quil 4.12, M-24): pastas e favoritos em tabelas próprias (ninguém entra em pasta sozinho) e três colunas novas em `apps`, com o valor que mantém o app como era. */
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `folders` (`id` TEXT NOT NULL, `parentId` TEXT, `name` TEXT NOT NULL, `emoji` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `app_places` (`appId` TEXT NOT NULL, `folderId` TEXT, `favorite` INTEGER NOT NULL, PRIMARY KEY(`appId`))")
                db.execSQL("ALTER TABLE apps ADD COLUMN legacy INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN threads INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE apps ADD COLUMN integration TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v3 -> v4 (Quil 3.0): assinatura e desenvolvedor. As permissões e os dados ficam como estavam. */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE apps ADD COLUMN signer TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE apps ADD COLUMN developer TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
