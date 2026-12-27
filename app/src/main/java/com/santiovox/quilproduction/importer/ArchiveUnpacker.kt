package com.santiovox.quilproduction.importer

import com.santiovox.quilproduction.importer.BundleExtractor.BundleException
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.CrcCheckedStream
import com.santiovox.quilproduction.runtime.ForeignArchives
import com.santiovox.quilproduction.runtime.Libarchive
import com.santiovox.quilproduction.runtime.ZipAes
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 7z, tar, tar.gz/.bz2/.xz, RAR, CAB, LHA, CPIO e zip "colado" no fim de um .exe, com as MESMAS defesas do [BundleExtractor] (nomes, bomba
 * de compressão, espaço). Links simbólicos, dispositivos e afins nunca são criados. RAR, CAB, LHA e CPIO são lidos por [foreign], num
 * processo isolado; aqui só chegam nomes e bytes.
 */
object ArchiveUnpacker {
    private const val MEMORY_KB = 256 * 1024
    /** Formatos que só o leitor isolado abre. */
    val FOREIGN = setOf("rar", "cab", "lha", "cpio")

    /** [volumes]: todas as partes, em ordem, de um arquivo dividido. */
    fun extract(file: File, format: String, displayName: String?, dest: File, limits: BundleExtractor.Limits = BundleExtractor.Limits(), password: String? = null, foreign: ForeignArchives? = null, volumes: List<File> = listOf(file)): BundleExtractor.Result {
        val sink = BundleExtractor.Sink(dest, limits)
        return sink.finishOrDelete {
            when (format) {
                "7z" -> SevenZFile.builder().setFile(file).setMaxMemoryLimitKiB(MEMORY_KB).apply { if (!password.isNullOrEmpty()) setPassword(password.toCharArray()) }.get().use { z ->
                    while (true) { val e = z.nextEntry ?: break; if (e.isDirectory) sink.directory(e.name) else if (!e.isAntiItem && !(e.hasWindowsAttributes && e.windowsAttributes ushr 16 and 0xF000 == 0xA000)) sink.file(e.name) { b -> z.read(b) } }
                }
                "tar" -> tar(BufferedInputStream(file.inputStream()), sink)
                "gz", "bz2", "xz" -> BufferedInputStream(open(file, format), 64 * 1024).use { s ->
                    s.mark(1024)
                    val head = ByteArray(512)
                    var n = 0
                    while (n < head.size) { val r = s.read(head, n, head.size - n); if (r < 0) break; n += r }
                    s.reset()
                    if (n >= 262 && String(head, 257, 5, Charsets.US_ASCII) == "ustar") tar(s, sink)
                    else sink.file(singleName(displayName, format)) { b -> s.read(b) } // um arquivo só, comprimido
                }
                "exe-zip" -> ZipFile.builder().setFile(file).get().use { z ->
                    for (e in z.entries.asSequence()) { if (e.isUnixSymlink) continue; if (e.isDirectory) sink.directory(e.name) else CrcCheckedStream(z.getInputStream(e), e.crc, e.name).use { s -> sink.file(e.name) { b -> s.read(b) } } }
                }
                "zip" -> ZipFile.builder().setFile(file).get().use { z -> // com senha: AES aqui, a antiga (ZipCrypto) no leitor isolado
                    val all = z.entries.toList(); val aes = all.associateWith { ZipAes.of(it) }
                    if (password.isNullOrEmpty()) throw BridgeException("password", "Este arquivo tem senha")
                    if (all.any { it.generalPurposeBit.usesEncryption() && aes[it] == null }) outside(listOf(file), password, foreign, sink)
                    else for (e in all) { if (e.isUnixSymlink) continue; if (e.isDirectory) sink.directory(e.name) else (aes[e]?.open(z.getRawInputStream(e), e.compressedSize, password) ?: CrcCheckedStream(z.getInputStream(e), e.crc, e.name)).use { s -> sink.file(e.name) { b -> s.read(b) } } }
                }
                in FOREIGN -> outside(volumes, password, foreign, sink)
                else -> throw BundleException("Compactação desconhecida: $format")
            }
        }
    }

    private fun outside(volumes: List<File>, password: String?, foreign: ForeignArchives?, sink: BundleExtractor.Sink) {
        var out: BundleExtractor.Sink.Out? = null; var pos = 0L; val zero = ByteArray(64 * 1024)
        try {
            (foreign ?: throw BundleException("Este formato só é aberto no aparelho")).read(volumes, Libarchive.EXTRACT, password, { true }, object : Libarchive.Reader {
                override fun entry(e: Libarchive.Entry) { pos = 0; if (e.isDir) sink.directory(e.name) else if (e.isFile) out = sink.open(e.name) }
                override fun data(offset: Long, bytes: ByteArray, size: Int) {
                    val o = out ?: return; if (offset < pos) throw IOException("os dados voltaram atrás")
                    while (pos < offset) { val n = minOf(zero.size.toLong(), offset - pos).toInt(); o.write(zero, n); pos += n }
                    o.write(bytes, size); pos += size
                }
                override fun end() { out?.close(); out = null }
            })
        } finally { runCatching { out?.close() } }
    }

    private fun tar(input: InputStream, sink: BundleExtractor.Sink) = TarArchiveInputStream(input).use { t ->
        while (true) { val e = t.nextEntry ?: break; if (e.isDirectory) sink.directory(e.name) else if (e.isFile && !e.isSymbolicLink && !e.isLink) sink.file(e.name) { b -> t.read(b) } }
        com.santiovox.quilproduction.runtime.drainTar(input)
    }

    private fun open(file: File, format: String): InputStream {
        val raw = BufferedInputStream(file.inputStream())
        return when (format) {
            "gz" -> GzipCompressorInputStream.builder().setInputStream(raw).setDecompressConcatenated(true).get()
            "bz2" -> BZip2CompressorInputStream(raw, true)
            else -> XZCompressorInputStream(raw, true, MEMORY_KB)
        }
    }

    internal fun singleName(displayName: String?, format: String): String {
        val base = displayName.orEmpty().substringAfterLast('/').ifEmpty { "arquivo" }
        return if (base.endsWith(".$format", true)) base.dropLast(format.length + 1).ifEmpty { "arquivo" } else "$base.sem-$format"
    }

    /** O .exe tem um zip no fim (instaladores e apps autoextraíveis) com uma página dentro? */
    fun zipInsideExe(file: File): Boolean = try {
        ZipFile.builder().setFile(file).get().use { z -> z.entries.asSequence().take(20_000).any { it.name.endsWith(".html", true) || it.name.endsWith(".htm", true) } }
    } catch (_: IOException) { false } catch (_: RuntimeException) { false }
}
