package com.santiovox.quilproduction.exporter

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.manifest.PackageSignature
import com.santiovox.quilproduction.manifest.SignatureResult
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Exportar app limpo (V5 item 02): o app PARA DISTRIBUIR, sem nada do uso. Não é backup (backup leva dados, bancos, segredos).
 *
 * Regra de ouro: **lista positiva**. O arquivo sai SÓ do que veio no pacote instalado (`apps/<id>/www/`: manifesto, código,
 * ícones, assets e dependências incluídas). Não existe "copiar a pasta e tirar o que for dado": `data/`, `db/`, `versions/`,
 * cofres de segredos, prévia, logs, caches e o armazenamento do WebView (localStorage, IndexedDB, OPFS) ficam fora por construção,
 * porque nunca estão na lista. As permissões concedidas também não saem (quem importa decide de novo).
 *
 * O resultado é conferido antes de ser entregue: mesmos nomes, mesmos bytes (SHA-256 de cada arquivo) que a lista. A assinatura
 * (`quil.sig.json`) só segue junto se a verificação passar AGORA e a chave for a que o app já tinha: assinatura sobre bytes diferentes
 * dos assinados seria uma mentira.
 */
object CleanExport {
    /** Quanto mais é preciso ter livre além do tamanho dos arquivos (o zip pode não comprimir nada). */
    const val SPACE_MARGIN = 16L * 1024 * 1024
    private const val MAX_SCAN_FILE = 4L * 1024 * 1024
    private const val MAX_SCAN_TOTAL = 64L * 1024 * 1024
    private const val MAX_FINDINGS = 50

    class Cancelled : RuntimeException("Exportação cancelada.")
    class NotEnoughSpace(val needed: Long, val free: Long) : IOException("Sem espaço para exportar: precisa de ${needed / 1024 / 1024} MB livres e há ${free / 1024 / 1024} MB.")

    enum class SignatureState { NONE, KEPT, DROPPED }

    /** Um arquivo da lista positiva: caminho relativo ao pacote (separador "/"), origem e tamanho. */
    class Item(val path: String, val file: File, val size: Long)

    class Plan(val app: AppEntity, val items: List<Item>, val single: Boolean, val fileName: String, val mime: String, val signature: SignatureState, val signatureNote: String?) {
        val rawBytes: Long get() = items.sumOf { it.size }
    }

    class External(val host: String, val files: List<String>)
    class SecretHit(val file: String, val line: Int, val kind: String)

    class Preview(
        val plan: Plan,
        /** Endereços http(s)/ws(s) citados no código: podem precisar de internet no destino. */
        val external: List<External>,
        /** Trechos que parecem segredo embutido (arquivo, linha, tipo). O valor NUNCA aparece aqui. */
        val secrets: List<SecretHit>,
        val licenseNotes: List<String>,
        /** O que NÃO vai, dito por extenso (a tela mostra). */
        val notIncluded: List<String>,
        val scanLimited: Boolean,
    )

    class Result(val file: File, val bytes: Long, val sha256: String, val entries: Int, val signature: SignatureState, val identicalToImport: Boolean)

    // ------------------------------------------------------------------ plano (lista positiva)

