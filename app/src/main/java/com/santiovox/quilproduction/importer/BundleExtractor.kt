package com.santiovox.quilproduction.importer

import com.santiovox.quilproduction.data.freeBytes
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import com.santiovox.quilproduction.runtime.wipe

/**
 * Extrai um pacote .quil / .zip (vários arquivos) para uma pasta de quarentena, SEM confiar no arquivo:
 *  - zip-slip: nome com `..`, caminho absoluto, `C:`, byte nulo -> o pacote inteiro é recusado;
 *  - bomba de descompressão: limites de entradas, de bytes por arquivo e de bytes no total, contados no que
 *    REALMENTE sai da descompressão (o tamanho declarado no zip pode mentir);
 *  - espaço em disco: confere o livre durante a extração;
 *  - nomes duplicados (inclusive só na caixa): recusados, para o conteúdo não depender da ordem;
 *  - lixo de sistema (__MACOSX, .DS_Store, Thumbs.db) é ignorado.
 * Os links simbólicos de um zip nunca são criados (todo arquivo é gravado como arquivo comum).
 */
object BundleExtractor {
    class Limits(
        val maxEntries: Int = 20_000,
        val maxTotalBytes: Long = 1L shl 30,
        val maxFileBytes: Long = 512L shl 20,
        val maxDepth: Int = 32,
        val minFreeBytes: Long = 128L shl 20,
    )

    class Result(val files: Int, val totalBytes: Long, val warnings: List<String>)

    open class BundleException(message: String) : Exception(message)

    /** O pacote tem senha: quem importa pode digitá-la e tentar de novo. */
    class PasswordException(message: String) : BundleException(message)

    /** Começa com a assinatura de um zip (arquivo local ou zip vazio)? */
    fun looksLikeZip(file: File): Boolean = try {
        file.inputStream().use { i ->
            val b = ByteArray(4)
            i.read(b) == 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() &&
                ((b[2].toInt() == 3 && b[3].toInt() == 4) || (b[2].toInt() == 5 && b[3].toInt() == 6))
        }
    } catch (_: IOException) {
        false
    }

    /**
     * Devolve o nome normalizado ("a/b/c.js"), null se é lixo a ignorar, ou lança BundleException se é perigoso.
     * Entradas de diretório terminam com "/".
     */
    fun safeName(raw: String): String? {
        if (raw.contains('\u0000')) throw BundleException("O pacote tem um nome de arquivo inválido (byte nulo).")
        var n = raw.replace('\\', '/')
        while (n.startsWith("./")) n = n.substring(2)
        if (n.isEmpty()) return null
        if (n.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(n)) {
            throw BundleException("O pacote tem um caminho absoluto («$raw»). Pacote recusado por segurança.")
        }
        val isDir = n.endsWith("/")
        val parts = n.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        if (parts.any { it == ".." }) throw BundleException("O pacote tenta sair da própria pasta («$raw»). Pacote recusado por segurança.")
        if (parts.first() == "__MACOSX" || parts.last() == ".DS_Store" || parts.last().equals("Thumbs.db", true)) return null
        if (parts.any { it.length > 200 } || parts.sumOf { it.length + 1 } > 600) throw BundleException("Nome de arquivo longo demais no pacote («${raw.take(60)}…»).")
        if (parts.any { p -> p.any { it.isISOControl() } }) throw BundleException("O pacote tem um nome de arquivo com caracteres de controle.")
        return parts.joinToString("/") + if (isDir) "/" else ""
    }

    /**
     * Onde os arquivos extraídos são gravados, com todas as defesas num lugar só (zip, 7z e tar usam o mesmo). Um erro apaga a pasta inteira.
     */
    internal class Sink(private val dest: File, private val limits: Limits) {
        private val base: File = dest.also { it.mkdirs() }.canonicalFile
        private val seen = HashSet<String>()
        private val warnings = mutableListOf<String>()
        private val buf = ByteArray(64 * 1024)
        private var files = 0
        private var total = 0L
        private var entries = 0

        private fun target(raw: String, directory: Boolean): Pair<String, File>? {
            if (++entries > limits.maxEntries) throw BundleException("Arquivos demais no pacote (máximo ${limits.maxEntries}).")
            val name = safeName(raw) ?: return null
            if (name.count { it == '/' } > limits.maxDepth) throw BundleException("Pastas aninhadas demais no pacote.")
            val plain = name.trimEnd('/')
            if (!seen.add(plain.lowercase())) {
                if (directory) return null // tar repete pastas: não é ambíguo
                throw BundleException("O pacote repete o arquivo «$plain» (ambíguo). Pacote recusado.")
            }
            val target = File(base, plain).canonicalFile
            if (target.path != base.path && !target.path.startsWith(base.path + File.separator)) {
                throw BundleException("O pacote tenta escrever fora da própria pasta. Pacote recusado por segurança.")
            }
            return name to target
        }

        fun directory(raw: String) {
            target(raw, directory = true)?.second?.mkdirs()
        }

