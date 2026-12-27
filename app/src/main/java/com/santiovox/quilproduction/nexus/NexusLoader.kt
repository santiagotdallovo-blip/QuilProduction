package com.santiovox.quilproduction.nexus

import com.santiovox.quilproduction.data.AppEntity
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Blocos `<script type="...">` inertes de um HTML grande, achados por bytes e sem carregar o arquivo inteiro. */
object InertBlocks {
    class Block(val attrs: String, val text: String)
    class TooLarge(val type: String) : Exception("bloco $type grande demais")

    private const val MAX_BLOCK_BYTES = 600_000
    private const val MAX_HITS = 64

    fun find(file: File, type: String): List<Block> {
        val needle = type.lowercase().toByteArray(Charsets.US_ASCII)
        val attr = Regex("""\btype\s*=\s*(["'])\s*${Regex.escape(type)}\s*\1""", RegexOption.IGNORE_CASE)
        val out = ArrayList<Block>()
        RandomAccessFile(file, "r").use { raf ->
            var from = 0L
            var guard = 0
            while (guard++ < MAX_HITS * 4 && out.size < MAX_HITS) {
                val occ = indexOf(raf, needle, from) ?: break
                val block = extract(raf, occ, attr, type)
                from = (block?.second ?: occ) + 1
                block?.first?.let { out += it }
            }
        }
        return out
    }

    private fun indexOf(raf: RandomAccessFile, needle: ByteArray, from: Long): Long? {
        val chunk = ByteArray(256 * 1024)
        val length = raf.length()
        var pos = from
        while (pos < length) {
            val n = minOf(chunk.size.toLong(), length - pos).toInt()
            raf.seek(pos)
            raf.readFully(chunk, 0, n)
            outer@ for (i in 0..(n - needle.size)) {
                for (j in needle.indices) {
                    var b = chunk[i + j].toInt() and 0xFF
                    if (b in 'A'.code..'Z'.code) b += 32
                    if (b != needle[j].toInt()) continue@outer
                }
                return pos + i
            }
            if (pos + n >= length) return null
            pos += n - (needle.size - 1)
        }
        return null
    }

    private fun extract(raf: RandomAccessFile, occ: Long, attr: Regex, type: String): Pair<Block, Long>? {
        val back = 4096L
        val start = maxOf(0L, occ - back)
        val size = minOf((occ - start) + MAX_BLOCK_BYTES + 8192L, raf.length() - start).toInt()
        val bytes = ByteArray(size)
        raf.seek(start)
        raf.readFully(bytes)
        // ISO-8859-1: 1 byte = 1 caractere, então os índices coincidem com os bytes do arquivo
        val text = String(bytes, Charsets.ISO_8859_1)
        val o = (occ - start).toInt()
        val lt = text.lastIndexOf("<script", o, ignoreCase = true)
        if (lt < 0) return null
        val gt = text.indexOf('>', lt)
        if (gt < 0 || gt < o) return null
        val open = text.substring(lt, gt + 1)
        if (!attr.containsMatchIn(open)) return null
        val end = text.indexOf("</script", gt + 1, ignoreCase = true)
        if (end < 0 || end - (gt + 1) > MAX_BLOCK_BYTES) throw TooLarge(type)
        val raw = text.substring(gt + 1, end).toByteArray(Charsets.ISO_8859_1)
        return Block(open, String(raw, Charsets.UTF_8)) to (start + end)
    }
}