    fun plan(repo: AppRepository, app: AppEntity, asZip: Boolean = false): Plan {
        val www = repo.wwwDir(app.id)
        require(www.isDirectory) { "Os arquivos deste app não estão no aparelho." }
        val all = listFiles(www)
        // HTML único só quando o pacote instalado É um HTML único; qualquer arquivo a mais vai junto num pacote (nada some em silêncio)
        val single = !app.isBundle && all.size == 1 && all[0].path == "index.html"
        require(all.isNotEmpty()) { "O pacote instalado está vazio." }
        var signature = SignatureState.NONE
        var note: String? = null
        val items = all.filter { it.path != PackageSignature.FILE }.toMutableList()
        val sig = all.firstOrNull { it.path == PackageSignature.FILE }
        if (sig != null) {
            when (val v = PackageSignature.verify(www, app.manifestId, app.version)) {
                is SignatureResult.Valid -> if (app.signer.isNotEmpty() && v.fingerprint == app.signer) {
                    items += sig
                    signature = SignatureState.KEPT
                    note = "A assinatura de ${v.fingerprint.take(23)}… confere com os arquivos e vai junto."
                } else {
                    signature = SignatureState.DROPPED
                    note = "A assinatura foi retirada: a chave não é a registrada para este app."
                }
                is SignatureResult.Invalid -> { signature = SignatureState.DROPPED; note = "A assinatura foi retirada: ${v.reason}. Assinatura só vale sobre os mesmos bytes que o autor assinou." }
                SignatureResult.Unsigned -> Unit
            }
        }
        val sorted = items.sortedBy { it.path }
        val slug = slug(app.name)
        val ver = app.version.filter { it.isLetterOrDigit() || it in "._+-" }.ifEmpty { "sem-versao" }
        return if (single) Plan(app, sorted, true, "$slug-$ver.html", "text/html", signature, note)
        else if (asZip) Plan(app, sorted, false, "$slug-$ver.zip", "application/zip", signature, note)
        else Plan(app, sorted, false, "$slug-$ver.quil", "application/octet-stream", signature, note)
    }

    private fun slug(name: String): String {
        val s = name.lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").replace(Regex("-{2,}"), "-").trim('-').take(40)
        return s.ifEmpty { "app" }
    }

