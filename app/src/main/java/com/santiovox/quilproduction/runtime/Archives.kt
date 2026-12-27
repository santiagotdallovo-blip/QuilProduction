package com.santiovox.quilproduction.runtime

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ArchiveItem(val name: String, val size: Long, val isDir: Boolean, val encrypted: Boolean = false, val time: Long = 0)

class ArchiveLimits(val maxBytes: Long, val maxEntries: Int)

class ExtractResult(val files: Int, val bytes: Long, val skipped: List<String>)

/** Quem lê os formatos que o Java não lê (RAR, CAB, LHA, ISO, CPIO, zip com senha antiga): no aparelho, o [Libarchive] num processo isolado. */
fun interface ForeignArchives { fun read(volumes: List<File>, mode: Int, password: String?, keepGoing: () -> Boolean, reader: Libarchive.Reader) }

/**
 * Compactados. Parte pura (testável sem Android); os formatos de [ForeignArchives] vêm de fora. Proteções: caminhos que saem do destino
 * ("Zip Slip") e links são recusados; limites de bytes e de entradas contra "bombas" de descompressão, conferidos enquanto os bytes saem
 * (o tamanho declarado no cabeçalho não é confiável). Uma extração que falha, é cancelada ou encontra um arquivo danificado não deixa nada no destino.
 */
object Archives {
    enum class Format(val foreign: Boolean = false) { ZIP, TAR, TAR_GZ, GZIP, TAR_BZ2, BZIP2, TAR_XZ, XZ, SEVENZ, RAR(true), CAB(true), LHA(true), ISO(true), CPIO(true) }

    /** O formato, ou null se não é um arquivo compactado (um .exe instalador, por exemplo). Um pacote que se reconhece mas está estragado continua sendo erro. */
    fun detectOrNull(file: File): Format? = try { detect(file) } catch (e: BridgeException) { if (e.message.orEmpty().startsWith("Arquivo não reconhecido")) null else throw e }

    fun detect(file: File): Format {
        val head = ByteArray(512)
        val n = FileInputStream(file).use { readUpTo(it, head) }
        fun at(i: Int) = if (i < n) head[i].toInt() and 0xFF else -1
        fun text(i: Int, s: String) = s.indices.all { at(i + it) == s[it].code }
        fun inside(tar: Format, single: Format, open: (InputStream) -> InputStream): Format {
            val inner = ByteArray(264)
            val m = try { open(BufferedInputStream(FileInputStream(file))).use { readUpTo(it, inner) } } catch (e: IOException) { throw BridgeException("bad_archive", "${single.name.lowercase()} corrompido") }
            return if (m >= 262 && String(inner, 257, 5, Charsets.US_ASCII) == "ustar") tar else single
        }
        return when {
            text(0, "PK") -> Format.ZIP
            at(0) == 0x1F && at(1) == 0x8B -> inside(Format.TAR_GZ, Format.GZIP) { GZIPInputStream(it) }
            text(0, "BZh") -> inside(Format.TAR_BZ2, Format.BZIP2) { BZip2CompressorInputStream(it, true) }
            at(0) == 0xFD && text(1, "7zXZ") -> inside(Format.TAR_XZ, Format.XZ) { XZCompressorInputStream(it, true, MEMORY_KB) }
            text(0, "7z") && at(2) == 0xBC && at(3) == 0xAF -> Format.SEVENZ
            text(257, "ustar") -> Format.TAR
            text(0, "Rar!") -> Format.RAR
            text(0, "MSCF") -> Format.CAB
            text(2, "-lh") && at(6) == '-'.code -> Format.LHA
            text(0, "070701") || text(0, "070702") || text(0, "070707") -> Format.CPIO
            isIso(file) -> Format.ISO
            at(0) == 0x28 && at(1) == 0xB5 && at(2) == 0x2F && at(3) == 0xFD -> throw BridgeException("unsupported_format", "O formato zstd não é lido pelo Quil")
            else -> throw BridgeException("bad_archive", "Arquivo não reconhecido (lidos: zip, 7z, rar, tar, tar.gz, tar.bz2, tar.xz, gz, bz2, xz, cab, lha, iso, cpio)")
        }
    }

    private const val MEMORY_KB = 256 * 1024

    private fun isIso(file: File): Boolean = file.length() > 0x8006 && java.io.RandomAccessFile(file, "r").use { r -> r.seek(0x8001); val b = ByteArray(5); r.readFully(b); String(b, Charsets.US_ASCII) == "CD001" }

