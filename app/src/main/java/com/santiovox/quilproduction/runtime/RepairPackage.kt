package com.santiovox.quilproduction.runtime

import android.content.Context
import android.os.Build
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.data.AppEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * "Preparar atualização com IA" (item 44): um `.quilrepair` (ZIP) com o que o usuário escolher, um relatório legível
 * e as instruções para outra IA corrigir ou melhorar o app.
 *
 * Nunca entram: a pasta de dados do app, os bancos, o cofre de segredos, as chaves e o registro de atividade. Os textos
 * de erros, logs e feedbacks passam de novo pelo [Redactor].
 */
object RepairPackage {
    /** O que o usuário pode marcar (todas começam marcadas, menos "sdk" que é grande). */
    val PARTS = linkedMapOf(
        "code" to "Código do app (arquivos instalados)",
        "errors" to "Erros e falhas",
        "logs" to "Logs e avisos",
        "feedback" to "Feedbacks do usuário",
        "notes" to "Notas da IA e do desenvolvedor",
        "environment" to "Aparelho, versão do Quil e capacidades (sem dados pessoais)",
        "versions" to "Versões anteriores do código (sem dados)",
        "sdk" to "Catálogo do SDK (quil.d.ts)",
        "screenshots" to "Capturas anexadas aos feedbacks (podem mostrar dados seus)",
    )

    /** Partes que começam desmarcadas: grandes ou com possível dado pessoal. */
    val OFF_BY_DEFAULT = setOf("sdk", "screenshots", "versions")
    private const val MAX_FILE = 64L * 1024 * 1024

    fun prompt(app: AppEntity): String = """
        |Você vai corrigir e melhorar o app "${app.name}" (id ${app.manifestId}, versão ${app.version}) do Quil Production.
        |Este pacote (.quilrepair) traz o que o usuário escolheu: código em app/, erros.json, logs.json, feedbacks.json,
        |notas.json, ambiente.json e sdk/quil.d.ts (a lista completa das APIs que existem; não use nada fora dela).
        |
        |Faça, nesta ordem:
        |1. Identifique a causa de cada erro (erros.json: mensagem, rastro, arquivo, linha, quantas vezes aconteceu).
        |2. Corrija os problemas e implemente o que os feedbacks pedem, quando fizer sentido.
        |3. Preserve tudo o que já funciona, a identidade do app (o mesmo "id" no manifesto) e os dados do usuário
        |   (mesmos nomes de arquivos, chaves e tabelas; se mudar o esquema, escreva a migração).
        |4. Aumente "version" no manifesto.
        |5. Atualize quil.development.json (ou o <script type="application/quil-dev+json">): o que mudou, o que ficou
        |   pendente, limitações, testes feitos e NÃO feitos, e em "fixedIssues" os ids dos registros que você corrigiu.
        |   O Quil marca esses registros como "corrigido segundo o desenvolvedor"; só o usuário os valida.
        |6. Mantenha um botão de feedback (Quil.feedback.open()) e trate os erros com Quil.errors.report.
        |7. Entregue o MENOR patch seguro: um .quilpatch que parte exatamente desta versão (skill quil-app-builder,
        |   scripts/make-quilpatch.mjs; o Quil confere os hashes, mostra a prévia e permite Desfazer). Se a mudança for
        |   grande, entregue o .html ou .quil completo. Diga o que você testou e o que não testou.
        |Não invente APIs, não coloque senhas ou tokens no código e não peça permissões que o app não usa.
    """.trimMargin()