    /** Só arquivos comuns, sem seguir link simbólico; caminho relativo com "/". */
    private fun listFiles(root: File): List<Item> {
        val out = ArrayList<Item>()
        val base = root.toPath()
        Files.walk(base).use { stream ->
            stream.forEach { p ->
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    val rel = base.relativize(p).toString().replace(File.separatorChar, '/')
                    out += Item(rel, p.toFile(), Files.size(p))
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------------ prévia (tamanho, itens externos, segredos)

    fun preview(repo: AppRepository, app: AppEntity, asZip: Boolean = false): Preview {
        val plan = plan(repo, app, asZip)
        val ext = LinkedHashMap<String, MutableList<String>>()
        val secrets = ArrayList<SecretHit>()
        var scanned = 0L
        var limited = false
        for (item in plan.items) {
            if (!isText(item.path)) continue
            if (item.size > MAX_SCAN_FILE || scanned + item.size > MAX_SCAN_TOTAL) { limited = true; continue }
            scanned += item.size
            val text = runCatching { item.file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            for (host in hostsIn(text, app.id)) ext.getOrPut(host) { ArrayList() }.let { if (item.path !in it) it += item.path }
            if (secrets.size < MAX_FINDINGS) secrets += SecretScan.find(text, item.path).take(MAX_FINDINGS - secrets.size)
        }
        // cada dependência vem como "nome versão · licença · conferido" (licença e "conferido" são opcionais)
        val licenseNotes = app.dependencies.sorted().mapNotNull { d ->
            val license = d.split(" · ").drop(1).firstOrNull { it != "conferido" }
            when {
                license == null -> "$d: sem licença declarada; confira se pode ser redistribuída."
                PROPRIETARY.containsMatchIn(license) -> "$d: licença que pode proibir redistribuição; confira."
                else -> null
            }
        }
        val notIncluded = listOf(
            "arquivos e bancos que o app criou (Quil.fs, Quil.sql), localStorage, IndexedDB, OPFS e caches",
            "senhas, chaves e tokens (cofre do app e contas conectadas)",
            "registros de erro, atividade e notas de diagnóstico; relatórios de limitações já ingeridos",
            "permissões concedidas (quem importar decide de novo)",
            "versões anteriores guardadas e a imagem de prévia",
        )
        return Preview(plan, ext.map { External(it.key, it.value) }.sortedBy { it.host }, secrets, licenseNotes, notIncluded, limited)
    }

    private val TEXT_EXT = setOf("html", "htm", "js", "mjs", "cjs", "css", "json", "svg", "xml", "txt", "md", "webmanifest", "ts", "py", "sh", "lua", "pl", "rb", "php", "c", "h", "cpp", "go", "rs", "sql", "csv", "yaml", "yml", "toml", "ini", "env")
    private fun isText(path: String) = path.substringAfterLast('.', "").lowercase() in TEXT_EXT
    private val PROPRIETARY = Regex("(?i)proprietary|propriet|commercial|all rights reserved|CC-BY-NC|sem licen")

    /** Endereços que não pedem rede por si: espaços de nome e o próprio host virtual do app. */
    private val QUIET_HOSTS = setOf("www.w3.org", "w3.org", "schemas.microsoft.com", "ns.adobe.com", "purl.org", "xmlns.com", "www.apple.com", "localhost", "127.0.0.1", "0.0.0.0", "example.com", "www.example.com")
    private val URL = Regex("(?i)\\b(?:https?|wss?)://([a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?)(?::\\d{1,5})?")

    internal fun hostsIn(text: String, appId: String): Set<String> =
        URL.findAll(text).map { it.groupValues[1].lowercase() }.filter { it !in QUIET_HOSTS && !it.endsWith(".invalid") && it != appId && "." in it }.toSortedSet()

    // ------------------------------------------------------------------ montar

    /**
     * Escreve o app limpo em [out] e confere o resultado. Cancelável ([cancelled]) e com checagem de espaço ([freeSpace]) ANTES de
     * gravar; em qualquer falha não fica arquivo parcial.
     */
    fun build(
        repo: AppRepository, app: AppEntity, out: File,
        cancelled: () -> Boolean = { false },
        freeSpace: () -> Long = { (out.absoluteFile.parentFile ?: out.absoluteFile).also { it.mkdirs() }.usableSpace },
        asZip: Boolean = false,
    ): Result {
        val plan = plan(repo, app, asZip)
        val needed = plan.rawBytes + SPACE_MARGIN
        val free = freeSpace()
        if (free < needed) throw NotEnoughSpace(needed, free)
        out.absoluteFile.parentFile?.mkdirs()
        val part = File(out.path + ".part")
        part.delete()
        try {
            val hashes = HashMap<String, String>()
            if (plan.single) {
                val item = plan.items.single { it.path == "index.html" }
                part.outputStream().use { o -> hashes[item.path] = copyHashing(item.file, o, cancelled) }
            } else {
                ZipOutputStream(part.outputStream().buffered(64 * 1024)).use { z ->
                    z.setLevel(Deflater.BEST_COMPRESSION)
                    val fixed = fixedTime()
                    for (item in plan.items) {
                        if (cancelled()) throw Cancelled()
                        z.putNextEntry(ZipEntry(item.path).also { it.time = fixed })
                        hashes[item.path] = copyHashing(item.file, z, cancelled)
                        z.closeEntry()
                    }
                }
            }
            if (cancelled()) throw Cancelled()
            verify(plan, part, hashes)
            out.delete()
            if (!part.renameTo(out)) { part.copyTo(out, overwrite = true); part.delete() }
            val sha = sha256(out)
            return Result(out, out.length(), sha, plan.items.size, plan.signature, plan.single && sha == app.sha256)
        } catch (t: Throwable) {
            part.delete()
            if (t !is Cancelled) out.delete()
            throw t
        }
    }

    /** 1980-01-01 00:00 no fuso local: o mesmo texto (DOS) em qualquer fuso, então o mesmo app dá sempre os mesmos bytes. */
    private fun fixedTime(): Long = java.util.GregorianCalendar(1980, java.util.Calendar.JANUARY, 1, 0, 0, 0).timeInMillis

    private fun copyHashing(src: File, out: OutputStream, cancelled: () -> Boolean): String {
        val d = MessageDigest.getInstance("SHA-256")
        src.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) throw Cancelled()
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
                out.write(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** O que saiu tem de ser, nome a nome e byte a byte, a lista positiva. Nada a mais, nada a menos. */
    private fun verify(plan: Plan, file: File, expected: Map<String, String>) {
        if (plan.single) {
            check(sha256(file) == expected.getValue("index.html")) { "A conferência do arquivo exportado falhou." }
            return
        }
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            check(names.size == expected.size && names.toSet() == expected.keys) { "A conferência falhou: a lista de arquivos exportados não é a do pacote." }
            for (e in zip.entries()) {
                val d = MessageDigest.getInstance("SHA-256")
                zip.getInputStream(e).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
                }
                check(d.digest().joinToString("") { "%02x".format(it) } == expected.getValue(e.name)) { "A conferência falhou em ${e.name}." }
            }
        }
    }

    fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Copia um arquivo já montado para [dest] (documento escolhido pelo usuário). Quando a cópia falha (falta de espaço, cartão
     * removido), devolve o erro e o chamador apaga o documento parcial; o arquivo de origem não é tocado.
     */
    fun copyTo(src: File, dest: OutputStream, cancelled: () -> Boolean = { false }): Long {
        var total = 0L
        src.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) throw Cancelled()
                val n = input.read(buf)
                if (n < 0) break
                dest.write(buf, 0, n)
                total += n
            }
        }
        dest.flush()
        return total
    }
}