        /** Um arquivo que está sendo gravado; os limites valem para o que de fato chega. */
        inner class Out(private val name: String, target: File) : java.io.Closeable {
            private val os = target.outputStream().buffered()
            private var fileBytes = 0L
            fun write(b: ByteArray, n: Int) {
                fileBytes += n
                total += n
                if (fileBytes > limits.maxFileBytes) throw BundleException("«${name}» é grande demais (máx. ${limits.maxFileBytes shr 20} MB por arquivo).")
                if (total > limits.maxTotalBytes) throw BundleException("O pacote descompactado passa de ${limits.maxTotalBytes shr 20} MB (possível bomba de compressão).")
                os.write(b, 0, n)
            }
            override fun close() {
                os.close()
                if (dest.freeBytes < limits.minFreeBytes) throw BundleException("Pouco espaço livre no aparelho para extrair o pacote.")
                files++
            }
        }

        /** null: é lixo do sistema ou uma pasta, não há o que gravar. */
        fun open(raw: String): Out? {
            val (name, target) = target(raw, directory = false) ?: return null
            if (name.endsWith("/")) { target.mkdirs(); return null }
            target.parentFile?.let { p -> if (!p.isDirectory && !p.mkdirs()) throw BundleException("Não foi possível criar a pasta de «$name».") }
            return Out(name, target)
        }

        /** [read] enche o buffer e devolve quantos bytes leu, ou -1 no fim. */
        fun file(raw: String, read: (ByteArray) -> Int) {
            open(raw)?.use { o -> while (true) { val n = read(buf); if (n < 0) break; o.write(buf, n) } }
        }

        fun finishOrDelete(work: () -> Unit): Result {
            try {
                work()
                if (files == 0) throw BundleException("O pacote está vazio.")
                if (flattenSingleTopFolder(base)) warnings += "o conteúdo estava dentro de uma pasta única; ela foi removida"
                return Result(files, total, warnings)
            } catch (e: BundleException) {
                dest.wipe()
                throw e
            } catch (e: java.util.zip.ZipException) {
                dest.wipe()
                throw if (e.message.orEmpty().contains("encrypt", true)) PasswordException("O pacote está protegido por senha.") else BundleException("Pacote zip corrompido: ${e.message}")
            } catch (e: com.santiovox.quilproduction.runtime.BridgeException) { // o leitor isolado de RAR, CAB e LHA
                dest.wipe()
                throw if (e.code == "password") PasswordException("O pacote está protegido por senha.") else BundleException(e.message ?: "Falha ao extrair o pacote.")
            } catch (e: IOException) {
                dest.wipe()
                throw if (e.javaClass.simpleName.contains("Password")) PasswordException("O pacote está protegido por senha.") else BundleException("Falha ao extrair o pacote: ${e.message}")
            }
        }
    }

    /** Codificações de nomes tentadas quando o zip não é UTF-8: a do Explorer em português, a original do PKZIP e a japonesa. */
    private val NAME_CHARSETS = listOf("UTF-8", "IBM850", "IBM437", "Shift_JIS", "ISO-8859-1")

    fun extract(zip: File, dest: File, limits: Limits = Limits()): Result {
        var last: IllegalArgumentException? = null
        for (name in NAME_CHARSETS) {
            val charset = runCatching { java.nio.charset.Charset.forName(name) }.getOrNull() ?: continue
            try {
                val r = extract(zip, dest, limits, charset)
                return if (name == "UTF-8") r else Result(r.files, r.totalBytes, r.warnings + "nomes de arquivo lidos como $name (o zip não usa UTF-8)")
            } catch (e: IllegalArgumentException) { // nome que não existe nesta codificação
                dest.wipe()
                last = e
            }
        }
        throw BundleException("Nomes de arquivo do pacote com codificação inválida (${last?.message}).")
    }

    private fun extract(zip: File, dest: File, limits: Limits, charset: java.nio.charset.Charset): Result {
        val sink = Sink(dest, limits)
        return sink.finishOrDelete {
            ZipInputStream(zip.inputStream().buffered(), charset).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (e.isDirectory) sink.directory(e.name) else sink.file(e.name) { zin.read(it) }
                }
            }
        }
    }

    /** Se tudo está dentro de UMA pasta (zip feito pelo "Compactar pasta"), sobe o conteúdo para a raiz. */
    internal fun flattenSingleTopFolder(root: File): Boolean {
        val kids = root.listFiles() ?: return false
        if (kids.size != 1 || !kids[0].isDirectory) return false
        val only = kids[0]
        // Se a pasta única se chama como um recurso reservado do Quil, não mexe.
        val inner = only.listFiles() ?: return false
        val tmp = File(root, ".quil-flatten-" + System.nanoTime())
        if (!only.renameTo(tmp)) return false
        for (f in inner) {
            val moved = File(tmp, f.name)
            if (!moved.renameTo(File(root, f.name))) throw BundleException("Não foi possível reorganizar a pasta do pacote.")
        }
        tmp.wipe()
        return true
    }
}
