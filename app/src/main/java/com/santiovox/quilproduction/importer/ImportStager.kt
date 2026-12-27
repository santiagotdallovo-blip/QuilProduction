package com.santiovox.quilproduction.importer

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.InstallRequest
import com.santiovox.quilproduction.limitations.LimitationsScan
import com.santiovox.quilproduction.limitations.LimitationsScanner
import com.santiovox.quilproduction.manifest.Compatibility
import com.santiovox.quilproduction.manifest.DeviceEnv
import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.PackageSignature
import com.santiovox.quilproduction.manifest.SignatureResult
import com.santiovox.quilproduction.runtime.BridgeMethods
import com.santiovox.quilproduction.manifest.ManifestScanner
import com.santiovox.quilproduction.manifest.WebManifest
import com.santiovox.quilproduction.manifest.AppIntegration
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.Forge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.UUID
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.files

class ImportException(message: String) : Exception(message)

/** Mais de uma linguagem instalada abre este arquivo: quem importa escolhe (e pode guardar a escolha). */
class LanguageChoice(val extension: String, val options: List<Forge.Offer<AppIntegration.Language>>) : Exception("Escolha a linguagem")

/** O arquivo tem senha (ou a digitada não serviu): quem importa digita e a mesma importação é refeita com ela. Nada é guardado. */
class PasswordNeeded(val name: String, val wrong: Boolean) : Exception("Este arquivo tem senha")

/** Arquivo em quarentena: lido, validado e à espera da decisão do usuário. Nada foi instalado ainda. */
class StagedImport(
    val request: InstallRequest,
    val unknownPermissions: List<String>,
    val warnings: List<String>,
    /** App já instalado com o mesmo id de manifesto (ou mesmo nome de arquivo, se não houver manifesto). */
    val existing: AppEntity?,
    /** Motivos que impedem a instalação neste aparelho (requisitos do manifesto). */
    val blockers: List<String> = emptyList(),
    /** Veio de outro aparelho (`.quilcont`): dados e sessão que entram depois de instalar. */
    val incoming: Continuity.Incoming? = null,
) {
    /** Atualizar trocaria um app assinado por um sem assinatura, ou assinado por outra chave. */
    val signerChanged: Boolean get() = existing != null && existing.signer.isNotEmpty() && existing.signer != request.signer

    val identical: Boolean get() = if (incoming != null) incoming.relation == Continuity.Relation.SAME else existing != null && existing.sha256 == request.sha256
}

/**
 * Lê o arquivo escolhido para uma pasta de quarentena (cache), com limite de tamanho, e extrai
 * o manifesto. Nunca instala nada: quem instala é [AppRepository.install], só depois da aprovação.
 */
class ImportStager(private val context: Context, private val repo: AppRepository) {

    private val stagingDir: File
        get() = File(context.cacheDir, "staging").apply { mkdirs() }

    suspend fun stageUri(uri: Uri, password: String? = null): StagedImport = withContext(Dispatchers.IO) {
        rejectOwnPrivateFile(uri)
        stage(displayName(uri), password) {
            context.contentResolver.openInputStream(uri)
                ?: throw ImportException("Não foi possível abrir o arquivo.")
        }
    }

    /**
     * Arquivo montado pelo PRÓPRIO Quil (ex.: o pacote resultante de um .quilpatch). Passa por todas as conferências da
     * importação; só não tem a recusa de caminho privado do [stageUri], que existe para arquivos escolhidos pelo usuário.
     */
    internal suspend fun stageOwnFile(file: File, displayName: String?, password: String? = null): StagedImport = withContext(Dispatchers.IO) {
        stage(displayName, password) { file.inputStream() }
    }

