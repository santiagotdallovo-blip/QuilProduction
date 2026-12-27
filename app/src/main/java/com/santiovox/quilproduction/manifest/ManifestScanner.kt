package com.santiovox.quilproduction.manifest

import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.window.WindowPolicy
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64

/** Manifesto lido de `<script type="quil+json">…</script>`. Todos os campos já foram validados. */
class QuilManifest(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    /** Bytes do ícone (PNG/JPEG/WebP já reconhecidos pelos bytes iniciais), ou null. */
    val iconBytes: ByteArray?,
    /** Permissões conhecidas pelo catálogo, na ordem declarada. */
    val permissions: List<String>,
    /** Permissões que o Quil não conhece (mostradas na aprovação, nunca concedidas). */
    val unknownPermissions: List<String>,
    val warnings: List<String>,
    /** Só em pacotes (.quil): arquivo HTML de entrada dentro do pacote. null = index.html. */
    val entry: String? = null,
    // ---- V3 (todos opcionais; manifestos antigos continuam válidos)
    /** Versão mínima do Quil, ex.: "3.0.0". */
    val minQuil: String = "",
    val requires: Requirements = Requirements(),
    /** Recursos que melhoram o app mas não são obrigatórios. */
    val optionalFeatures: List<String> = emptyList(),
    /** "Nome (site)" do desenvolvedor, só informativo: quem identifica o autor é a assinatura. */
    val developer: String = "",
    /** Ambientes de execução usados (python, node...) e pacotes do Linux esperados: só informativos. */
    val runtimes: List<String> = emptyList(),
    val termuxPackages: List<String> = emptyList(),
    /** Bibliotecas incluídas no pacote, com versão, licença e (para arquivos) SHA-256 conferido na importação. */
    val dependencies: List<Dependency> = emptyList(),
    /** Criação declarada pelo autor (`created`), em ms UTC; 0 = não declarada ou ignorada. Não é prova de autoria. */
    val createdAt: Long = 0,
    /** `display` ("standard" | "immersive") e `zoom` ("fixed" | "page"); vazio = não declarado ou valor desconhecido (com aviso). */
    val display: String = "",
    val zoom: String = "",
    /** `legacy`: true liga o modo de site antigo, false desliga; null = não declarado. */
    val legacy: Boolean? = null,
    /** `threads`: pede SharedArrayBuffer (isolamento de origem cruzada só para este app). */
    val threads: Boolean = false,
    /** `shortcuts` e `share`. */
    val integration: AppIntegration = AppIntegration(),
)

class Dependency(val name: String, val version: String, val path: String, val sha256: String, val license: String)

sealed interface ManifestScan {
    data object Absent : ManifestScan
    data class Found(val manifest: QuilManifest) : ManifestScan
    data class Invalid(val reason: String) : ManifestScan
}

/**
 * Procura o manifesto dentro de um HTML possivelmente enorme (base64 de vários MB) SEM carregar o
 * arquivo inteiro na memória: faz uma busca por bytes de `quil+json` e só lê uma janela ao redor.
 *
 * O manifesto só PEDE permissões; quem concede é o usuário na tela de aprovação. Por isso um manifesto
 * "falso" (em comentário, por exemplo) não dá poder a ninguém.
 */
object ManifestScanner {
    const val TYPE = "quil+json"
    const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    private const val MAX_ICON_BYTES = 512 * 1024
    private const val MAX_PERMISSIONS = 64

    private val NEEDLE = TYPE.toByteArray(Charsets.US_ASCII)
    private val TYPE_ATTR = Regex("""\btype\s*=\s*(["'])\s*quil\+json\s*\1""", RegexOption.IGNORE_CASE)
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    fun validId(id: String) = ID_REGEX.matches(id)
    private val VERSION_REGEX = Regex("^[0-9A-Za-z][0-9A-Za-z._+\\-]{0,23}$")
    private val ENTRY_REGEX = Regex("^[A-Za-z0-9._/-]{1,200}$")

    private class ManifestException(message: String) : Exception(message)

    fun scan(file: File): ManifestScan = try {
        RandomAccessFile(file, "r").use { raf ->
            var from = 0L
            var result: ManifestScan = ManifestScan.Absent
            while (true) {
                val occ = indexOfIgnoreCase(raf, from) ?: break
                val json = extractJson(raf, occ)
                if (json != null) {
                    result = parse(json)
                    break
                }
                from = occ + 1
            }
            result
        }
    } catch (e: ManifestException) {
        ManifestScan.Invalid(e.message ?: "manifesto inválido")
    }

