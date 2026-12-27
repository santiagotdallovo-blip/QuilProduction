package com.santiovox.quilproduction.importer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Monta um `.quilpatch` ([QuilPatchFormat]) a partir de trocas de texto, para quem corrige um app por conversa (o agente ou um programa ligado por
 * MCP): a pessoa ou a IA dizem o que trocar, e aqui saem as linhas, os hashes da base e a versão nova no manifesto. Quem confere e aplica continua
 * sendo o [PatchInstaller]. Puro, testado na JVM.
 */
object PatchMaker {
    /** [find] = trecho exato, que precisa aparecer uma vez só; [content] = o arquivo inteiro; [delete] = apagar. */
    class Edit(val path: String, val find: String? = null, val replace: String = "", val content: String? = null, val delete: Boolean = false)

    fun edits(a: JSONArray): List<Edit> = (0 until a.length()).map { i ->
        val o = a.optJSONObject(i) ?: throw bad("edits[$i] não é um objeto.")
        Edit(o.optString("path").ifBlank { "index.html" }, if (o.has("find")) o.getString("find") else null, o.optString("replace"), if (o.has("content")) o.getString("content") else null, o.optBoolean("delete"))
    }

    /** Escreve em [out]. A versão do manifesto sobe para [to] sozinha se as trocas não a mudarem. */
    fun make(www: File, manifestId: String, from: String, to: String, description: String, edits: List<Edit>, out: File) {
        if (edits.isEmpty()) throw bad("Nenhuma troca pedida.")
        if (to.isBlank() || to == from) throw bad("A versão nova precisa ser diferente da instalada ($from).")
        val base = www.canonicalFile
        fun file(path: String): File = File(base, path).canonicalFile.also { if (!it.path.startsWith(base.path + File.separator)) throw bad("«$path» sai da pasta do app.") }
        val now = LinkedHashMap<String, String?>() // caminho -> texto depois das trocas (null = apagado)
        for (e in edits) {
            val f = file(e.path); val path = f.relativeTo(base).path.replace('\\', '/')
            val text = if (path in now) now[path] else if (f.isFile) f.readText() else null
            now[path] = when {
                e.delete -> { if (text == null) throw bad("«$path» não existe."); null }
                e.content != null -> e.content
                e.find.isNullOrEmpty() -> throw bad("Diga o trecho (find), o conteúdo inteiro (content) ou delete para «$path».")
                text == null -> throw bad("«$path» não existe: para criar, mande content.")
                else -> { val n = count(text, e.find); if (n != 1) throw bad(if (n == 0) "O trecho não existe em «$path»: ${e.find.take(80)}" else "O trecho aparece $n vezes em «$path»; mande um pedaço maior: ${e.find.take(80)}"); text.replace(e.find, e.replace) }
            }
        }
        // a versão nova no manifesto: quil.json do pacote ou o bloco dentro do index.html
        val home = MANIFESTS.firstOrNull { File(base, it).isFile }
        if (home != null) {
            val text = if (home in now) now[home] else File(base, home).readText()
            if (text != null) {
                val mark = Regex("(\"version\"\\s*:\\s*\")" + Regex.escape(from) + "\"")
                if (mark.findAll(text).count() == 1) now[home] = mark.replace(text) { it.groupValues[1] + to + "\"" }
            }
        }
        val ops = JSONArray(); val files = LinkedHashMap<String, ByteArray>()
        for ((path, text) in now) {
            val f = File(base, path); val old = if (f.isFile) f.readBytes() else null
            if (text == null) { if (old != null) ops.put(JSONObject().put("op", "delete").put("path", path).put("sha256", QuilPatchFormat.sha256(old))); continue }
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (old != null && old.contentEquals(bytes)) continue
            val o = JSONObject().put("path", path).put("sha256", old?.let(QuilPatchFormat::sha256) ?: JSONObject.NULL).put("result", QuilPatchFormat.sha256(bytes))
            val before = old?.toString(Charsets.UTF_8)
            if (before != null && before.toByteArray(Charsets.UTF_8).contentEquals(old) && old.size <= QuilPatchFormat.MAX_TEXT_BYTES) ops.put(o.put("op", "edit").put("hunks", JSONArray().put(hunk(before.split('\n'), text.split('\n')))))
            else { ops.put(o.put("op", "put")); files[path] = bytes }
        }
        if (ops.length() == 0) throw bad("As trocas não mudam nada.")
        val m = JSONObject().put("format", QuilPatchFormat.FORMAT).put("app", JSONObject().put("id", manifestId).put("fromVersion", from).put("toVersion", to)).put("description", description.take(500)).put("operations", ops)
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            fun put(name: String, b: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(b); z.closeEntry() }
            put(QuilPatchFormat.MANIFEST, m.toString().toByteArray(Charsets.UTF_8)); for ((p, b) in files) put("files/$p", b)
        }
    }

    /** O pedaço que mudou, sem as linhas iguais do começo e do fim. */
    private fun hunk(a: List<String>, b: List<String>): JSONObject {
        var s = 0; while (s < a.size && s < b.size && a[s] == b[s]) s++
        var e = 0; while (e < a.size - s && e < b.size - s && a[a.size - 1 - e] == b[b.size - 1 - e]) e++
        return JSONObject().put("at", s + 1).put("remove", JSONArray(a.subList(s, a.size - e))).put("add", JSONArray(b.subList(s, b.size - e)))
    }

    private fun count(text: String, part: String): Int { var n = 0; var i = text.indexOf(part); while (i >= 0) { n++; i = text.indexOf(part, i + part.length) }; return n }
    private fun bad(message: String) = QuilPatchFormat.PatchException("invalid", message)
    private val MANIFESTS = listOf("quil.json", "index.html")
}
