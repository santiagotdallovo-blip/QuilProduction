package com.santiovox.quilproduction.runtime

import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteCursorDriver
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import android.database.sqlite.SQLiteQuery
import androidx.sqlite.db.SupportSQLiteProgram
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteStatement
import java.io.Closeable
import java.io.File

/**
 * Um banco aberto: o SQLite do Android ou o SQLCipher (cifrado), com a mesma forma. Nenhum dos dois apaga o
 * arquivo quando o acha corrompido (o padrão do Android apagaria — inclusive um banco cifrado aberto sem a chave).
 */
interface SqlEngine : Closeable {
    val isOpen: Boolean
    val encrypted: Boolean
    fun inTransaction(): Boolean
    fun begin()
    fun succeed()
    fun end()
    fun statement(sql: String): SupportSQLiteStatement
    fun cursor(sql: String, bind: (SupportSQLiteProgram) -> Unit): Cursor

    companion object {
        private val PLAIN_HEADER = "SQLite format 3\u0000".toByteArray()

        /** Um arquivo com conteúdo e sem o cabeçalho do SQLite: cifrado (ou não é um banco). */
        fun looksEncrypted(file: File): Boolean {
            if (!file.isFile || file.length() < PLAIN_HEADER.size) return false
            val head = ByteArray(PLAIN_HEADER.size)
            file.inputStream().use { if (it.read(head) != head.size) return false }
            return !head.contentEquals(PLAIN_HEADER)
        }
    }
}

private open class FrameworkProgram(private val target: SQLiteProgram) : SupportSQLiteProgram {
    override fun bindNull(index: Int) = target.bindNull(index)
    override fun bindLong(index: Int, value: Long) = target.bindLong(index, value)
    override fun bindDouble(index: Int, value: Double) = target.bindDouble(index, value)
    override fun bindString(index: Int, value: String) = target.bindString(index, value)
    override fun bindBlob(index: Int, value: ByteArray) = target.bindBlob(index, value)
    override fun clearBindings() = target.clearBindings()
    override fun close() = target.close()
}

private class FrameworkStatement(private val s: android.database.sqlite.SQLiteStatement) : FrameworkProgram(s), SupportSQLiteStatement {
    override fun execute() = s.execute()
    override fun executeUpdateDelete(): Int = s.executeUpdateDelete()
    override fun executeInsert(): Long = s.executeInsert()
    override fun simpleQueryForLong(): Long = s.simpleQueryForLong()
    override fun simpleQueryForString(): String? = s.simpleQueryForString()
}

class FrameworkEngine(file: File, readOnly: Boolean) : SqlEngine {
    private val db: SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, null,
        if (readOnly) SQLiteDatabase.OPEN_READONLY else SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.OPEN_READWRITE,
    ) { /* corrupção: o erro volta para o app; o arquivo fica */ }

    init {
        if (!readOnly) {
            db.enableWriteAheadLogging()
            db.setForeignKeyConstraintsEnabled(true)
        }
    }

    override val isOpen get() = db.isOpen
    override val encrypted = false
    override fun inTransaction() = db.inTransaction()
    override fun begin() = db.beginTransaction()
    override fun succeed() = db.setTransactionSuccessful()
    override fun end() = db.endTransaction()
    override fun statement(sql: String): SupportSQLiteStatement = FrameworkStatement(db.compileStatement(sql))
    override fun cursor(sql: String, bind: (SupportSQLiteProgram) -> Unit): Cursor = db.rawQueryWithFactory(
        { _, driver: SQLiteCursorDriver, editTable: String?, query: SQLiteQuery ->
            bind(FrameworkProgram(query))
            SQLiteCursor(driver, editTable, query)
        },
        sql, null, "",
    )

    override fun close() {
        if (db.isOpen) db.close()
    }
}

/** SQLCipher (AES-256). [key] é a senha em bytes; uma senha errada falha na abertura. */
class CipherEngine(file: File, key: ByteArray, readOnly: Boolean) : SqlEngine {
    private val db: net.zetetic.database.sqlcipher.SQLiteDatabase

    init {
        load()
        val flags = if (readOnly) net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
        else net.zetetic.database.sqlcipher.SQLiteDatabase.CREATE_IF_NECESSARY or net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE
        db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
            file.path, key, null, flags, net.zetetic.database.DatabaseErrorHandler { _, _ -> }, null,
        )
        try {
            // lê o catálogo já: com a chave errada o erro aparece aqui
            db.query("SELECT count(*) FROM sqlite_master").use { it.moveToFirst() }
            if (!readOnly) {
                db.enableWriteAheadLogging()
                db.setForeignKeyConstraintsEnabled(true)
            }
        } catch (e: Exception) {
            db.close()
            throw e
        }
    }

    override val isOpen get() = db.isOpen
    override val encrypted = true
    override fun inTransaction() = db.inTransaction()
    override fun begin() = db.beginTransaction()
    override fun succeed() = db.setTransactionSuccessful()
    override fun end() = db.endTransaction()
    override fun statement(sql: String): SupportSQLiteStatement = db.compileStatement(sql)
    override fun cursor(sql: String, bind: (SupportSQLiteProgram) -> Unit): Cursor = db.query(
        object : SupportSQLiteQuery {
            override val sql = sql
            override val argCount = 0
            override fun bindTo(statement: SupportSQLiteProgram) = bind(statement)
        },
    )

    override fun close() {
        if (db.isOpen) db.close()
    }

    companion object {
        @Volatile
        private var loaded = false

        private fun load() {
            if (!loaded) {
                System.loadLibrary("sqlcipher")
                loaded = true
            }
        }
    }
}