    /** Versão para texto em memória (testes e entradas pequenas). */
    fun scanText(html: String, tmp: File): ManifestScan {
        tmp.writeText(html, Charsets.UTF_8)
        return scan(tmp)
    }

    // ---------------------------------------------------------------- busca por bytes

    private fun indexOfIgnoreCase(raf: RandomAccessFile, from: Long): Long? {
        val chunk = ByteArray(256 * 1024)
        val length = raf.length()
        var pos = from
        while (pos < length) {
            val n = minOf(chunk.size.toLong(), length - pos).toInt()
            raf.seek(pos)
            raf.readFully(chunk, 0, n)
            val idx = indexOf(chunk, n)
            if (idx >= 0) return pos + idx
            if (pos + n >= length) return null
            pos += n - (NEEDLE.size - 1) // sobreposição: o texto pode atravessar dois blocos
        }
        return null
    }

    private fun indexOf(buf: ByteArray, n: Int): Int {
        outer@ for (i in 0..(n - NEEDLE.size)) {
            for (j in NEEDLE.indices) {
                var b = buf[i + j].toInt() and 0xFF
                if (b in 'A'.code..'Z'.code) b += 32
                if (b != NEEDLE[j].toInt()) continue@outer
            }
            return i
        }
        return -1
    }

    /** Devolve o texto JSON se a ocorrência está mesmo dentro de uma tag `<script type="quil+json">`. */
    private fun extractJson(raf: RandomAccessFile, occ: Long): String? {
        val back = 4096L
        val start = maxOf(0L, occ - back)
        val want = (occ - start) + MAX_MANIFEST_BYTES + 4096L
        val size = minOf(want, raf.length() - start).toInt()
        val bytes = ByteArray(size)
        raf.seek(start)
        raf.readFully(bytes)
        // ISO-8859-1 mapeia 1 byte -> 1 char, então os índices coincidem com os bytes do arquivo.
        val text = String(bytes, Charsets.ISO_8859_1)
        val o = (occ - start).toInt()

        val lt = text.lastIndexOf("<script", o, ignoreCase = true)
        if (lt < 0) return null
        val gt = text.indexOf('>', lt)
        if (gt < 0 || gt < o) return null
        if (!TYPE_ATTR.containsMatchIn(text.substring(lt, gt + 1))) return null

        val end = text.indexOf("</script", gt + 1, ignoreCase = true)
        if (end < 0 || end - (gt + 1) > MAX_MANIFEST_BYTES) {
            throw ManifestException("o bloco quil+json não termina (limite de ${MAX_MANIFEST_BYTES / 1024 / 1024} MB)")
        }
        val raw = text.substring(gt + 1, end).toByteArray(Charsets.ISO_8859_1)
        return String(raw, Charsets.UTF_8)
    }

    // ---------------------------------------------------------------- validação

    internal fun parse(json: String): ManifestScan {
        val obj = try {
            JSONObject(json.trim().trimStart(Char(0xFEFF)))
        } catch (e: JSONException) {
            return ManifestScan.Invalid("JSON inválido (${e.message})")
        }
        val warnings = mutableListOf<String>()
        try {
            val id = requiredString(obj, "id")
            if (!ID_REGEX.matches(id)) {
                throw ManifestException("id inválido: use 2 a 64 caracteres [a-z 0-9 . _ -], começando por letra ou número")
            }
            val name = requiredString(obj, "name").trim()
            if (name.isEmpty() || name.length > 40 || name.any { it.isISOControl() }) {
                throw ManifestException("name inválido: de 1 a 40 caracteres, sem caracteres de controle")
            }
            val version = requiredString(obj, "version").trim()
            if (!VERSION_REGEX.matches(version)) {
                throw ManifestException("version inválida: até 24 caracteres [A-Z a-z 0-9 . _ + -]")
            }
            val description = optionalString(obj, "description").trim().take(200)
                .filterNot { it.isISOControl() && it != '\n' }

            val (known, unknown) = parsePermissions(obj.opt("permissions"))
            val icon = parseIcon(obj.opt("icon"), warnings)
            val entry = parseEntry(obj.opt("entry"))
            val minQuil = optionalString(obj, "minQuil").trim()
            if (minQuil.isNotEmpty() && !Regex("\\d{1,3}(\\.\\d{1,4}){0,2}").matches(minQuil)) throw ManifestException("minQuil deve ser uma versão como \"3.0.0\"")
            val requires = parseRequirements(obj.opt("requires"))
            val optional = features(obj.opt("optional"), "optional")
            val developer = parseDeveloper(obj.opt("developer"))
            val runtimes = strings(obj.opt("runtimes"), "runtimes", 20, 40)
            val termux = strings(obj.opt("termuxPackages"), "termuxPackages", 100, 100)
            val dependencies = parseDependencies(obj.opt("dependencies"))
            val createdAt = parseCreated(obj.opt("created"), warnings)
            val display = parseWindowChoice(obj.opt("display"), "display", WindowPolicy::parseDisplay, "\"standard\" ou \"immersive\"", warnings)
            val zoom = parseWindowChoice(obj.opt("zoom"), "zoom", WindowPolicy::parseZoom, "\"fixed\" ou \"page\"", warnings)
            val legacy = obj.opt("legacy") as? Boolean
            return ManifestScan.Found(
                QuilManifest(
                    id, name, version, description, icon, known, unknown, warnings, entry, minQuil, requires, optional,
                    developer, runtimes, termux, dependencies, createdAt, display, zoom, legacy, obj.opt("threads") == true,
                    AppIntegration.parse(obj, warnings),
                ),
            )
        } catch (e: ManifestException) {
            return ManifestScan.Invalid(e.message ?: "manifesto inválido")
        }
    }