    fun write(context: Context, diagnostics: Diagnostics, app: AppEntity, wwwDir: File, parts: Set<String>, out: OutputStream): JSONObject {
        val summary = JSONObject()
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val all = diagnostics.query(appId = app.id, limit = 5_000)
            val errors = all.filter { !it.isFeedback && Diagnostics.severityRank(it.severity) >= Diagnostics.severityRank("ERROR") }
            val logs = all.filter { !it.isFeedback && Diagnostics.severityRank(it.severity) < Diagnostics.severityRank("ERROR") }
            val feedback = all.filter { it.isFeedback }
            val notes = diagnostics.notes(app.id)
            put("LEIA-ME-PARA-A-IA.md", prompt(app) + "\n")
            put("manifesto.json", JSONObject()
                .put("id", app.manifestId).put("name", app.name).put("version", app.version).put("description", app.description)
                .put("entry", app.entry).put("permissions", JSONArray(app.declaredPermissions.sorted()))
                .put("runtimes", JSONArray(app.runtimes.sorted())).put("dependencies", JSONArray(app.dependencies.sorted())).toString(2))
            var codeFiles = 0
            if ("code" in parts && wwwDir.isDirectory) {
                wwwDir.files().filter { it.length() <= MAX_FILE }.forEach { f ->
                    zip.putNextEntry(ZipEntry("app/" + f.relativeTo(wwwDir).invariantSeparatorsPath))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    codeFiles++
                }
            }
            fun clean(list: List<DiagRecord>) = JSONArray(list.map { r ->
                r.toJson().put("message", Redactor.clean(r.message)).put("stack", Redactor.clean(r.stack) ?: JSONObject.NULL)
            }).toString(2)
            if ("errors" in parts) put("erros.json", clean(errors))
            if ("logs" in parts) put("logs.json", clean(logs))
            if ("feedback" in parts) put("feedbacks.json", clean(feedback))
            if ("notes" in parts) {
                put("notas.json", JSONArray(notes.map {
                    JSONObject().put("appVersion", it.appVersion).put("imported", it.imported)
                        .put("origem", "declarado pela IA ou pelo desenvolvedor; não verificado pelo Quil").put("notas", it.json)
                }).toString(2))
            }
            if ("environment" in parts) {
                put("ambiente.json", JSONObject()
                    .put("quil", BuildConfig.VERSION_NAME).put("sdk", BridgeMethods.SDK_VERSION).put("android", Build.VERSION.SDK_INT)
                    .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList())).put("libraryAbi", NativeBridge.libraryAbi(context))
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("python", NativeRuntimeModule.PYTHON.available(context))
                    .put("node", NativeRuntimeModule.NODE.available(context)).toString(2))
                put("capacidades.json", JSONArray(ModuleCatalog.modules.map {
                    JSONObject().put("namespace", it.namespace).put("status", it.status.id).put("permissions", JSONArray(it.permissions)).put("note", it.note)
                }).toString(2))
            }
            var versionFiles = 0
            if ("versions" in parts) {
                // só o código (www) de cada versão guardada; os dados guardados junto nunca entram
                File(wwwDir.parentFile, "versions").listFiles().orEmpty().filter { it.isDirectory }.forEach { v ->
                    val www = File(v, "www")
                    val label = runCatching { JSONObject(File(v, "meta.json").readText()).optString("version") }.getOrNull()?.ifBlank { null } ?: v.name
                    if (www.isDirectory) www.files().filter { it.length() <= MAX_FILE }.forEach { f ->
                        zip.putNextEntry(ZipEntry("versoes/$label-${v.name}/" + f.relativeTo(www).invariantSeparatorsPath))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        versionFiles++
                    }
                }
            }
            if ("screenshots" in parts) {
                feedback.forEach { r ->
                    val f = diagnostics.attachmentFile(app.id, r.id)
                    if (f.isFile) {
                        zip.putNextEntry(ZipEntry("capturas/feedback-${r.id}.png"))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            if ("sdk" in parts) dtsFromSkill(context)?.let { put("sdk/quil.d.ts", it) }
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())
            put("relatorio.md", buildString {
                appendLine("# ${app.name} ${app.version} — pacote de manutenção ($date)")
                appendLine()
                appendLine("- Erros e falhas: ${errors.size} (abertos: ${errors.count { it.state !in setOf("validated", "archived") }})")
                appendLine("- Logs e avisos: ${logs.size}")
                appendLine("- Feedbacks: ${feedback.size}")
                appendLine("- Versões com notas: ${notes.joinToString { it.appVersion }.ifEmpty { "nenhuma" }}")
                appendLine("- Arquivos de código: $codeFiles")
                appendLine("- Incluído: ${parts.joinToString { PARTS[it] ?: it }}")
                appendLine()
                appendLine("## Erros mais frequentes")
                errors.sortedByDescending { it.count }.take(15).forEach { appendLine("- [${it.id}] ${it.count}× ${it.severity} ${it.message.take(200)}") }
                appendLine()
                appendLine("## Feedbacks")
                feedback.take(15).forEach { appendLine("- [${it.id}] ${it.code}: ${it.title ?: ""} ${it.message.take(200)}") }
            })
            summary.put("errors", errors.size).put("logs", logs.size).put("feedback", feedback.size).put("codeFiles", codeFiles).put("notes", notes.size)
                .put("versionFiles", versionFiles)
        }
        return summary
    }

    /** Limite do texto para a área de transferência: acima disso o Android recusa (transação do Binder ~1 MB). */
    const val CLIPBOARD_BYTES = 400 * 1024
    const val TEXT_FILE_BYTES = 32 * 1024 * 1024

    /**
     * O mesmo conteúdo em TEXTO para colar numa IA (V5 H13): manifesto, cada arquivo com SHA-256 e linhas numeradas
     * (binários só com tamanho e hash), erros, limitações declaradas e feedbacks, já sem segredos ([Redactor]). Nunca
     * entram dados, bancos, segredos nem chaves. Passando de [maxBytes], para com um aviso explícito do que ficou de fora.
     */
    fun text(context: Context, diagnostics: Diagnostics, limitations: com.santiovox.quilproduction.limitations.LimitationsStore?, app: AppEntity, wwwDir: File, maxBytes: Int): String {
        val sb = StringBuilder()
        var cut = false
        val skipped = ArrayList<String>()
        fun add(t: String): Boolean {
            if (cut) return false
            if (sb.length + t.length > maxBytes) { cut = true; return false }
            sb.append(t); return true
        }
        add("# ${app.name} ${app.version} — para corrigir com IA (Quil ${BuildConfig.VERSION_NAME}, SDK ${BridgeMethods.SDK_VERSION})\n\n")
        add(prompt(app) + "\n\n")
        add("## Manifesto\nid: ${app.manifestId}\nversão: ${app.version}\nentrada: ${app.entry}\npermissões: ${app.declaredPermissions.sorted().joinToString().ifEmpty { "nenhuma" }}\n" +
            "runtimes: ${app.runtimes.sorted().joinToString().ifEmpty { "nenhum" }}\ndependências: ${app.dependencies.sorted().joinToString().ifEmpty { "nenhuma" }}\n" +
            "SHA-256 do pacote instalado: ${app.sha256}\n\n")
        val all = diagnostics.query(appId = app.id, limit = 2_000)
        val errors = all.filter { !it.isFeedback && Diagnostics.severityRank(it.severity) >= Diagnostics.severityRank("ERROR") }.sortedByDescending { it.count }
        val feedback = all.filter { it.isFeedback }
        val lims = runCatching { limitations?.list(com.santiovox.quilproduction.limitations.LimitationFilter(appId = app.id, includeAppDefects = true), 100) }.getOrNull().orEmpty()
        // erros e limitações ANTES do código: se o texto for cortado, o que falta é código (que está no app instalado)
        add("## Erros e falhas (${errors.size})\n")
        errors.take(40).forEach { r ->
            add("- [${r.id}] ${r.count}× ${r.severity} ${(Redactor.clean(r.message) ?: "").take(500)}" + (r.file?.let { " ($it${r.line?.let { l -> ":$l" } ?: ""})" } ?: "") + "\n")
            Redactor.clean(r.stack)?.lineSequence()?.take(6)?.forEach { add("    $it\n") }
        }
        add("\n## Limitações do Quil declaradas por este app (${lims.size})\n")
        lims.forEach { add("- [${it.state}] ${it.feature}: ${it.summary.take(300)} (${it.occurrences} ocorrência(s))\n") }
        add("\n## Feedbacks (${feedback.size})\n")
        feedback.take(20).forEach { add("- [${it.id}] ${it.code}: ${Redactor.clean(it.title ?: "") ?: ""} ${(Redactor.clean(it.message) ?: "").take(300)}\n") }
        add("\n## Código instalado (linhas numeradas; o número NÃO faz parte do arquivo)\n")
        if (wwwDir.isDirectory) wwwDir.files().sortedBy { it.relativeTo(wwwDir).invariantSeparatorsPath }.forEach { f ->
            val rel = f.relativeTo(wwwDir).invariantSeparatorsPath
            if (cut) { skipped += rel; return@forEach }
            val bytes = if (f.length() <= MAX_FILE) f.readBytes() else null
            val sha = bytes?.let { com.santiovox.quilproduction.importer.QuilPatchFormat.sha256(it) } ?: "(grande demais: ${f.length()} bytes)"
            val text = bytes?.let { b -> runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrNull() }
            if (text == null) { if (!add("\n=== $rel · binário, ${f.length()} bytes · sha256 $sha ===\n")) skipped += rel; return@forEach }
            val lines = text.split('\n')
            val w = lines.size.toString().length
            val block = buildString {
                append("\n=== $rel · ${lines.size} linhas · sha256 $sha ===\n")
                lines.forEachIndexed { i, l -> append((i + 1).toString().padStart(w)).append("| ").append(l).append('\n') }
            }
            if (!add(block)) skipped += rel
        }
        if (cut) {
            sb.append("\n\n[TEXTO CORTADO no limite de ${maxBytes / 1024} KB. Ficaram de fora ${skipped.size} arquivo(s): ${skipped.take(40).joinToString()}${if (skipped.size > 40) "…" else ""}. ")
            sb.append("Use \"Salvar .txt\" ou o pacote .quilrepair para o conteúdo inteiro.]\n")
        }
        return sb.toString()
    }

    /** O quil.d.ts da skill que vem no app. */
    private fun dtsFromSkill(context: Context): String? = runCatching {
        ZipInputStream(context.assets.open("skill/quil-app-builder.zip")).use { z ->
            generateSequence { z.nextEntry }.firstOrNull { it.name.endsWith("references/api/quil.d.ts") }?.let { z.readBytes().toString(Charsets.UTF_8) }
        }
    }.getOrNull()
}