/** Leituras de texto do código de uma ferramenta (as mesmas regras de `exportsName` do validador). */
object ToolCode {
    /**
     * Exports de um módulo WebAssembly (nome -> tipo: 0 função, 1 tabela, 2 memória, 3 global), lidos da seção 7 sem
     * instanciar nada. null = não é um módulo wasm válido o bastante para ler.
     */
    fun wasmExports(b: ByteArray): Map<String, Int>? {
        if (b.size < 8 || b[0] != 0.toByte() || b[1] != 0x61.toByte() || b[2] != 0x73.toByte() || b[3] != 0x6d.toByte()) return null
        var i = 8
        fun leb(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                if (i >= b.size || shift > 35) throw IllegalArgumentException("LEB128 inválido")
                val x = b[i++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl shift)
                if (x and 0x80 == 0) return r
                shift += 7
            }
        }
        return try {
            val out = LinkedHashMap<String, Int>()
            while (i < b.size) {
                val id = b[i++].toInt() and 0xff
                val size = leb().toInt()
                val end = i + size
                if (size < 0 || end > b.size) return null
                if (id == 7) {
                    val n = leb().toInt()
                    repeat(n) {
                        val len = leb().toInt()
                        if (len < 0 || i + len > end) return null
                        val name = String(b, i, len, Charsets.UTF_8)
                        i += len
                        val kind = b[i++].toInt() and 0xff
                        leb()
                        out[name] = kind
                    }
                }
                i = end
            }
            out
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Motivo pelo qual o módulo não cumpre a ABI quil-wasm/1 para [handler] (null = cumpre). */
    fun wasmProblem(bytes: ByteArray, handler: String): String? {
        val ex = wasmExports(bytes) ?: return "não é um módulo WebAssembly legível"
        if (ex["memory"] != 2) return "o módulo wasm não exporta memory"
        if (handler == "_start") return if (ex["_start"] == 0) null else "comando WASI sem _start exportado"
        if (ex[handler] != 0) return "o handler «$handler» não é exportado pelo módulo wasm"
        if (ex["quil_alloc"] != 0) return "o módulo wasm não exporta quil_alloc(len) (ABI quil-wasm/1)"
        return null
    }

    private fun strip(code: String): String =
        code.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ").replace(Regex("(^|[^:\\\\])//[^\\n]*"), "$1 ")

    fun exportsName(code: String, name: String): Boolean {
        val text = strip(code)
        val n = Regex.escape(name)
        if (Regex("\\bexport\\s+(?:async\\s+)?function\\s*\\*?\\s*$n\\b").containsMatchIn(text)) return true
        if (Regex("\\bexport\\s+(?:const|let|var|class)\\s+$n\\b").containsMatchIn(text)) return true
        for (m in Regex("\\bexport\\s*\\{([^}]*)\\}").findAll(text)) {
            for (item in m.groupValues[1].split(',')) {
                val parts = item.trim().split(Regex("\\s+as\\s+"))
                if ((parts.getOrNull(1) ?: parts[0]).trim() == name) return true
            }
        }
        if (Regex("\\b(?:module\\.)?exports\\.$n\\s*=").containsMatchIn(text) || Regex("\\b(?:module\\.)?exports\\[\\s*[\"']$n[\"']\\s*\\]\\s*=").containsMatchIn(text)) return true
        val cjs = Regex("\\bmodule\\.exports\\s*=\\s*\\{([\\s\\S]*?)\\}").find(text) ?: return false
        return Regex("(?:^|[,{\\s])$n\\s*(?:[,:}(]|$)").containsMatchIn(cjs.groupValues[1])
    }

    fun pythonDef(code: String, name: String): Boolean =
        Regex("^\\s*(?:async\\s+)?def\\s+${Regex.escape(name)}\\s*\\(", RegexOption.MULTILINE).containsMatchIn(code)

    /** O módulo usa a sintaxe `import`/`export` (ES module)? Senão é CommonJS. */
    fun isEsModule(code: String): Boolean {
        val text = strip(code)
        return Regex("(^|[\\n;])\\s*(export\\s|import\\s*[\\w{*'\"])").containsMatchIn(text)
    }
}

/** Uma ferramenta do contrato, depois de conferir que os arquivos que ela promete existem. */
class LoadedTool(val contract: ToolContract, val ready: Boolean, val reason: String?)

class LoadedExports(
    val sha256: String,
    val tools: List<LoadedTool>,
    val problems: List<ToolProblem>,
    val fileProblems: List<String>,
    /** "arquivo" (quil.exports.json), "bloco" (HTML) ou "" (o app não oferece nada). */
    val source: String,
) {
    companion object {
        val NONE = LoadedExports("", emptyList(), emptyList(), emptyList(), "")
    }

    val declares: Boolean get() = source.isNotEmpty()
}

/** O código de uma ferramenta, pronto para o executor. */
class ToolSource(val text: String, val bytes: ByteArray)

/**
 * Lê `quil.exports.json` (ou o bloco inerte equivalente do HTML) de um app instalado e confere os arquivos prometidos.
 * O Quil só anuncia uma ferramenta depois disto (V5 R4). Resultado guardado por hash do pacote: o catálogo não relê o disco a
 * cada mudança de permissão.
 */
class NexusLoader(private val www: (String) -> File) {
    private class Cached(val key: String, val loaded: LoadedExports)