    /** `display` e `zoom`: opcionais; valor que o Quil não conhece nunca recusa o app, só avisa e fica o padrão. */
    private fun parseWindowChoice(raw: Any?, field: String, parse: (String) -> String?, allowed: String, warnings: MutableList<String>): String {
        if (raw == null || raw === JSONObject.NULL) return ""
        val text = raw as? String
        val value = text?.let(parse)
        if (value == null) warnings += "$field ignorado: use $allowed; fica o padrão"
        return value.orEmpty()
    }

    private fun strings(raw: Any?, field: String, max: Int, maxLength: Int): List<String> {
        if (raw == null || raw === JSONObject.NULL) return emptyList()
        val arr = raw as? JSONArray ?: throw ManifestException("$field deve ser uma lista de textos")
        if (arr.length() > max) throw ManifestException("$field tem itens demais (máx. $max)")
        return (0 until arr.length()).map { i ->
            val s = (arr.opt(i) as? String)?.trim() ?: throw ManifestException("$field[$i] deve ser texto")
            if (s.isEmpty() || s.length > maxLength || s.any { it.isISOControl() }) throw ManifestException("$field[$i] inválido")
            s
        }
    }

    private fun features(raw: Any?, field: String): List<String> = strings(raw, field, 30, 40).onEach {
        if (it !in Compatibility.FEATURES) throw ManifestException("$field: recurso desconhecido \"$it\" (use ${Compatibility.FEATURES.keys.joinToString()})")
    }

    private fun parseRequirements(raw: Any?): Requirements {
        if (raw == null || raw === JSONObject.NULL) return Requirements()
        val o = raw as? JSONObject ?: throw ManifestException("requires deve ser um objeto")
        fun int(k: String, max: Int): Int {
            if (!o.has(k)) return 0
            val v = o.opt(k) as? Int ?: throw ManifestException("requires.$k deve ser um número inteiro")
            if (v < 0 || v > max) throw ManifestException("requires.$k fora do intervalo")
            return v
        }
        return Requirements(
            android = int("android", 100), abis = strings(o.opt("abis"), "requires.abis", 8, 20),
            features = features(o.opt("features"), "requires.features"), memoryMb = int("memoryMb", 1_000_000), storageMb = int("storageMb", 10_000_000),
        )
    }

    private fun parseDependencies(raw: Any?): List<Dependency> {
        if (raw == null || raw === JSONObject.NULL) return emptyList()
        val arr = raw as? JSONArray ?: throw ManifestException("dependencies deve ser uma lista de objetos")
        if (arr.length() > 500) throw ManifestException("dependencies tem itens demais (máx. 500)")
        return (0 until arr.length()).map { i ->
            val o = arr.opt(i) as? JSONObject ?: throw ManifestException("dependencies[$i] deve ser um objeto")
            fun text(k: String, max: Int): String = optionalString(o, k).trim().also {
                if (it.length > max || it.any { c -> c.isISOControl() }) throw ManifestException("dependencies[$i].$k inválido")
            }
            val name = text("name", 100).ifEmpty { throw ManifestException("dependencies[$i].name é obrigatório") }
            val path = text("path", 300)
            val sha = text("sha256", 64).lowercase()
            if (path.isNotEmpty() && (path.startsWith("/") || path.split('/').any { it == ".." || it == "." || it.isEmpty() } || path.contains('\\'))) {
                throw ManifestException("dependencies[$i].path: caminho relativo dentro do pacote")
            }
            if (sha.isNotEmpty() && !Regex("[0-9a-f]{64}").matches(sha)) throw ManifestException("dependencies[$i].sha256: 64 caracteres hexadecimais")
            if (path.isNotEmpty() && sha.isEmpty()) throw ManifestException("dependencies[$i]: quem informa path precisa informar sha256")
            Dependency(name, text("version", 40), path, sha, text("license", 60))
        }
    }