    private fun readUpTo(input: InputStream, b: ByteArray): Int {
        var off = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    /** Nome de entrada seguro ("a/b/c") ou null se tentar sair da pasta ou for absoluto. */
    fun safeName(raw: String): String? {
        if (raw.contains('\u0000') || raw.contains('\\')) return null
        if (raw.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(raw)) return null
        val parts = raw.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." } || parts.isEmpty()) return null
        return parts.joinToString("/")
    }

    /**
     * Todas as partes de um arquivo dividido, em ordem, a partir de qualquer uma delas: `.part1.rar`, `.rar` + `.r00`, `.7z.001`, `.zip.001`.
     * Uma parte que falta é erro com o nome dela: sem isto a extração pararia no meio com "arquivo danificado".
     */
    fun volumes(file: File): List<File> {
        val dir = file.parentFile ?: return listOf(file)
        fun all(first: Int, name: (Int) -> String): List<File> {
            val have = dir.list().orEmpty().associateBy { it.lowercase() }; val out = ArrayList<File>(); var i = first
            while (true) { val real = have[name(i).lowercase()] ?: break; out += File(dir, real); i++ }
            val beyond = (i + 1..i + 60).any { name(it).lowercase() in have }
            if (out.isEmpty() || beyond) throw BridgeException("missing_volume", "Falta a parte «${name(i)}» deste arquivo dividido")
            return out
        }
        Regex("^(.*\\.part)(\\d+)(\\.rar)$", RegexOption.IGNORE_CASE).find(file.name)?.let { m -> val (a, n, z) = m.destructured; return all(1) { a + it.toString().padStart(n.length, '0') + z } }
        Regex("^(.*)\\.r(\\d\\d)$", RegexOption.IGNORE_CASE).find(file.name)?.let { m -> val first = File(dir, m.groupValues[1] + ".rar"); if (!first.isFile) throw BridgeException("missing_volume", "Falta a parte «${first.name}» deste arquivo dividido"); return volumes(first) }
        Regex("^(.*\\.)(\\d{3})$").find(file.name)?.let { m -> val (a, _) = m.destructured; return all(1) { a + it.toString().padStart(3, '0') } }
        if (file.name.endsWith(".rar", true)) { val base = file.name.dropLast(4); if (File(dir, "$base.r00").isFile || File(dir, "$base.R00").isFile) return listOf(file) + all(0) { "$base.r" + it.toString().padStart(2, '0') } }
        return listOf(file)
    }

    // ------------------------------------------------------------------ percorrer qualquer formato

    /** [entry] devolve se quer os bytes; [read] enche o buffer e devolve quantos leu, ou -1. */
    private interface Walk { fun entry(i: ArchiveItem, plain: Boolean): Boolean; fun data(b: ByteArray, n: Int); fun end() }

    private fun walk(file: File, password: String?, foreign: ForeignArchives?, keepGoing: () -> Boolean, mode: Int, w: Walk) {
        val parts = volumes(file); val joined = parts.size > 1 && !file.name.endsWith(".rar", true) && !Regex(".*\\.r\\d\\d", RegexOption.IGNORE_CASE).matches(file.name)
        if (joined) { // 7z e zip divididos são o arquivo cortado em pedaços
            val whole = File.createTempFile("partes", ".tmp", file.parentFile); try { whole.outputStream().buffered().use { o -> parts.forEach { p -> p.inputStream().use { i -> val b = ByteArray(256 * 1024); while (true) { live(keepGoing); val n = i.read(b); if (n < 0) break; o.write(b, 0, n) } } } }; walk(whole, file.name.dropLast(4), listOf(whole), password, foreign, keepGoing, mode, w) } finally { whole.delete() }
        } else walk(parts[0], file.name, parts, password, foreign, keepGoing, mode, w)
    }

    private fun live(keepGoing: () -> Boolean) { if (!keepGoing()) throw BridgeException("cancelled", "Cancelado") }

    private fun walk(file: File, name: String, parts: List<File>, password: String?, foreign: ForeignArchives?, keepGoing: () -> Boolean, mode: Int, w: Walk) {
        val buf = ByteArray(64 * 1024)
        fun pump(read: (ByteArray) -> Int) { while (true) { live(keepGoing); val n = read(buf); if (n < 0) break; if (n > 0) w.data(buf, n) }; w.end() }
        fun single(suffix: String, s: InputStream) = s.use { val base = name.let { n -> if (n.endsWith(suffix, true)) n.dropLast(suffix.length) else n }.ifEmpty { "conteudo" }; if (w.entry(ArchiveItem(base, -1, false), true)) pump { b -> it.read(b) } }
        fun tar(s: InputStream) = BufferedInputStream(s).use { val r = TarReader(it); while (true) { live(keepGoing); val e = r.next() ?: break; if (w.entry(ArchiveItem(e.name, e.size, e.isDirectory), e.isFile || e.isDirectory)) pump { b -> r.read(b) } }; if (mode != Libarchive.LIST) drainTar(it) { live(keepGoing) } }
        fun raw() = BufferedInputStream(FileInputStream(file), 64 * 1024)
        fun outside() = (foreign ?: throw BridgeException("unsupported_format", "Formato lido só no aparelho")).read(parts, mode, password, keepGoing, object : Libarchive.Reader {
            var want = false; var pos = 0L; val zero by lazy { ByteArray(64 * 1024) }
            override fun entry(e: Libarchive.Entry) { live(keepGoing); pos = 0; want = w.entry(ArchiveItem(e.name, e.size, e.isDir, e.encrypted, e.time * 1000), e.isFile || e.isDir) }
            override fun data(offset: Long, bytes: ByteArray, size: Int) {
                if (!want || size == 0) return
                if (offset < pos) throw IOException("os dados voltaram atrás")
                while (pos < offset) { val n = minOf(zero.size.toLong(), offset - pos).toInt(); w.data(zero, n); pos += n } // trecho vazio (arquivo esparso)
                w.data(bytes, size); pos += size
            }
            override fun end() { if (want) w.end(); want = false }
        })
        when (val f = detect(file)) {
            Format.ZIP -> {
                val info = org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(file).get().use { z -> z.entries.asSequence().filter { it.generalPurposeBit.usesEncryption() }.map { it.name to ZipAes.of(it) }.toList() }
                when {
                    info.isEmpty() -> ZipFile(file).use { z -> for (e in z.entries()) { live(keepGoing); if (w.entry(ArchiveItem(e.name, e.size, e.isDirectory, false, e.time.coerceAtLeast(0)), true)) CrcCheckedStream(z.getInputStream(e), e.crc, e.name).use { s -> pump { b -> s.read(b) } } } }
                    // o leitor do Java recusa o arquivo inteiro quando uma entrada tem senha
                    mode == Libarchive.LIST -> org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(file).get().use { z -> for (e in z.entries) { live(keepGoing); w.entry(ArchiveItem(e.name, e.size, e.isDirectory, e.generalPurposeBit.usesEncryption(), e.time.coerceAtLeast(0)), true) } }
                    password.isNullOrEmpty() -> throw BridgeException("password", "Este arquivo tem senha")
                    info.any { it.second != null } -> org.apache.commons.compress.archivers.zip.ZipFile.builder().setFile(file).get().use { z ->
                        for (e in z.entries) { live(keepGoing); val aes = ZipAes.of(e); if (e.generalPurposeBit.usesEncryption() && aes == null) throw BridgeException("unsupported_encryption", "Este zip mistura dois tipos de senha"); if (w.entry(ArchiveItem(e.name, e.size, e.isDirectory, aes != null, e.time.coerceAtLeast(0)), !e.isUnixSymlink)) (if (aes == null) CrcCheckedStream(z.getInputStream(e), e.crc, e.name) else aes.open(z.getRawInputStream(e), e.compressedSize, password)).use { s -> pump { b -> s.read(b) } } }
                    }
                    else -> outside() // ZipCrypto, a senha antiga do PKZIP
                }
            }
            Format.GZIP -> single(".gz", GZIPInputStream(raw())); Format.BZIP2 -> single(".bz2", BZip2CompressorInputStream(raw(), true)); Format.XZ -> single(".xz", XZCompressorInputStream(raw(), true, MEMORY_KB))
            Format.TAR -> tar(raw()); Format.TAR_GZ -> tar(GZIPInputStream(raw())); Format.TAR_BZ2 -> tar(BZip2CompressorInputStream(raw(), true)); Format.TAR_XZ -> tar(XZCompressorInputStream(raw(), true, MEMORY_KB))
            Format.SEVENZ -> SevenZFile.builder().setFile(file).setMaxMemoryLimitKiB(MEMORY_KB).apply { if (!password.isNullOrEmpty()) setPassword(password.toCharArray()) }.get().use { z ->
                if (mode == Libarchive.LIST) {
                    // a biblioteca só conhece a cifragem de um arquivo ao abrir o conteúdo dele: o primeiro com conteúdo responde por todos
                    val all = z.entries.toList(); val first = all.firstOrNull { it.hasStream() }
                    val secret = first != null && try { while (z.nextEntry != first) live(keepGoing); locked(first) } catch (_: org.apache.commons.compress.PasswordRequiredException) { true }
                    for (e in all) { live(keepGoing); w.entry(ArchiveItem(e.name ?: "?", e.size, e.isDirectory, secret && e.hasStream(), stamp(e)), true) }
                }
                else while (true) { live(keepGoing); val e = z.nextEntry ?: break; val link = e.hasWindowsAttributes && e.windowsAttributes ushr 16 and 0xF000 == 0xA000; if (e.isAntiItem) continue; if (w.entry(ArchiveItem(e.name ?: "?", e.size, e.isDirectory, locked(e), stamp(e)), !link)) pump { b -> z.read(b) } }
            }
            else -> { check(f.foreign); outside() }
        }
    }

    private fun locked(e: SevenZArchiveEntry) = runCatching { e.contentMethods?.any { it.method == org.apache.commons.compress.archivers.sevenz.SevenZMethod.AES256SHA256 } == true }.getOrDefault(false)
    private fun stamp(e: SevenZArchiveEntry) = if (e.hasLastModifiedDate) e.lastModifiedTime.toMillis() else 0L

    fun list(file: File, limits: ArchiveLimits, password: String? = null, foreign: ForeignArchives? = null, keepGoing: () -> Boolean = { true }): List<ArchiveItem> = wrap(password) {
        val out = ArrayList<ArchiveItem>()
        walk(file, password, foreign, keepGoing, Libarchive.LIST, object : Walk {
            override fun entry(i: ArchiveItem, plain: Boolean): Boolean { if (out.size >= limits.maxEntries) throw BridgeException("too_many_entries", "Mais de ${limits.maxEntries} entradas"); out += i; return false }
            override fun data(b: ByteArray, n: Int) {}
            override fun end() {}
        })
        out
    }

    /** Descompacta tudo sem gravar nada: as somas de verificação do formato dizem se o arquivo está inteiro. */
    fun test(file: File, limits: ArchiveLimits, password: String? = null, foreign: ForeignArchives? = null, keepGoing: () -> Boolean = { true }): ExtractResult = wrap(password) {
        var files = 0; var bytes = 0L; var entries = 0
        walk(file, password, foreign, keepGoing, Libarchive.EXTRACT, object : Walk {
            override fun entry(i: ArchiveItem, plain: Boolean): Boolean { if (++entries > limits.maxEntries) throw BridgeException("too_many_entries", "Mais de ${limits.maxEntries} entradas"); return plain && !i.isDir }
            override fun data(b: ByteArray, n: Int) { bytes += n; if (bytes > limits.maxBytes) throw BridgeException("too_large", "Conteúdo passa de ${limits.maxBytes / (1024 * 1024)} MB") }
            override fun end() { files++ }
        })
        ExtractResult(files, bytes, emptyList())
    }

    /**
     * Extrai para [dest] (criada se preciso). [overwrite] = false falha se um arquivo já existir. [only]: nomes de arquivos ou de pastas a extrair.
     * Tudo é montado numa pasta à parte e só vai para o lugar quando a leitura terminou inteira.
     */
    fun extract(file: File, dest: File, overwrite: Boolean, limits: ArchiveLimits, password: String? = null, only: Set<String>? = null, foreign: ForeignArchives? = null, progress: (Long) -> Unit = {}, keepGoing: () -> Boolean = { true }): ExtractResult = wrap(password) {
        val compressed = volumes(file).sumOf { it.length() }.coerceAtLeast(1) // uma parte que falta é dita antes de criar qualquer pasta
        val created = generateSequence(dest) { it.parentFile }.takeWhile { !it.exists() }.toList()
        if (!dest.isDirectory && !dest.mkdirs()) throw BridgeException("io_error", "Não foi possível criar o destino")
        val stage = File(dest, ".quil-extraindo-" + System.nanoTime()); if (!stage.mkdirs()) throw BridgeException("io_error", "Não foi possível criar o destino")
        val base = stage.canonicalFile; val skipped = ArrayList<String>(); val done = LinkedHashSet<String>(); val dirs = LinkedHashSet<String>(); val times = HashMap<String, Long>()
        var bytes = 0L; var entries = 0; var out: java.io.OutputStream? = null; var ok = false
        val wanted = only?.mapNotNull { safeName(it) }?.toSet()
        try {
            walk(file, password, foreign, keepGoing, Libarchive.EXTRACT, object : Walk {
                override fun entry(i: ArchiveItem, plain: Boolean): Boolean {
                    if (++entries > limits.maxEntries) throw BridgeException("too_many_entries", "Mais de ${limits.maxEntries} entradas")
                    val safe = safeName(i.name)
                    if (wanted != null && (safe == null || wanted.none { safe == it || safe.startsWith("$it/") })) return false
                    val t = safe?.let { File(base, it) }?.takeIf { it.canonicalPath.startsWith(base.path + File.separator) }
                    if (t == null || !plain) { skipped += i.name; return false } // caminhos que escapam, links e dispositivos
                    if (i.isDir) { t.mkdirs(); dirs += safe; return false }
                    if (t.isDirectory) throw BridgeException("bad_archive", "«$safe» aparece como arquivo e como pasta")
                    if (!done.add(safe)) { if (!overwrite) throw BridgeException("exists", "O arquivo repete «$safe»") }
                    if (!overwrite && File(dest, safe).exists()) throw BridgeException("exists", "Já existe: $safe")
                    if (File(dest, safe).isDirectory) throw BridgeException("exists", "Já existe uma pasta: $safe")
                    t.parentFile?.mkdirs(); out = t.outputStream().buffered(256 * 1024); if (i.time > 0) times[safe] = i.time
                    return true
                }
                override fun data(b: ByteArray, n: Int) {
                    bytes += n
                    if (bytes > limits.maxBytes) throw BridgeException("too_large", "Conteúdo extraído passa de ${limits.maxBytes / (1024 * 1024)} MB")
                    if (bytes > 100L * 1024 * 1024 && bytes / compressed > 200) throw BridgeException("zip_bomb", "Taxa de compressão suspeita")
                    out!!.write(b, 0, n); progress(bytes)
                }
                override fun end() { out?.close(); out = null }
            })
            live(keepGoing)
            place(stage, dest, done, dirs, times); ok = true
        } finally {
            runCatching { out?.close() }; stage.wipe(); if (!ok) created.forEach { it.delete() } // só as vazias que esta chamada criou
        }
        ExtractResult(done.size, bytes, skipped.take(100))
    }

    /** Troca de lugar por renomeação; se uma falhar, as anteriores voltam e o que havia no destino reaparece. */
    private fun place(stage: File, dest: File, files: Set<String>, dirs: Set<String>, times: Map<String, Long>) {
        val old = File(stage, ".quil-anterior"); val undo = ArrayList<() -> Unit>()
        try {
            for (d in dirs) File(dest, d).let { if (!it.isDirectory) { val made = generateSequence(it) { x -> x.parentFile }.takeWhile { x -> !x.exists() }.toList(); if (!it.mkdirs()) throw IOException("não foi possível criar «$d»"); undo += { made.forEach { x -> x.delete() } } } }
            for (name in files) {
                val from = File(stage, name); val to = File(dest, name); val made = generateSequence(to.parentFile) { it.parentFile }.takeWhile { !it.exists() }.toList()
                if (made.isNotEmpty()) { if (!to.parentFile!!.mkdirs()) throw IOException("não foi possível criar a pasta de «$name»"); undo += { made.forEach { it.delete() } } }
                if (to.exists()) { val keep = File(old, name); keep.parentFile?.mkdirs(); if (!to.renameTo(keep)) throw IOException("não foi possível substituir «$name»"); undo += { keep.renameTo(to) } }
                if (!from.renameTo(to)) throw IOException("não foi possível gravar «$name»")
                undo += { to.delete() }; times[name]?.let { to.setLastModified(it) }
            }
        } catch (e: IOException) { undo.asReversed().forEach { runCatching { it() } }; throw BridgeException("io_error", e.message ?: "Falha ao gravar") }
    }

    /** Compacta [sources] (arquivos ou pastas) em [out]. Os nomes internos começam no nome de cada origem. Senha só no 7z (AES-256). */
    fun create(sources: List<File>, out: File, format: String, limits: ArchiveLimits, password: String? = null, keepGoing: () -> Boolean = { true }): ExtractResult = wrap(null) {
        if (sources.isEmpty()) throw BridgeException("bad_args", "Nada para compactar")
        if (!password.isNullOrEmpty() && format != "7z") throw BridgeException("bad_args", "Senha só no formato 7z")
        val outPath = out.canonicalFile.path
        val items = ArrayList<Pair<String, File>>()
        var total = 0L
        for (src in sources) {
            if (!src.exists()) throw BridgeException("not_found", "Origem não existe: ${src.name}")
            val root = src.canonicalFile
            // um link para dentro da própria pasta vira uma cópia do que ele aponta; para fora não entra, e um que volta para uma pasta acima dele não é seguido
            fun inside(f: File): Boolean { val real = runCatching { f.canonicalFile.path }.getOrNull() ?: return false; return real == root.path || real.startsWith(root.path + File.separator) }
            fun loops(f: File): Boolean = f.isLink() && (f.absoluteFile.parentFile!!.canonicalFile.path + File.separator).startsWith(f.canonicalFile.path + File.separator)
            root.walkTopDown().onEnter { inside(it) && !loops(it) }.forEach { f ->
                if (!inside(f) || !f.exists() || loops(f) || f.canonicalFile.path == outPath) return@forEach
                val rel = if (f == root) root.name else root.name + "/" + f.relativeTo(root).invariantSeparatorsPath
                items += rel to f
                if (f.isFile) total += f.length()
                if (items.size > limits.maxEntries) throw BridgeException("too_many_entries", "Mais de ${limits.maxEntries} entradas")
                if (total > limits.maxBytes) throw BridgeException("too_large", "Mais de ${limits.maxBytes / (1024 * 1024)} MB")
            }
        }
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".part")
        var files = 0
        fun copy(f: File, write: (ByteArray, Int) -> Unit) = f.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { live(keepGoing); val n = i.read(b); if (n < 0) break; write(b, n) } }
        try {
            when (format) {
                "zip" -> ZipOutputStream(BufferedOutputStream(tmp.outputStream())).use { z ->
                    for ((name, f) in items) {
                        live(keepGoing)
                        z.putNextEntry(ZipEntry(if (f.isDirectory) "$name/" else name).apply { time = f.lastModified() })
                        if (f.isFile) { copy(f) { b, n -> z.write(b, 0, n) }; files++ }
                        z.closeEntry()
                    }
                }
                "tar", "tar.gz" -> BufferedOutputStream(tmp.outputStream()).let { if (format == "tar.gz") GZIPOutputStream(it) else it }.use { o ->
                    val w = TarWriter(o)
                    for ((name, f) in items) {
                        live(keepGoing)
                        if (f.isDirectory) w.directory(name, f.lastModified() / 1000)
                        else { f.inputStream().use { w.file(name, f.length(), f.lastModified() / 1000, it) }; files++ }
                    }
                    w.close()
                }
                "7z" -> (if (password.isNullOrEmpty()) SevenZOutputFile(tmp) else SevenZOutputFile(tmp, password.toCharArray())).use { z ->
                    for ((name, f) in items) {
                        live(keepGoing)
                        z.putArchiveEntry(z.createArchiveEntry(f, name)); if (f.isFile) { copy(f) { b, n -> z.write(b, 0, n) }; files++ }; z.closeArchiveEntry()
                    }
                }
                else -> throw BridgeException("bad_args", "format: zip, tar, tar.gz ou 7z")
            }
            if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        ExtractResult(files, total, emptyList())
    }

    private fun <T> wrap(password: String?, block: () -> T): T = try {
        block()
    } catch (e: org.apache.commons.compress.PasswordRequiredException) {
        throw BridgeException("password", "Este arquivo tem senha")
    } catch (e: ZipException) {
        throw BridgeException("bad_archive", e.message?.take(160) ?: "zip inválido")
    } catch (e: IOException) {
        if (!password.isNullOrEmpty()) throw BridgeException("password", "Senha incorreta ou arquivo danificado")
        throw BridgeException("bad_archive", e.message?.take(160) ?: "Arquivo corrompido")
    } catch (e: OutOfMemoryError) {
        throw BridgeException("too_large", "Este arquivo pede memória demais para ser aberto")
    } catch (e: IllegalArgumentException) { // nomes numa codificação que não existe
        throw BridgeException("bad_archive", "Nomes de arquivo ilegíveis (${e.message?.take(80)})")
    }
}
