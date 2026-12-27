package com.santiovox.quilproduction.importer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.copyTree

/**
 * `.quilpatch` (V5 H13, formato `quilpatch/1`): uma correção pequena para um app já instalado, sem reimportar o pacote.
 *
 * Um zip com `quilpatch.json` e, para as operações `put`, os arquivos novos em `files/<caminho>`:
 * ```
 * { "format": "quilpatch/1",
 *   "app": { "id": "<id do manifesto>", "fromVersion": "1.0.0", "toVersion": "1.0.1" },
 *   "description": "corrige o total",
 *   "operations": [
 *     { "op": "edit", "path": "index.html", "sha256": "<antes>", "result": "<depois, opcional>",
 *       "hunks": [ { "at": 12, "remove": ["linha antiga"], "add": ["linha nova"] } ] },
 *     { "op": "put", "path": "js/novo.js", "sha256": null, "result": "<sha do arquivo novo>" },
 *     { "op": "delete", "path": "velho.js", "sha256": "<antes>" } ],
 *   "data": { "migration": false } }
 * ```
 * Regras: a base tem de ser EXATAMENTE a instalada (id do manifesto, `fromVersion` e o hash de cada arquivo tocado); senão o
 * patch é recusado como "base divergente", sem tocar em nada. `at` é a linha (1 = primeira) do arquivo ORIGINAL; `remove`
 * tem de bater linha a linha. O manifesto do resultado tem de declarar `toVersion`. Com `data.migration` o Desfazer precisa
 * levar os dados junto, então o patch é recusado se os dados do app forem grandes demais para a cópia de segurança.
 */
object QuilPatchFormat {
    const val FORMAT = "quilpatch/1"
    const val MANIFEST = "quilpatch.json"
    const val MAX_PATCH_BYTES = 50L * 1024 * 1024
    const val MAX_OPERATIONS = 2000
    const val MAX_HUNKS = 5000
    const val MAX_TEXT_BYTES = 8L * 1024 * 1024

    class Hunk(val at: Int, val remove: List<String>, val add: List<String>)

    class Operation(val op: String, val path: String, val sha256: String?, val result: String?, val hunks: List<Hunk>)

    class Patch(
        val appId: String,
        val fromVersion: String,
        val toVersion: String,
        val description: String,
        val operations: List<Operation>,
        val dataMigration: Boolean,
        /** Conteúdo das operações `put`, por caminho. */
        val files: Map<String, ByteArray>,
    )

    /** Uma linha da prévia: o que muda em cada arquivo. */
    class Change(val path: String, val kind: String, val added: Int, val removed: Int, val preview: List<String>)

    /** Resultado da conferência: o que mudaria e, se houver, por que não dá para aplicar. Nada é gravado. */
    class Plan(val patch: Patch, val changes: List<Change>, val problems: List<String>, internal val output: Map<String, ByteArray?>) {
        val ok: Boolean get() = problems.isEmpty()
    }

    class PatchException(val code: String, message: String) : Exception(message)

    fun looksLikePatch(file: File): Boolean = try {
        BundleExtractor.looksLikeZip(file) && ZipInputStream(file.inputStream().buffered()).use { z ->
            generateSequence { z.nextEntry }.take(4000).any { it.name == MANIFEST }
        }
    } catch (e: Exception) {
        false
    }