    private val cache = ConcurrentHashMap<String, Cached>()

    private fun key(app: AppEntity) = "${app.sha256}|${app.updatedAt}|${app.kind}|${app.entry}"

    fun forget(appId: String) {
        cache.remove(appId)
    }

    fun load(app: AppEntity): LoadedExports {
        val k = key(app)
        cache[app.id]?.let { if (it.key == k) return it.loaded }
        val loaded = runCatching { read(app) }.getOrElse { LoadedExports("", emptyList(), emptyList(), listOf("falha ao ler as ferramentas: ${it.message}"), "arquivo") }
        cache[app.id] = Cached(k, loaded)
        return loaded
    }

    private class Raw(val text: String, val where: String, val inline: Map<String, String>)

    private fun read(app: AppEntity): LoadedExports {
        val dir = www(app.id)
        val fromFile = File(dir, EXPORTS_FILE).takeIf { app.isBundle && it.isFile }?.let {
            if (it.length() > NexusLimits.MAX_FILE_BYTES) return LoadedExports("", emptyList(), emptyList(), listOf("$EXPORTS_FILE passa de ${NexusLimits.MAX_FILE_BYTES / 1024} KiB"), "arquivo")
            Raw(it.readText(Charsets.UTF_8), "arquivo", emptyMap())
        }
        val html = File(dir, if (app.isBundle) app.entry else "index.html")
        val blocks = if (html.isFile) try { InertBlocks.find(html, EXPORTS_BLOCK_TYPE) } catch (e: InertBlocks.TooLarge) {
            return LoadedExports("", emptyList(), emptyList(), listOf("o bloco $EXPORTS_BLOCK_TYPE é grande demais"), "bloco")
        } else emptyList()
        val fromBlock = if (blocks.isEmpty()) null else {
            if (blocks.map { it.text.trim() }.toSet().size > 1) return LoadedExports("", emptyList(), emptyList(), listOf("há mais de um bloco $EXPORTS_BLOCK_TYPE com conteúdo diferente; nenhum foi aceito (duplicidade ambígua)"), "bloco")
            val tools = try { InertBlocks.find(html, TOOL_BLOCK_TYPE) } catch (e: InertBlocks.TooLarge) { emptyList() }
            val inline = HashMap<String, String>()
            for (b in tools) Regex("""\bid\s*=\s*(["'])([A-Za-z][A-Za-z0-9_-]{0,63})\1""").find(b.attrs)?.let { inline.putIfAbsent(it.groupValues[2], b.text) }
            Raw(blocks.first().text, "bloco", inline)
        }
        if (fromFile != null && fromBlock != null && Canonical.text(runCatching { JSONObject(fromFile.text) }.getOrNull()) != Canonical.text(runCatching { JSONObject(fromBlock.text) }.getOrNull())) {
            return LoadedExports("", emptyList(), emptyList(), listOf("o pacote traz $EXPORTS_FILE e um bloco no HTML com conteúdo diferente; nenhum foi aceito (duplicidade ambígua)"), "arquivo")
        }
        val raw = fromFile ?: fromBlock ?: return LoadedExports.NONE
        val parsed = NexusContractParser.parse(raw.text)
        val inline = fromBlock?.inline ?: emptyMap()
        val tools = parsed.tools.map { check(app, dir, it, inline) }
        return LoadedExports(parsed.sha256, tools, parsed.problems, parsed.fileProblems, raw.where)
    }

