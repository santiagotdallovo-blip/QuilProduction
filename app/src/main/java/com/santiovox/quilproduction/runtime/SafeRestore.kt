package com.santiovox.quilproduction.runtime

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Troca o conteúdo de pastas sem destruir nada se falhar no meio. Primeiro copia tudo para uma pasta ao lado do destino
 * (é aqui que faltaria espaço); só depois troca por renomeação, que não consome espaço, e desfaz se alguma falhar.
 *
 * Se o processo morrer durante as renomeações, um diário ao lado dos destinos diz que as cópias novas estavam completas:
 * [recover] TERMINA a troca de todas as pastas. Sem o diário, volta tudo ao que era. Nunca fica uma pasta nova com outra velha.
 */
internal object SafeRestore {
    private const val JOURNAL = "restore-journal"
    private fun staging(target: File) = File(target.parentFile, "${target.name}.restore-new")
    private fun previous(target: File) = File(target.parentFile, "${target.name}.restore-old")
    private fun journals(targets: List<File>) = targets.mapNotNull { it.parentFile }.distinct().map { File(it, JOURNAL) }

    /** Uma troca ficou pela metade ao lado de [target]? Barato: só olha se os arquivos existem. */
    fun interrupted(target: File) = File(target.parentFile, JOURNAL).exists() || previous(target).exists()

    /** Se o processo morreu no meio de uma troca, termina ou desfaz. Chame antes de usar [target]. */
    fun recover(target: File) {
        val journal = File(target.parentFile, JOURNAL)
        if (journal.isFile) {
            // o diário só recebe este nome depois de escrito por inteiro
            val targets = journal.readLines().filter { it.isNotEmpty() }.map(::File)
            for (t in targets) {
                val next = staging(t)
                if (!next.exists()) continue // esta já tinha sido trocada
                if (t.exists()) { if (previous(t).exists()) t.wipe() else Files.move(t.toPath(), previous(t).toPath()) }
                Files.move(next.toPath(), t.toPath())
            }
            targets.forEach { previous(it).wipe() }
            journals(targets).forEach { it.delete() }
            return
        }
        val old = previous(target)
        if (!old.exists()) return
        if (target.exists()) old.wipe() else old.renameTo(target)
    }

    /**
     * [pairs] = (origem, destino). Origens que não existem são ignoradas (o destino fica como está).
     * [replace] true troca a pasta inteira; false grava por cima, mantendo os outros arquivos. Devolve os arquivos restaurados.
     */
    fun apply(
        pairs: List<Pair<File, File>>,
        replace: Boolean,
        copy: (File, File) -> Unit = { from, to -> from.copyTree(to) },
    ): Int {
        val ready = pairs.filter { it.first.isDirectory }
        var count = 0
        try {
            for ((from, target) in ready) {
                recover(target)
                val next = staging(target)
                next.wipe()
                next.parentFile?.mkdirs()
                copy(from, next)
                count += next.files().count()
            }
            if (replace) swap(ready.map { it.second }) else ready.forEach { merge(staging(it.second), it.second) }
        } finally {
            ready.forEach { staging(it.second).wipe() }
        }
        return count
    }

    /** Para origens descartáveis no mesmo armazenamento: muda de lugar em vez de ocupar o dobro do espaço. */
    fun move(from: File, to: File) { if (!from.renameTo(to)) from.copyTree(to) }

    private fun writeJournal(targets: List<File>) = journals(targets).forEach { j ->
        val tmp = File(j.path + ".tmp")
        FileOutputStream(tmp).use { o -> o.write(targets.joinToString("\n") { it.absolutePath }.toByteArray()); o.fd.sync() }
        if (!tmp.renameTo(j)) { tmp.delete(); throw IOException("não foi possível registrar a troca") }
    }

    private fun swap(targets: List<File>) {
        if (targets.isEmpty()) return
        targets.forEach { previous(it).wipe() }
        val moved = mutableListOf<File>() // destinos cuja versão antiga já saiu do lugar
        writeJournal(targets)
        try {
            for (target in targets) {
                if (target.exists()) Files.move(target.toPath(), previous(target).toPath())
                moved += target
                Files.move(staging(target).toPath(), target.toPath())
            }
        } catch (e: IOException) {
            // o diário sai primeiro: uma queda durante o desfazer não pode mandar terminar a troca
            journals(targets).forEach { it.delete() }
            for (target in moved) {
                val old = previous(target)
                if (!old.exists()) continue
                target.wipe()
                old.renameTo(target)
            }
            throw e
        }
        journals(targets).forEach { it.delete() }
        targets.forEach { previous(it).wipe() }
    }

    private fun merge(from: File, target: File) {
        target.mkdirs()
        // Pastas antes dos arquivos (a visita já é nessa ordem); cada arquivo entra por renomeação. Um link é levado como link, e nunca se grava através de um.
        for (f in from.tree()) {
            if (f == from) continue
            val dest = File(target, f.relativeTo(from).path)
            if (dest.isLink()) dest.wipe()
            if (f.isDirectory && !f.isLink()) {
                if (dest.isFile) dest.delete()
                dest.mkdirs()
            } else {
                if (dest.isDirectory) dest.wipe()
                Files.move(f.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