    fun read(file: File): Patch {
        if (file.length() > MAX_PATCH_BYTES) throw PatchException("too_large", "O .quilpatch passa de ${MAX_PATCH_BYTES / 1048576} MB.")
        var manifest: JSONObject? = null
        val files = HashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(file.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val bytes = z.readBytes()
                    total += bytes.size
                    if (total > MAX_PATCH_BYTES * 2) throw PatchException("too_large", "O .quilpatch descompactado é grande demais.")
                    when {
                        e.name == MANIFEST -> manifest = JSONObject(bytes.toString(Charsets.UTF_8))
                        e.name.startsWith("files/") -> {
                            val p = safePath(e.name.removePrefix("files/"))
                            if (files.put(p, bytes) != null) throw PatchException("invalid", "O .quilpatch traz «$p» duas vezes.")
                        }
                        else -> throw PatchException("invalid", "Entrada inesperada no .quilpatch: «${e.name.take(80)}».")
                    }
                }
            }
        } catch (e: PatchException) {
            throw e
        } catch (e: Exception) {
            throw PatchException("invalid", "O .quilpatch não pôde ser lido: ${e.message}")
        }
        val m = manifest ?: throw PatchException("invalid", "O .quilpatch não tem $MANIFEST.")
        return parse(m, files)
    }

    fun parse(m: JSONObject, files: Map<String, ByteArray>): Patch {
        if (m.optString("format") != FORMAT) throw PatchException("unsupported", "Formato «${m.optString("format")}» desconhecido (esperado $FORMAT).")
        val app = m.optJSONObject("app") ?: throw PatchException("invalid", "Falta «app» no $MANIFEST.")
        val appId = app.optString("id").ifBlank { throw PatchException("invalid", "Falta app.id.") }
        val from = app.optString("fromVersion").ifBlank { throw PatchException("invalid", "Falta app.fromVersion.") }
        val to = app.optString("toVersion").ifBlank { throw PatchException("invalid", "Falta app.toVersion.") }
        val arr = m.optJSONArray("operations") ?: throw PatchException("invalid", "Falta «operations».")
        if (arr.length() == 0) throw PatchException("invalid", "O .quilpatch não tem nenhuma operação.")
        if (arr.length() > MAX_OPERATIONS) throw PatchException("too_large", "Operações demais (máximo $MAX_OPERATIONS).")
        val seen = HashSet<String>()
        var hunkCount = 0
        val ops = (0 until arr.length()).map { i ->
            val o = arr.optJSONObject(i) ?: throw PatchException("invalid", "operations[$i] não é um objeto.")
            val op = o.optString("op")
            if (op !in setOf("edit", "put", "delete")) throw PatchException("invalid", "operations[$i].op «$op» desconhecida (edit, put ou delete).")
            val path = safePath(o.optString("path"))
            if (!seen.add(path)) throw PatchException("invalid", "«$path» aparece em mais de uma operação.")
            val sha = o.optString("sha256").takeIf { !o.isNull("sha256") && it.isNotBlank() }?.lowercase()
            val result = o.optString("result").takeIf { !o.isNull("result") && it.isNotBlank() }?.lowercase()
            if (op != "put" && sha == null) throw PatchException("invalid", "operations[$i] ($op «$path») precisa do sha256 do arquivo atual.")
            val hunks = if (op == "edit") {
                val h = o.optJSONArray("hunks") ?: throw PatchException("invalid", "operations[$i] (edit) sem hunks.")
                if (h.length() == 0) throw PatchException("invalid", "operations[$i] (edit) sem hunks.")
                hunkCount += h.length()
                if (hunkCount > MAX_HUNKS) throw PatchException("too_large", "Trechos demais (máximo $MAX_HUNKS).")
                (0 until h.length()).map { k ->
                    val x = h.getJSONObject(k)
                    val at = x.optInt("at", -1)
                    if (at < 1) throw PatchException("invalid", "operations[$i].hunks[$k].at deve ser uma linha a partir de 1.")
                    Hunk(at, strings(x.optJSONArray("remove")), strings(x.optJSONArray("add")))
                }
            } else emptyList()
            if (op == "put" && files[path] == null) throw PatchException("invalid", "operations[$i] (put «$path») sem o arquivo files/$path.")
            Operation(op, path, sha, result, hunks)
        }
        (files.keys - ops.filter { it.op == "put" }.map { it.path }.toSet()).firstOrNull()?.let {
            throw PatchException("invalid", "files/$it não pertence a nenhuma operação put.")
        }
        return Patch(appId, from, to, m.optString("description").take(500), ops, m.optJSONObject("data")?.optBoolean("migration") == true, files)
    }

    /**
     * Confere o patch contra o app instalado ([manifestId], [version], arquivos em [www]) e calcula o resultado na memória.
     * Não grava nada.
     */
    fun plan(patch: Patch, manifestId: String, version: String, www: File): Plan {
        val problems = ArrayList<String>()
        if (patch.appId != manifestId) problems += "O patch é para «${patch.appId}», mas este app é «$manifestId»."
        if (patch.fromVersion != version) problems += "Base divergente: o patch parte da versão ${patch.fromVersion}, e a instalada é a $version."
        val out = LinkedHashMap<String, ByteArray?>()
        val changes = ArrayList<Change>()
        val base = www.canonicalFile
        for (op in patch.operations) {
            val f = File(base, op.path).canonicalFile
            if (!f.path.startsWith(base.path + File.separator)) { problems += "«${op.path}» sai da pasta do app."; continue }
            val current = if (f.isFile) f.readBytes() else null
            val currentSha = current?.let(::sha256)
            when (op.op) {
                "delete" -> {
                    if (current == null) { problems += "Base divergente: «${op.path}» (a remover) não existe."; continue }
                    if (currentSha != op.sha256) { problems += "Base divergente: «${op.path}» mudou desde que o patch foi feito."; continue }
                    out[op.path] = null
                    changes += Change(op.path, "removido", 0, lineCount(current), emptyList())
                }
                "put" -> {
                    val bytes = patch.files.getValue(op.path)
                    if (op.sha256 == null && current != null) { problems += "Base divergente: «${op.path}» já existe e o patch o trata como novo."; continue }
                    if (op.sha256 != null && currentSha != op.sha256) { problems += "Base divergente: «${op.path}» " + (if (current == null) "não existe." else "mudou desde que o patch foi feito."); continue }
                    if (op.result != null && sha256(bytes) != op.result) { problems += "O arquivo novo «${op.path}» não confere com o hash declarado (patch corrompido?)."; continue }
                    out[op.path] = bytes
                    val kind = (if (current == null) "novo" else "substituído") + if (decodeUtf8(bytes) == null) ", binário, ${bytes.size} bytes" else ""
                    changes += Change(op.path, kind, lineCount(bytes), current?.let(::lineCount) ?: 0, emptyList())
                }
                "edit" -> {
                    if (current == null) { problems += "Base divergente: «${op.path}» (a editar) não existe."; continue }
                    if (currentSha != op.sha256) { problems += "Base divergente: «${op.path}» mudou desde que o patch foi feito."; continue }
                    if (current.size > MAX_TEXT_BYTES) { problems += "«${op.path}» é grande demais para editar por linhas; use put."; continue }
                    val text = decodeUtf8(current) ?: run { problems += "«${op.path}» não é texto UTF-8; use put."; null } ?: continue
                    val edited = applyHunks(op, text.split('\n'), problems) ?: continue
                    val bytes = edited.joinToString("\n").toByteArray(Charsets.UTF_8)
                    if (op.result != null && sha256(bytes) != op.result) { problems += "O resultado de «${op.path}» não confere com o hash declarado."; continue }
                    out[op.path] = bytes
                    val preview = op.hunks.flatMap { h -> listOf("@@ linha ${h.at}") + h.remove.map { "-$it" } + h.add.map { "+$it" } }.take(60)
                    changes += Change(op.path, "editado", op.hunks.sumOf { it.add.size }, op.hunks.sumOf { it.remove.size }, preview)
                }
            }
        }
        return Plan(patch, changes, problems, out)
    }

    /** Aplica trechos de baixo para cima (as linhas do original continuam valendo). null = conflito (motivo em [problems]). */
    private fun applyHunks(op: Operation, lines: List<String>, problems: MutableList<String>): List<String>? {
        val sorted = op.hunks.sortedByDescending { it.at }
        var lastStart = Int.MAX_VALUE
        val work = lines.toMutableList()
        for (h in sorted) {
            val start = h.at - 1
            val end = start + h.remove.size
            if (end > lastStart) { problems += "«${op.path}»: trechos sobrepostos perto da linha ${h.at}."; return null }
            if (start > lines.size || end > lines.size) { problems += "Conflito em «${op.path}»: a linha ${h.at} não existe (o arquivo tem ${lines.size})."; return null }
            for (k in h.remove.indices) if (lines[start + k] != h.remove[k]) {
                problems += "Conflito em «${op.path}», linha ${start + k + 1}: esperado «${h.remove[k].take(80)}», encontrado «${lines[start + k].take(80)}»."
                return null
            }
            for (k in h.remove.indices) work.removeAt(start)
            work.addAll(start, h.add)
            lastStart = start
        }
        return work
    }

    /** Escreve o resultado: copia [www] para [dest] e aplica as mudanças do [plan]. */
    fun materialize(plan: Plan, www: File, dest: File) {
        require(plan.ok) { "plano com problemas" }
        dest.wipe()
        www.copyTree(dest)
        for ((path, bytes) in plan.output) {
            val f = File(dest, path)
            if (bytes == null) f.delete() else { f.parentFile?.mkdirs(); f.writeBytes(bytes) }
        }
    }

    private fun safePath(raw: String): String {
        val n = try {
            BundleExtractor.safeName(raw)
        } catch (e: BundleExtractor.BundleException) {
            throw PatchException("invalid", e.message ?: "Caminho inválido no .quilpatch.")
        }
        if (n == null || n.endsWith("/")) throw PatchException("invalid", "Caminho inválido no .quilpatch: «${raw.take(80)}».")
        return n
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    private fun decodeUtf8(b: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString()
    } catch (e: java.nio.charset.CharacterCodingException) {
        null
    }

    /** Linhas de texto (o "\n" final não conta uma linha a mais); binário conta 0 — a prévia mostra o tamanho. */
    private fun lineCount(b: ByteArray): Int = when {
        b.isEmpty() || decodeUtf8(b) == null -> 0
        else -> b.count { it == '\n'.code.toByte() } + if (b.last() == '\n'.code.toByte()) 0 else 1
    }

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
