package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.LiveCopy
import com.santiovox.quilproduction.runtime.copyTree
import com.santiovox.quilproduction.runtime.files
import com.santiovox.quilproduction.runtime.wipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Pastas de app: apagar, copiar e medir sem seguir links, e bancos copiados por inteiro. Os links de verdade são provados no aparelho (RemovalTest). */
class TreesTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Uma chamada nova às funções do Kotlin que entram em links traria de volta o apagar do que não é do app. */
    @Test fun nobodyUsesTheFunctionsThatFollowLinks() {
        val root = File("src/main/java"); assertTrue(root.absolutePath, root.isDirectory)
        val bad = root.walkTopDown().filter { it.extension == "kt" && it.name != "Trees.kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if (Regex("deleteRecursively\\(|copyRecursively\\(|walkBottomUp\\(|walkTopDown\\(\\)(?!\\.onEnter)").containsMatchIn(l) && !l.trim().startsWith("//") && !l.trim().startsWith("*")) "${f.name}:${i + 1}" else null }
        }.toList()
        assertEquals("use wipe, copyTree, tree e files (runtime/Trees.kt)", emptyList<String>(), bad)
        // nas provas também: a que limpava uma imagem com link para a pasta de dados apagava o Quil inteiro do aparelho de teste, e as seguintes falhavam sem motivo
        val tests = File("src/androidTest/java").walkTopDown().filter { it.extension == "kt" }.filter { f -> Regex("deleteRecursively\\(|copyRecursively\\(").containsMatchIn(f.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), tests)
    }

    @Test fun foldersAreCopiedMeasuredAndErased() {
        val a = tmp.newFolder("a"); File(a, "x/y").mkdirs(); File(a, "x/y/n.txt").writeText("nota"); File(a, "vazia").mkdirs()
        val b = File(tmp.root, "b"); a.copyTree(b); assertEquals("nota", File(b, "x/y/n.txt").readText()); assertTrue(File(b, "vazia").isDirectory); assertEquals(1, b.files().count())
        assertTrue(b.wipe()); assertFalse(b.exists()); assertTrue(File(a, "x/y/n.txt").isFile); assertTrue("apagar o que não existe", b.wipe())
    }

    @Test fun aDatabaseWhoseJournalRestartsIsCopiedAgain() {
        val from = tmp.newFolder("db"); val to = File(tmp.root, "copia"); val db = File(from, "vivo"); val wal = File(from, "vivo-wal")
        db.writeText("paginas-1"); wal.writeBytes(ByteArray(64) { 1 }); File(from, "vivo-shm").writeText("memoria"); File(from, "outro").writeText("quieto")
        assertTrue(LiveCopy.tryDatabases(from, to) { error("nada mudou: não precisava esperar") })
        assertEquals(setOf("vivo", "vivo-wal", "outro"), to.list()!!.toSet())
        // o diário recomeça a cada leitura: desiste e devolve falso em vez de entregar uma cópia estragada
        db.writeBytes(ByteArray(40 shl 20)) // a cópia dura mais que o intervalo entre dois recomeços
        var stop = false; var n = 0
        val writer = Thread { java.io.RandomAccessFile(wal, "rw").use { w -> while (!stop) { n++; w.seek(0); w.write(java.nio.ByteBuffer.allocate(32).putInt(n).array()) } } }.apply { start() } // como o SQLite: por cima, sem esvaziar
        try { Thread.sleep(50); assertFalse(LiveCopy.tryDatabases(from, File(tmp.root, "copia2")) {}) } finally { stop = true; writer.join() }
        // parou de mudar: a mesma chamada volta a dar certo
        assertTrue(LiveCopy.tryDatabases(from, to) {}); assertEquals(wal.readBytes().toList(), File(to, "vivo-wal").readBytes().toList())
    }
}