    /** `created`: instante ISO-8601 com fuso. O que não servir é ignorado com aviso (nunca recusa o app). */
    private fun parseCreated(raw: Any?, warnings: MutableList<String>): Long {
        if (raw == null || raw === JSONObject.NULL) return AppDates.UNKNOWN
        val text = raw as? String
        if (text == null) { warnings += "created ignorado: deve ser texto, como 2026-03-01T12:00:00Z; a criação ficará desconhecida"; return AppDates.UNKNOWN }
        val declared = AppDates.parseDeclared(text)
        declared.ignoredReason?.let { warnings += "$it; a criação ficará desconhecida" }
        return declared.millis
    }

    private fun parseDeveloper(raw: Any?): String {
        if (raw == null || raw === JSONObject.NULL) return ""
        val text = when (raw) {
            is String -> raw
            is JSONObject -> listOf(optionalString(raw, "name"), optionalString(raw, "url")).filter { it.isNotBlank() }.joinToString(" · ")
            else -> throw ManifestException("developer deve ser texto ou {name, url}")
        }
        return text.filterNot { it.isISOControl() }.trim().take(120)
    }

    private fun requiredString(obj: JSONObject, key: String): String {
        val v = obj.opt(key)
        if (v == null || v === JSONObject.NULL) throw ManifestException("campo obrigatório ausente: $key")
        return v as? String ?: throw ManifestException("o campo $key deve ser texto")
    }

    private fun optionalString(obj: JSONObject, key: String): String {
        val v = obj.opt(key)
        if (v == null || v === JSONObject.NULL) return ""
        return v as? String ?: throw ManifestException("o campo $key deve ser texto")
    }

    /** Caminho relativo de um .html dentro do pacote: sem "..", sem barra inicial. */
    private fun parseEntry(raw: Any?): String? {
        if (raw == null || raw === JSONObject.NULL) return null
        val s = (raw as? String)?.trim() ?: throw ManifestException("entry deve ser texto")
        if (s.isEmpty()) return null
        if (!ENTRY_REGEX.matches(s) || s.split('/').any { it == ".." || it == "." || it.isEmpty() } || !(s.endsWith(".html") || s.endsWith(".htm"))) {
            throw ManifestException("entry inválido: use um caminho relativo para um .html, ex.: \"index.html\" ou \"app/main.html\"")
        }
        return s
    }

    private fun parsePermissions(raw: Any?): Pair<List<String>, List<String>> {
        if (raw == null || raw === JSONObject.NULL) return emptyList<String>() to emptyList()
        val arr = raw as? JSONArray ?: throw ManifestException("permissions deve ser uma lista de textos")
        if (arr.length() > MAX_PERMISSIONS) throw ManifestException("permissions tem itens demais (máx. $MAX_PERMISSIONS)")
        val known = LinkedHashSet<String>()
        val unknown = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val s = (arr.opt(i) as? String)?.trim() ?: throw ManifestException("permissions[$i] deve ser texto")
            if (s.isEmpty() || s.length > 64 || s.any { it.isISOControl() }) {
                throw ManifestException("permissions[$i] inválida")
            }
            if (QuilPermission.fromId(s) != null) known += s else unknown += s
        }
        return known.toList() to unknown.toList()
    }

    private fun parseIcon(raw: Any?, warnings: MutableList<String>): ByteArray? {
        if (raw == null || raw === JSONObject.NULL) return null
        val s = (raw as? String)?.trim()
        if (s.isNullOrEmpty()) return null
        val b64 = if (s.startsWith("data:", ignoreCase = true)) s.substringAfter("base64,", "") else s
        if (b64.length > MAX_ICON_BYTES * 2) {
            warnings += "ícone ignorado: grande demais"
            return null
        }
        val bytes = try {
            Base64.getMimeDecoder().decode(b64)
        } catch (_: IllegalArgumentException) {
            warnings += "ícone ignorado: base64 inválido"
            return null
        }
        if (bytes.size > MAX_ICON_BYTES) {
            warnings += "ícone ignorado: maior que ${MAX_ICON_BYTES / 1024} KB"
            return null
        }
        if (!looksLikeImage(bytes)) {
            warnings += "ícone ignorado: use PNG, JPEG ou WebP"
            return null
        }
        return bytes
    }

    internal fun looksLikeImage(b: ByteArray): Boolean {
        if (b.size < 12) return false
        val png = b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()
        val jpeg = b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()
        val webp = String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP"
        return png || jpeg || webp
    }
}