/**
 * Procura segredos embutidos no código do app. Só padrões de alta precisão (uma variável chamada "token" que recebe outra variável
 * não é segredo); o resultado diz ONDE e QUE TIPO, nunca o valor.
 */
object SecretScan {
    private class Rule(val kind: String, val regex: Regex, val needsLiteral: Boolean = false)

    private val RULES = listOf(
        Rule("chave privada", Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----")),
        Rule("chave de serviço conhecida", Regex("\\b(?:sk-[A-Za-z0-9_-]{16,}|sk-ant-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[abprs]-[A-Za-z0-9-]{10,}|glpat-[A-Za-z0-9_-]{20,})\\b")),
        Rule("JWT", Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}")),
        Rule("usuário e senha numa URL", Regex("(?i)\\b[a-z][a-z0-9+.-]*://[^/\\s:@'\"]+:[^/\\s@'\"]{3,}@")),
        Rule("cabeçalho Authorization com valor", Regex("(?i)authorization[\"']?\\s*[:=]\\s*[\"']?(?:bearer|basic|token)\\s+[A-Za-z0-9\\-._~+/]{12,}=*")),
        Rule(
            "senha, chave ou token escrito no código",
            Regex("(?i)\\b(?:api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|client[_-]?secret|secret|password|passwd|senha|private[_-]?key|token)[\"']?\\s*[:=]\\s*[\"']([^\"'\\s]{8,})[\"']"),
            needsLiteral = true,
        ),
    )

    /** Valores que são claramente exemplo ou referência, não segredo. */
    private val PLACEHOLDER = Regex("(?i)^(?:x{4,}|\\*{4,}|your[-_a-z]*|seu[-_a-z]*|exemplo|example|changeme|change[-_]me|placeholder|<.*>|\\$\\{.*\\}|%\\w+%|\\{\\{.*\\}\\}|process\\.env.*|null|undefined|0{6,}|1234567+8?|a{6,})$")

    fun find(text: String, file: String): List<CleanExport.SecretHit> {
        val hits = ArrayList<CleanExport.SecretHit>()
        // posição de cada início de linha para converter índice em número de linha sem varrer o texto várias vezes
        val starts = ArrayList<Int>().apply { add(0) }
        text.forEachIndexed { i, c -> if (c == '\n') starts.add(i + 1) }
        fun lineOf(pos: Int): Int {
            var lo = 0; var hi = starts.size - 1
            while (lo < hi) { val mid = (lo + hi + 1) ushr 1; if (starts[mid] <= pos) lo = mid else hi = mid - 1 }
            return lo + 1
        }
        for (r in RULES) {
            for (m in r.regex.findAll(text)) {
                if (r.needsLiteral && PLACEHOLDER.matches(m.groupValues[1])) continue
                hits += CleanExport.SecretHit(file, lineOf(m.range.first), r.kind)
                if (hits.size >= 200) return hits.distinctBy { it.line to it.kind }
            }
        }
        return hits.distinctBy { it.line to it.kind }.sortedBy { it.line }
    }
}