    /** Resolve [entry] dentro de [dir]; null se sair dela. */
    private fun inside(dir: File, entry: String): File? {
        val f = File(dir, entry.removePrefix("./")).canonicalFile
        return f.takeIf { it.path.startsWith(dir.canonicalPath + File.separator) }
    }

    private fun check(app: AppEntity, dir: File, t: ToolContract, inline: Map<String, String>): LoadedTool {
        fun no(reason: String) = LoadedTool(t, false, reason)
        NexusRuntimes.unsupportedReason(t.runtime)?.let { return no(it) }
        if ((t.runtime == "wasm" || t.runtime == "shell") && t.network) return no("ferramentas ${t.runtime} rodam sem rede: o contrato não pode pedir network: true")
        if (t.entry.startsWith("#")) {
            val code = inline[t.entry.substring(1)] ?: return no("o bloco da ferramenta «${t.entry}» não existe no HTML")
            if (t.runtime == "wasm" || t.runtime == "shell") return no("ferramenta ${t.runtime} precisa de um arquivo no pacote")
            return handlerCheck(t, code)?.let(::no) ?: LoadedTool(t, true, null)
        }
        val file = inside(dir, t.entry)
        if (!app.isBundle || file == null || !file.isFile) return no("o arquivo «${t.entry}» não existe no pacote: o Quil não anuncia uma ferramenta sem o módulo")
        if (!NexusRuntimes.extensionOk(t.runtime, t.entry)) return no("«${t.entry}» não combina com o runtime ${t.runtime}")
        if (file.length() > NexusLimits.MAX_ENTRY_BYTES) return no("«${t.entry}» passa de ${NexusLimits.MAX_ENTRY_BYTES / 1000} mil bytes")
        if (t.runtime == "wasm") return ToolCode.wasmProblem(file.readBytes(), t.handler)?.let(::no) ?: LoadedTool(t, true, null)
        if (t.runtime == "shell") return if (file.length() > NexusRuntimes.MAX_SHELL_BYTES) no("o script «${t.entry}» passa de ${NexusRuntimes.MAX_SHELL_BYTES / 1000} mil bytes") else LoadedTool(t, true, null)
        return handlerCheck(t, file.readText(Charsets.UTF_8))?.let(::no) ?: LoadedTool(t, true, null)
    }

    private fun handlerCheck(t: ToolContract, code: String): String? {
        val ok = when (t.runtime) {
            "python" -> ToolCode.pythonDef(code, t.handler)
            "js", "node" -> ToolCode.exportsName(code, t.handler)
            else -> true
        }
        return if (ok) null else "o handler «${t.handler}» não é exportado por ${t.entry}"
    }

    /** Código da ferramenta, lido na hora da chamada. */
    fun source(app: AppEntity, t: ToolContract): ToolSource {
        val dir = www(app.id)
        if (t.entry.startsWith("#")) {
            val html = File(dir, if (app.isBundle) app.entry else "index.html")
            val tools = InertBlocks.find(html, TOOL_BLOCK_TYPE)
            val block = tools.firstOrNull { b -> Regex("""\bid\s*=\s*(["'])${Regex.escape(t.entry.substring(1))}\1""").containsMatchIn(b.attrs) }
                ?: throw NexusException("tool_failed", "O código da ferramenta ${t.id} não está mais no app")
            return ToolSource(block.text, block.text.toByteArray(Charsets.UTF_8))
        }
        val file = inside(dir, t.entry)?.takeIf { it.isFile && it.length() <= NexusLimits.MAX_ENTRY_BYTES }
            ?: throw NexusException("tool_failed", "O arquivo ${t.entry} da ferramenta ${t.id} não está mais no app")
        val bytes = file.readBytes()
        return ToolSource(String(bytes, Charsets.UTF_8), bytes)
    }

    companion object {
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Erro do Nexus com código estável (vira o `code` do erro que o app recebe). */
class NexusException(val code: String, message: String, val details: JSONObject? = null) : Exception(message)
