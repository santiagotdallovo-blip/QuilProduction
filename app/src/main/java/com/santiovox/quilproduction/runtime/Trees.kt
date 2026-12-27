package com.santiovox.quilproduction.runtime

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Pastas SEM seguir links simbólicos. Um programa do Linux pode deixar um link em qualquer pasta de app (todo ambiente do Python tem; o Wine cria um
 * `z:` que aponta para `/`), e as funções do Kotlin (`deleteRecursively`, `copyRecursively`, `walkTopDown`) entram nele: apagar um app apagava o que o
 * link apontava, fosse outro app ou o Quil inteiro. Aqui o link é só um link. O teste `TreesTest` reprova quem usar as do Kotlin.
 */
internal fun File.isLink(): Boolean = Files.isSymbolicLink(toPath())

/** Apaga este arquivo, link ou pasta com tudo dentro; o que um link aponta nunca é tocado. Devolve se não sobrou nada. */
internal fun File.wipe(): Boolean {
    val root = toPath()
    if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return true
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            runCatching { android.system.Os.chmod(dir.toString(), 448) } // um programa pode ter tirado a permissão de leitura
            return FileVisitResult.CONTINUE
        }
        override fun visitFile(file: Path, attrs: BasicFileAttributes) = drop(file)
        override fun visitFileFailed(file: Path, exc: IOException) = drop(file)
        override fun postVisitDirectory(dir: Path, exc: IOException?) = drop(dir)
        private fun drop(p: Path): FileVisitResult { runCatching { Files.delete(p) }; return FileVisitResult.CONTINUE }
    })
    return !Files.exists(root, LinkOption.NOFOLLOW_LINKS)
}

/** Esta pasta e tudo dentro dela, na ordem de cima para baixo. Os links aparecem, mas não se entra neles. */
internal fun File.tree(): FileTreeWalk = let { top -> walkTopDown().onEnter { it == top || !it.isLink() } }

/** Só os arquivos de verdade: nem pastas, nem links (nem para arquivos). */
internal fun File.files(): Sequence<File> = tree().filter { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }

/**
 * Copia para [to], por cima do que houver. Um link é copiado como link. O arquivo que cresce durante a cópia vai até onde estava e o que some no meio fica
 * de fora (o app pode estar aberto); falta de espaço continua sendo erro.
 */
internal fun File.copyTree(to: File) {
    if (isLink()) {
        Files.deleteIfExists(to.toPath()); Files.createSymbolicLink(to.toPath(), Files.readSymbolicLink(toPath()))
    } else if (isDirectory) {
        if (!to.isDirectory && !to.mkdirs()) throw IOException("não foi possível criar ${to.name}")
        listFiles()?.forEach { it.copyTree(File(to, it.name)) }
    } else copyFile(to)
}

/** Devolve falso se o arquivo não existe mais. */
internal fun File.copyFile(to: File): Boolean {
    val input = try { inputStream() } catch (e: FileNotFoundException) { if (exists()) throw e; return false }
    input.use { i -> to.outputStream().use { i.copyTo(it, 256 * 1024) } }
    return true
}
