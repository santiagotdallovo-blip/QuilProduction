package com.santiovox.quilproduction.data

import android.content.Context
import com.santiovox.quilproduction.runtime.Continuity
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import com.santiovox.quilproduction.runtime.copyTree
import com.santiovox.quilproduction.runtime.copyFile
import com.santiovox.quilproduction.runtime.isLink

/**
 * Cópia dos dados de um app que pode estar gravando neste instante.
 *
 * Banco: o conteúdo está dividido entre o arquivo principal e o diário (WAL). Copiar um e depois o outro só dá um banco inteiro se o diário não recomeçou
 * no meio; se recomeçou, as páginas que faltam no principal já não estão no diário, e a cópia sai corrompida. O começo do diário muda sempre que ele
 * recomeça, então basta conferir que ele é o mesmo antes e depois. Não abre o banco: serve também para os cifrados, cuja senha só o app tem.
 */
object LiveCopy {
    private const val TRIES = 6
    private val SIDES = listOf("-wal", "-shm", "-journal")

    /** Bancos de um app. Se ele não dá trégua, é fechado: uma cópia estragada só seria descoberta na hora de precisar dela. Devolve se foi preciso fechar. */
    suspend fun databases(c: Context, appId: String, from: File, to: File): Boolean {
        if (tryDatabases(from, to)) return false
        Continuity.quiesce(c, appId)
        if (!tryDatabases(from, to)) throw IOException("Os bancos do app não param de mudar.")
        return true
    }

    internal fun tryDatabases(from: File, to: File, pause: (Long) -> Unit = Thread::sleep): Boolean {
        if (!to.isDirectory && !to.mkdirs()) throw IOException("não foi possível criar ${to.name}")
        val all = from.listFiles().orEmpty(); val names = all.mapTo(HashSet()) { it.name }
        return all.filter { f -> SIDES.none { f.name.endsWith(it) && f.name.removeSuffix(it) in names } }.all { f ->
            if (f.isDirectory || f.isLink()) { f.copyTree(File(to, f.name)); true } else one(f, to, pause)
        }
    }

    private fun one(main: File, to: File, pause: (Long) -> Unit): Boolean {
        for (n in 0 until TRIES) {
            val before = mark(main)
            for (side in listOf("", "-journal", "-wal")) File(to, main.name + side).let { dst -> if (!File(main.path + side).copyFile(dst)) dst.delete() } // o diário por último: ele cobre o que mudou no principal
            if (mark(main) == before) return true
            pause(15L shl n)
        }
        return false
    }

    /** O que muda quando uma cópia em andamento deixa de valer: o começo do diário e, sem diário, o próprio banco. */
    private fun mark(main: File): String {
        val wal = head(File(main.path + "-wal"), 32); val journal = File(main.path + "-journal")
        val own = if (wal.isNotEmpty()) "" else "${main.length()} ${changed(main)} ${CRC32().apply { update(head(main, 4096)) }.value} ${journal.length()} ${changed(journal)}"
        return wal.joinToString("") { "%02x".format(it) } + "|" + own
    }

    private fun changed(f: File): Long = runCatching { Files.getLastModifiedTime(f.toPath()).to(TimeUnit.NANOSECONDS) }.getOrDefault(0L)

    private fun head(f: File, n: Int): ByteArray = try {
        f.inputStream().use { i -> val b = ByteArray(n); var got = 0; while (got < n) { val r = i.read(b, got, n - got); if (r < 0) break; got += r }; b.copyOf(got) }
    } catch (_: FileNotFoundException) { ByteArray(0) }
}