    /** [pageOnly]: quem chama escreveu uma página (agente, migração); outro formato é erro, não um app que mostra o texto. */
    suspend fun stageText(text: String, pageOnly: Boolean = false): StagedImport = withContext(Dispatchers.IO) {
        if (pageOnly && !FormatSniffer.looksLikeHtml(text.take(64 * 1024).lowercase())) throw ImportException("O arquivo não parece ser uma página HTML.")
        stage(null) { ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)) }
    }

    fun discard(staged: StagedImport) {
        staged.request.stagedFile.delete()
        staged.request.stagedDir?.wipe()
        staged.incoming?.rest?.wipe()
    }

    fun purgeOld() {
        val limit = System.currentTimeMillis() - 60 * 60 * 1000L
        stagingDir.listFiles()?.filter { it.lastModified() < limit }?.forEach { it.wipe() }
    }

    // ------------------------------------------------------------------------------------------

    /** Vários arquivos escolhidos de uma vez viram um pacote só (a página e as imagens dela, um programa e os dados, uma coleção...). */
    suspend fun stageUris(uris: List<Uri>, password: String? = null): StagedImport {
        if (uris.size == 1) return stageUri(uris[0], password)
        return withContext(Dispatchers.IO) {
            purgeOld()
            if (uris.size > MAX_FILES) throw ImportException("Arquivos demais de uma vez (máximo $MAX_FILES). Compacte a pasta em .zip e importe o zip.")
            uris.forEach { rejectOwnPrivateFile(it) }
            val dir = File(stagingDir, UUID.randomUUID().toString() + ".d").apply { mkdirs() }
            guarded(dir) {
                val names = HashSet<String>()
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                uris.forEachIndexed { i, uri ->
                    val name = (runCatching { BundleExtractor.safeName(displayName(uri).orEmpty().replace('/', '_')) }.getOrNull() ?: "arquivo-${i + 1}")
                    if (!names.add(name.lowercase())) throw ImportException("Dois arquivos têm o mesmo nome («$name»). Compacte as pastas em .zip para mantê-las separadas.")
                    val (sha, size) = copyWithLimit({ context.contentResolver.openInputStream(uri) ?: throw ImportException("Não foi possível abrir «$name».") }, File(dir, name), MAX_BUNDLE_BYTES - total)
                    digest.update("$name:$sha\n".toByteArray())
                    total += size
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                split(dir)?.let { parts -> return@guarded stageSplit(dir, parts, sha, password) }
                finishBundle(dir, null, sha, "${uris.size} arquivos ${sha.take(4)}", BundleExtractor.Result(uris.size, total, emptyList()))
            }
        }
    }

    /**
     * Um jogo já copiado e conferido pelo instalador da biblioteca: [dir] tem os arquivos em `arquivo/` e vira um app que os abre. Não passa pela pasta
     * de quarentena (que é limpa depois de uma hora e tem limite de tamanho): quem conferiu cada arquivo foi o instalador.
     */
    internal suspend fun stageFolder(dir: File, title: String, id: String, main: String?): StagedImport = withContext(Dispatchers.IO) {
        val files = File(dir, Wrappers.FOLDER).files(); var n = 0; var bytes = 0L; val digest = MessageDigest.getInstance("SHA-256")
        files.sortedBy { it.path }.forEach { n++; bytes += it.length(); digest.update("${it.path}:${it.length()}:${it.lastModified()}\n".toByteArray()) }
        val w = Wrappers.wrap(dir, template(), id, title.filterNot { it.isISOControl() }.trim().take(40).ifEmpty { "Jogo" }, wanted = main)
        finishBundle(dir, null, digest.digest().joinToString("") { "%02x".format(it) }, title, BundleExtractor.Result(n, bytes, w.notes))
    }

    /** Os arquivos escolhidos são, todos eles, as partes de um só arquivo dividido? */
    private fun split(dir: File): List<File>? {
        val files = dir.listFiles()?.filter { it.isFile }.orEmpty(); if (files.none { Regex("(?i).*\\.(part\\d+\\.rar|r\\d\\d|\\d{3})").matches(it.name) }) return null
        val parts = try { Archives.volumes(files.minBy { it.name.lowercase() }) } catch (e: com.santiovox.quilproduction.runtime.BridgeException) { throw ImportException(e.message + ". Escolha todas as partes de uma vez.") }
        return parts.takeIf { it.size == files.size }
    }

    private suspend fun stageSplit(dir: File, parts: List<File>, sha: String, password: String?): StagedImport {
        val name = parts[0].name.replace(Regex("(?i)(\\.part\\d+)?\\.(rar|\\d{3})$"), ""); val out = File(stagingDir, UUID.randomUUID().toString() + ".d")
        return guarded(out) {
            if (FormatSniffer.sniff(parts[0], parts[0].name).lang == "rar") { val res = unpack(parts[0], "rar", name, out, password, parts); dir.wipe(); finishBundle(out, null, sha, name, res) }
            else { val whole = File(stagingDir, UUID.randomUUID().toString() + ".html"); guarded(whole) { whole.outputStream().buffered().use { o -> parts.forEach { p -> p.inputStream().use { it.copyTo(o) } } }; dir.wipe(); stageBundle(whole, sha, name, FormatSniffer.sniff(whole, name).let { if (it.kind == FormatSniffer.ZIP) "" else it.lang }, password) } }
        }
    }

    private fun unpack(file: File, format: String, displayName: String?, dir: File, password: String?, volumes: List<File> = listOf(file)): BundleExtractor.Result = try {
        when {
            format.isEmpty() && password == null -> BundleExtractor.extract(file, dir)
            else -> ArchiveUnpacker.extract(file, format.ifEmpty { "zip" }, displayName, dir, password = password, foreign = com.santiovox.quilproduction.runtime.ArchiveModule.foreign(context), volumes = volumes)
        }
    } catch (e: BundleExtractor.PasswordException) { throw PasswordNeeded(displayName.orEmpty().substringAfterLast('/').ifEmpty { "arquivo" }, password != null) }

    private suspend fun stage(displayName: String?, password: String? = null, open: () -> InputStream): StagedImport {
        purgeOld()
        val out = File(stagingDir, UUID.randomUUID().toString() + ".html")
        return guarded(out) {
            val (sha, size) = copyWithLimit(open, out, MAX_BUNDLE_BYTES)
            val format = FormatSniffer.sniff(out, displayName)
            if (format.kind == FormatSniffer.ZIP && Continuity.isPackage(out)) return@guarded stageContinuity(out, sha, displayName)
            language(displayName, format)?.let { lang -> return@guarded stageProgram(lang, out, sha, size, displayName) }
            when (format.kind) {
                FormatSniffer.ZIP, FormatSniffer.ARCHIVE -> stageBundle(out, sha, displayName, format.lang, password)
                FormatSniffer.MHTML -> {
                    val dir = File(stagingDir, UUID.randomUUID().toString() + ".d")
                    guarded(dir) {
                        val n = Mhtml.unpack(out, dir)
                        out.delete()
                        finishBundle(dir, null, sha, displayName, BundleExtractor.Result(n, size, listOf("página salva em MHTML, aberta sem internet")))
                    }
                }
                FormatSniffer.HTML -> stageHtml(out, sha, size, displayName)
                "windows" -> if (ArchiveUnpacker.zipInsideExe(out)) stageBundle(out, sha, displayName, "exe-zip") else {
                    val dir = File(stagingDir, UUID.randomUUID().toString() + ".d")
                    guarded(dir) { wrapFile(dir, out, sha, size, displayName, format) }
                }
                "report", FormatSniffer.UNKNOWN -> throw ImportException(Wrappers.explain(format))
                else -> {
                    val dir = File(stagingDir, UUID.randomUUID().toString() + ".d")
                    guarded(dir) { wrapFile(dir, out, sha, size, displayName, format) }
                }
            }
        }
    }

    /** Um app em uso vindo de outro aparelho: o app passa pela mesma conferência de qualquer importação; os dados esperam a decisão do usuário. */
    private suspend fun stageContinuity(zip: File, sha: String, displayName: String?): StagedImport {
        val dir = File(stagingDir, UUID.randomUUID().toString() + ".d"); val rest = File(dir.path + "ados")
        try {
            return guarded(dir) {
                val head = Continuity.unpack(zip, dir, rest)
                val s = finishBundle(dir, zip, sha, displayName, BundleExtractor.Result(dir.files().count(), dir.files().sumOf { it.length() }, emptyList()))
                val inc = Continuity.incoming(context, head, rest, s.request.declaredPermissions)
                // só o MESMO projeto pode ser atualizado por ele: outro app com o mesmo id de manifesto não tem os dados trocados
                StagedImport(s.request, s.unknownPermissions, s.warnings, inc.local, s.blockers, inc)
            }
        } catch (e: Throwable) {
            rest.wipe()
            throw if (e is com.santiovox.quilproduction.runtime.BridgeException) ImportException(e.message ?: "Pacote inválido.") else e
        }
    }

    /** Linguagem criada depois do Quil (ver [Forge]) que abre esta extensão. Uma extensão que o Quil já conhece só muda de dono se o usuário escolheu. */
    private suspend fun language(displayName: String?, format: FormatSniffer.Format): Forge.Offer<AppIntegration.Language>? {
        val ext = displayName.orEmpty().substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val m = Forge.match(context, ext)
        m.chosen?.let { return it }
        if (m.options.isEmpty() || format.kind !in setOf("text", FormatSniffer.UNKNOWN)) return null
        return m.options.singleOrNull() ?: throw LanguageChoice(ext, m.options)
    }

    private suspend fun stageProgram(lang: Forge.Offer<AppIntegration.Language>, file: File, sha: String, size: Long, displayName: String?): StagedImport {
        val l = lang.what
        val name = displayName.orEmpty().substringAfterLast('/').ifEmpty { "programa.${l.extensions.first()}" }
        val www = repo.wwwDir(lang.app.id)
        try {
            val compiler = Forge.read(www, lang.app.entry, l.compiler)
            val library = if (l.library.isEmpty()) "" else Forge.read(www, lang.app.entry, l.library)
            utf16ToUtf8(file)
            val built = Forge.compile(context, compiler, file.readText(Charsets.UTF_8), name)
            if (built.errors.isNotEmpty()) throw ImportException("$name não foi compilado (${l.name} ${l.version}):\n" + built.errors.take(8).joinToString("\n") { "• " + built.explain(it) })
            val dir = File(stagingDir, UUID.randomUUID().toString() + ".d").apply { mkdirs() }
            return guarded(dir) {
                Forge.project(context, dir, lang, compiler, library, name, built, fallbackId(displayName, sha), title(displayName, "Programa em ${l.name}"))
                val source = File(dir, "fonte/" + (runCatching { BundleExtractor.safeName(name) }.getOrNull() ?: "programa.${l.extensions.first()}")).apply { parentFile?.mkdirs() }
                if (!file.renameTo(source)) { file.copyTo(source); file.delete() }
                val notes = listOf("programa em ${l.name} ${l.version}, do app «${lang.app.name}»: o compilador vai junto e o app funciona sem ele") +
                    (0 until built.diagnostics.length()).map { "aviso, " + built.explain(built.diagnostics.getJSONObject(it)) }.take(10)
                finishBundle(dir, null, sha, displayName, BundleExtractor.Result(dir.files().count(), size, notes))
            }
        } catch (e: com.santiovox.quilproduction.runtime.BridgeException) { throw ImportException("$name não foi compilado (${l.name} ${l.version}). ${e.message}") }
    }

    /** Um arquivo só que não é página: vira um app que o abre (ver [Wrappers]). */
    private suspend fun wrapFile(dir: File, file: File, sha: String, size: Long, displayName: String?, format: FormatSniffer.Format): StagedImport {
        val name = runCatching { BundleExtractor.safeName(displayName.orEmpty().substringAfterLast('/')) }.getOrNull()?.takeIf { it.isNotEmpty() && !it.endsWith("/") }
            ?: ("arquivo" + when (format.kind) { "batch" -> ".bat"; "code" -> when (format.lang) { "python" -> ".py"; "bash" -> ".sh"; else -> ".js" }; "json" -> ".json"; "windows" -> if (format.details["Tipo"] == "instalador") ".msi" else ".exe"; "dos" -> if ("COM" in format.label) ".com" else ".exe"; else -> ".txt" })
        val target = File(dir, Wrappers.FOLDER + "/" + name).apply { parentFile?.mkdirs() }
        if (!file.renameTo(target)) { file.copyTo(target); file.delete() }
        val w = Wrappers.wrap(dir, template(), fallbackId(displayName, sha), title(displayName, format.label), name to format)
        return finishBundle(dir, null, sha, displayName, BundleExtractor.Result(1, size, w.notes))
    }

    private fun template() = context.assets.open("abridor/index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun title(displayName: String?, fallback: String): String =
        displayName?.substringAfterLast('/')?.substringBeforeLast('.')?.replace(Regex("[_\\-]+"), " ")?.filterNot { it.isISOControl() }?.trim()?.take(40)?.ifEmpty { null } ?: fallback.take(40)

    /** Apaga a quarentena e traduz os erros de leitura num só lugar. */
    private inline fun guarded(file: File, block: () -> StagedImport): StagedImport = try {
        block()
    } catch (e: Throwable) {
        file.wipe()
        throw when (e) {
            is ImportException, is LanguageChoice, is PasswordNeeded -> e
            is BundleExtractor.BundleException -> ImportException(e.message ?: "Pacote inválido.")
            is SecurityException -> ImportException("Sem permissão para ler este arquivo. Use o botão Importar e escolha o arquivo pelo seletor do Android.")
            is FileNotFoundException -> ImportException("Arquivo não encontrado ou sem permissão de leitura.")
            is IOException -> ImportException("Falha ao ler o arquivo: ${e.message}")
            is OutOfMemoryError -> ImportException("Memória insuficiente para processar este arquivo.")
            else -> e
        }
    }

    private suspend fun stageHtml(out: File, sha: String, size: Long, displayName: String?): StagedImport {
            if (size > MAX_HTML_BYTES) {
                throw ImportException("Arquivo HTML grande demais (máximo ${MAX_HTML_BYTES / 1024 / 1024} MB). Para apps maiores, empacote como .quil (zip).")
            }
            utf16ToUtf8(out)
            val utf8 = Utf8.isValid(out)

            val scan = ManifestScanner.scan(out)
            val manifest = when (scan) {
                is ManifestScan.Invalid -> throw ImportException("Manifesto quil+json inválido: ${scan.reason}")
                is ManifestScan.Absent -> null
                is ManifestScan.Found -> scan.manifest
            }

            val legacy = manifest?.legacy ?: (manifest == null && LegacySite.looksOld(out))
            val name = manifest?.name ?: fallbackName(out, displayName)
            val manifestId = manifest?.id ?: fallbackId(displayName, sha)
            val iconPng = manifest?.iconBytes?.let { sanitizeIcon(it) }
            val report = manifest?.let { Compatibility.check(it, deviceEnv()) }
            // Metadado opcional lido como texto: nunca executa, nunca muda permissões, nunca impede a instalação.
            val limitations = runCatching { LimitationsScanner.scanHtml(out) }.getOrElse { LimitationsScan.Invalid("limitações", "falha ao ler o relatório: ${it.message}") }
            val warnings = buildList {
                report?.let { addAll(it.warnings) }
                manifest?.warnings?.let { addAll(it) }
                addAll(limitationsNotice(limitations))
                addAll(com.santiovox.quilproduction.nexus.NexusPreview.notice(out, null))
                if (manifest?.iconBytes != null && iconPng == null) add("ícone ignorado: imagem inválida")
                if (!utf8) add("o arquivo não é UTF-8 válido; o texto depende do <meta charset>")
                if (legacy) add(LegacySite.NOTICE)
            }
            val request = InstallRequest(
                stagedFile = out,
                manifestId = manifestId,
                name = name,
                version = manifest?.version ?: "-",
                description = manifest?.description ?: "",
                hasManifest = manifest != null,
                iconPng = iconPng,
                declaredPermissions = manifest?.permissions ?: emptyList(),
                sha256 = sha,
                sizeBytes = size,
                utf8 = utf8,
                developer = manifest?.developer ?: "",
                runtimes = manifest?.runtimes?.toSet().orEmpty(),
                dependencies = manifest?.dependencies?.map { describe(it) }?.toSet().orEmpty(),
                limitations = limitations,
                declaredCreatedAt = manifest?.createdAt ?: 0,
                declaredDisplay = manifest?.display.orEmpty(),
                declaredZoom = manifest?.zoom.orEmpty(),
                legacy = legacy,
                threads = manifest?.threads == true,
                integration = manifest?.integration?.toJson().orEmpty(),
            )
            return StagedImport(request, manifest?.unknownPermissions ?: emptyList(), warnings, repo.findByManifestId(manifestId), report?.blockers.orEmpty())
    }

    /**
     * Pacote (.quil / .zip): extrai para uma pasta de quarentena com todas as defesas do [BundleExtractor], lê o
     * manifesto (`quil.json` na raiz, ou o `<script type="quil+json">` do HTML de entrada) e escolhe o arquivo de entrada.
     */
    private suspend fun stageBundle(zip: File, sha: String, displayName: String?, format: String = "", password: String? = null): StagedImport {
        val dir = File(stagingDir, UUID.randomUUID().toString() + ".d")
        return guarded(dir) {
            val res = unpack(zip, format, displayName, dir, password)
            // um documento do Office é um zip por fora: guarda o arquivo original, não as peças
            if (format.isEmpty() && !File(dir, "quil.json").isFile) Wrappers.special(dir)?.let { f ->
                if (f.kind == "report") throw ImportException(Wrappers.explain(f))
                if (f.kind == "office") { dir.wipe(); return@guarded wrapFile(dir.apply { mkdirs() }, zip, sha, zip.length(), displayName, f) }
                Wrappers.moveInto(dir)
                val w = Wrappers.wrap(dir, template(), fallbackId(displayName, sha), title(displayName, f.label), "META-INF/container.xml" to f)
                return@guarded finishBundle(dir, zip, sha, displayName, BundleExtractor.Result(res.files, res.totalBytes, w.notes))
            }
            finishBundle(dir, zip, sha, displayName, res)
        }
    }

    /** A pasta já está extraída e conferida: manifesto, entrada, assinatura, dependências e avisos. */
    private suspend fun finishBundle(dir: File, zip: File?, sha: String, displayName: String?, res: BundleExtractor.Result): StagedImport {
            zip?.delete() // já extraído: não guarda duas cópias
            val placeholder = zip ?: File(stagingDir, dir.name + ".vazio")
            val extra = mutableListOf<String>()
            if (!File(dir, "quil.json").isFile && Wrappers.findEntry(dir) == null) {
                // nenhuma página: programas, scripts, documentos. O próprio pacote vira um app que os abre.
                Wrappers.moveInto(dir)
                extra += Wrappers.wrap(dir, template(), fallbackId(displayName, sha), title(displayName, "Arquivos")).notes
            }

            var manifest: com.santiovox.quilproduction.manifest.QuilManifest? = null
            val qj = File(dir, "quil.json")
            if (qj.isFile) {
                if (qj.length() > ManifestScanner.MAX_MANIFEST_BYTES) throw ImportException("quil.json grande demais.")
                when (val sc = ManifestScanner.parse(qj.readText(Charsets.UTF_8))) {
                    is ManifestScan.Invalid -> throw ImportException("quil.json inválido: ${sc.reason}")
                    is ManifestScan.Found -> manifest = sc.manifest
                    ManifestScan.Absent -> {}
                }
            }
            val picked = pickEntry(dir, manifest?.entry)
            var entry = picked.first
            val entryNote = picked.second
            var entryFile = File(dir, entry)
            if (manifest == null) {
                when (val sc = ManifestScanner.scan(entryFile)) {
                    is ManifestScan.Invalid -> throw ImportException("Manifesto quil+json inválido: ${sc.reason}")
                    is ManifestScan.Found -> manifest = sc.manifest
                    ManifestScan.Absent -> {}
                }
            }
            var webIcon: File? = null
            if (manifest == null) runCatching {
                WebManifest.find(dir, entryFile)?.let { f ->
                    val w = WebManifest.convert(dir, f, fallbackId(displayName, sha), entry)
                    when (val sc = ManifestScanner.parse(w.quil.toString())) {
                        is ManifestScan.Found -> { manifest = sc.manifest; webIcon = w.icon; extra += w.notes }
                        is ManifestScan.Invalid -> extra += "o manifesto do site (${f.name}) foi ignorado: ${sc.reason}"
                        ManifestScan.Absent -> Unit
                    }
                }
            }
            // o site diz qual é a página inicial dele
            manifest?.entry?.let { e -> if (e != entry && File(dir, e).isFile) { entry = e; entryFile = File(dir, e) } }
            sniffHtml(entryFile)
            utf16ToUtf8(entryFile)
            val utf8 = Utf8.isValid(entryFile)
            val legacy = manifest?.legacy ?: (manifest == null && LegacySite.looksOld(entryFile))
            val flash = manifest == null && dir.files().any { it.extension.equals("swf", true) }
            val name = manifest?.name ?: fallbackName(entryFile, displayName)
            val manifestId = manifest?.id ?: fallbackId(displayName, sha)
            val iconPng = (manifest?.iconBytes ?: webIcon?.readBytes() ?: bundleIconBytes(dir))?.let { sanitizeIcon(it) }
            val signature = PackageSignature.verify(dir, manifestId, manifest?.version ?: "-")
            if (signature is SignatureResult.Invalid) throw ImportException("Pacote assinado, mas a assinatura falhou: ${signature.reason}. Pacote recusado.")
            manifest?.dependencies?.let { verifyDependencies(dir, it) }
            val report = manifest?.let { Compatibility.check(it, deviceEnv()) }
            val limitations = runCatching { LimitationsScanner.scanBundle(dir, entry) }.getOrElse { LimitationsScan.Invalid("limitações", "falha ao ler o relatório: ${it.message}") }
            val warnings = buildList {
                report?.let { addAll(it.warnings) }
                addAll(limitationsNotice(limitations))
                addAll(com.santiovox.quilproduction.nexus.NexusPreview.notice(File(dir, entry), File(dir, "quil.exports.json")))
                addAll(extra)
                add("pacote com ${res.files} arquivo(s), ${formatMb(res.totalBytes)} descompactado; entrada: $entry")
                addAll(res.warnings)
                entryNote?.let { add(it) }
                if (flash) add("o site usa Flash: ele roda no motor Ruffle, embutido no Quil")
                if (legacy) add(LegacySite.NOTICE)
                Wrappers.sourceProjectNotice(dir, entryFile)?.let { add(it) }
                manifest?.warnings?.let { addAll(it) }
                if (!utf8) add("o arquivo de entrada não é UTF-8 válido; o texto depende do <meta charset>")
            }
            val request = InstallRequest(
                stagedFile = placeholder,
                manifestId = manifestId,
                name = name,
                version = manifest?.version ?: "-",
                description = manifest?.description ?: "",
                hasManifest = manifest != null,
                iconPng = iconPng,
                declaredPermissions = manifest?.permissions ?: emptyList(),
                sha256 = sha,
                sizeBytes = res.totalBytes,
                utf8 = utf8,
                stagedDir = dir,
                entry = entry,
                fileCount = res.files,
                signer = (signature as? SignatureResult.Valid)?.fingerprint ?: "",
                developer = manifest?.developer ?: "",
                runtimes = manifest?.runtimes?.toSet() ?: if (flash) setOf("ruffle") else emptySet(),
                dependencies = manifest?.dependencies?.map { describe(it) }?.toSet().orEmpty(),
                limitations = limitations,
                declaredCreatedAt = manifest?.createdAt ?: 0,
                declaredDisplay = manifest?.display.orEmpty(),
                declaredZoom = manifest?.zoom.orEmpty(),
                legacy = legacy,
                threads = manifest?.threads == true,
                integration = manifest?.integration?.toJson().orEmpty(),
            )
            return StagedImport(request, manifest?.unknownPermissions ?: emptyList(), warnings, repo.findByManifestId(manifestId), report?.blockers.orEmpty())
    }

    private fun formatMb(bytes: Long) = if (bytes < 1024 * 1024) "${bytes / 1024} KB" else "${bytes / 1024 / 1024} MB"

    /** Avisos do relatório de limitações para a tela de aprovação (o relatório só vira índice depois da instalação). */
    private fun limitationsNotice(scan: LimitationsScan): List<String> = when (scan) {
        LimitationsScan.Absent -> emptyList()
        is LimitationsScan.Invalid -> listOf("relatório de limitações ignorado (${scan.source}): ${scan.reason}")
        is LimitationsScan.Found -> buildList {
            val r = scan.report
            // lista vazia é o normal: não vira aviso
            val n = r.items.size
            if (n > 0) add((if (n == 1) "A IA anotou 1 limitação do Quil neste app" else "A IA anotou $n limitações do Quil neste app") + ". É só texto: não muda permissões nem executa nada.")
            if (r.rejected > 0) add(if (r.rejected == 1) "1 limitação anotada foi recusada por estar mal escrita." else "${r.rejected} limitações anotadas foram recusadas por estarem mal escritas.")
            addAll(r.warnings.take(4).map { "limitações: $it" })
        }
    }

    private fun describe(d: com.santiovox.quilproduction.manifest.Dependency): String =
        listOf(listOf(d.name, d.version).filter { it.isNotEmpty() }.joinToString(" "), d.license, if (d.sha256.isNotEmpty()) "conferido" else "")
            .filter { it.isNotEmpty() }.joinToString(" · ")

    private fun deviceEnv(): DeviceEnv {
        val pm = context.packageManager
        val map = mapOf(
            "bluetooth" to PackageManager.FEATURE_BLUETOOTH, "bluetoothLe" to PackageManager.FEATURE_BLUETOOTH_LE,
            "usbHost" to PackageManager.FEATURE_USB_HOST, "nfc" to PackageManager.FEATURE_NFC, "midi" to PackageManager.FEATURE_MIDI,
            "camera" to PackageManager.FEATURE_CAMERA_ANY, "flash" to PackageManager.FEATURE_CAMERA_FLASH,
            "microphone" to PackageManager.FEATURE_MICROPHONE, "gps" to PackageManager.FEATURE_LOCATION_GPS,
            "telephony" to PackageManager.FEATURE_TELEPHONY, "fingerprint" to PackageManager.FEATURE_FINGERPRINT,
            "ar" to "android.hardware.camera.ar", "vulkan" to PackageManager.FEATURE_VULKAN_HARDWARE_VERSION,
        )
        val features = map.filterValues { pm.hasSystemFeature(it) }.keys.toMutableSet()
        features += "termux" // ambiente compatível com o Termux do próprio Quil (V5: o app Termux não é usado)
        val mem = ActivityManager.MemoryInfo().also { (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        return DeviceEnv(
            BridgeMethods.SDK_VERSION, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList(), features,
            (mem.totalMem / (1024 * 1024)).toInt(), context.filesDir.usableSpace / (1024 * 1024),
        )
    }

    /** O HTML de entrada: o declarado; sem declaração, o que [Wrappers.findEntry] achar. O segundo valor é o aviso para a tela. */
    private fun pickEntry(dir: File, declared: String?): Pair<String, String?> {
        val wanted = declared ?: "index.html"
        if (com.santiovox.quilproduction.runtime.PathResolver.resolve(dir, "/$wanted") != null) return wanted to null
        if (declared != null) throw ImportException("O arquivo de entrada «$declared» (campo entry) não existe no pacote.")
        return Wrappers.findEntry(dir)
            ?: throw ImportException("O pacote não tem index.html. Informe o arquivo de entrada no campo \"entry\" de quil.json.")
    }

    /** Cada dependência com arquivo precisa bater com o SHA-256 declarado; senão o pacote é recusado. */
    private fun verifyDependencies(dir: File, deps: List<com.santiovox.quilproduction.manifest.Dependency>) {
        for (d in deps) {
            if (d.path.isEmpty()) continue
            val f = com.santiovox.quilproduction.runtime.PathResolver.resolve(dir, "/${d.path}")
                ?: throw ImportException("Dependência «${d.name}»: o arquivo ${d.path} não está no pacote.")
            val digest = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            if (hex != d.sha256) throw ImportException("Dependência «${d.name}»: o arquivo ${d.path} não confere com o SHA-256 declarado. Pacote recusado.")
        }
    }

    private fun bundleIconBytes(dir: File): ByteArray? {
        for (n in listOf("icon.png", "icon.webp", "icon.jpg", "icon.jpeg")) {
            val f = File(dir, n)
            if (f.isFile && f.length() in 1..(512 * 1024)) {
                val b = f.readBytes()
                if (ManifestScanner.looksLikeImage(b)) return b
            }
        }
        return null
    }

    private fun copyWithLimit(open: () -> InputStream, out: File, limit: Long): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        open().use { input ->
            out.outputStream().buffered().use { os ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) {
                        throw ImportException("Arquivo grande demais (máximo ${limit / 1024 / 1024} MB).")
                    }
                    digest.update(buf, 0, n)
                    os.write(buf, 0, n)
                }
            }
        }
        if (total == 0L) throw ImportException("O arquivo está vazio.")
        return digest.digest().joinToString("") { "%02x".format(it) } to total
    }

    /** A entrada de um pacote precisa ser texto com cara de página (inclusive as antigas: só `<frameset>`, `<table>`, `<title>`...). */
    private fun sniffHtml(file: File) {
        val f = FormatSniffer.sniff(file, "pagina.html")
        if (f.kind != FormatSniffer.HTML) throw ImportException("O arquivo de entrada «${file.name}» não parece ser uma página HTML.")
    }

    /** Páginas em UTF-16 (Bloco de Notas e FrontPage antigos) viram UTF-8: a busca do manifesto e o SDK trabalham com bytes de um só tamanho. */
    private fun utf16ToUtf8(file: File) {
        val head = ByteArray(minOf(4096L, file.length()).toInt())
        file.inputStream().use { it.read(head) }
        val charset = when (FormatSniffer.encoding(head)) { "utf-16le" -> Charsets.UTF_16LE; "utf-16be" -> Charsets.UTF_16BE; else -> return }
        val text = file.readText(charset).removePrefix("\uFEFF").replace(Regex("charset\\s*=\\s*([\"']?)(utf-16(le|be)?|unicode)", RegexOption.IGNORE_CASE), "charset=$1utf-8")
        file.writeText(text, Charsets.UTF_8)
    }

    // ------------------------------------------------------------------------------------------

    private fun displayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun fallbackName(file: File, displayName: String?): String {
        val title = extractTitle(file)
        val base = title ?: displayName?.substringBeforeLast('.')?.replace(Regex("[_\\-]+"), " ")?.trim()
        val clean = base.orEmpty().filterNot { it.isISOControl() }.trim().take(40)
        return clean.ifEmpty { "App sem nome" }
    }

    private fun extractTitle(file: File): String? {
        val head = ByteArray(minOf(256 * 1024L, file.length()).toInt())
        file.inputStream().use { it.read(head) }
        val m = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(String(head, Charsets.UTF_8)) ?: return null
        return m.groupValues[1]
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("\\s+"), " ").trim().ifEmpty { null }
    }

    private fun fallbackId(displayName: String?, sha: String): String {
        val base = displayName?.substringBeforeLast('.')
        if (base.isNullOrBlank()) return "text." + sha.take(12)
        val ascii = Normalizer.normalize(base, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        val slug = ascii.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
        return if (slug.length >= 2) "file.$slug" else "file." + sha.take(12)
    }

    /** Decodifica com limite de dimensão (anti "bomba de descompressão") e regrava como PNG pequeno. */
    private fun sanitizeIcon(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null
        var sample = 1
        while (maxOf(w, h) / sample > 512) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = 192f / maxOf(bmp.width, bmp.height)
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        return ByteArrayOutputStream().use { os ->
            scaled.compress(Bitmap.CompressFormat.PNG, 100, os)
            os.toByteArray()
        }
    }

    /**
     * Um app malicioso pode mandar `file:///data/data/<este-app>/...` para nos fazer ler os próprios
     * dados privados do Quil (confused deputy). Bloqueia qualquer caminho dentro da nossa pasta de dados.
     */
    private fun rejectOwnPrivateFile(uri: Uri) {
        if (uri.scheme != "file") return
        val path = uri.path ?: throw ImportException("Caminho inválido.")
        val canonical = runCatching { File(path).canonicalPath }.getOrNull()
            ?: throw ImportException("Caminho inválido.")
        val ownRoots = listOfNotNull(context.dataDir, context.cacheDir.parentFile)
            .mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
        if (ownRoots.any { canonical == it || canonical.startsWith(it + File.separator) }) {
            throw ImportException("Este caminho pertence aos dados privados do Quil e não pode ser importado.")
        }
    }

    companion object {
        const val MAX_HTML_BYTES = 64L * 1024 * 1024

        /** Tamanho máximo do arquivo .quil/.zip em si (compactado). */
        const val MAX_BUNDLE_BYTES = 1024L * 1024 * 1024
        const val MAX_FILES = 500
    }
}
