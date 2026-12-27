package com.santiovox.quilproduction.importer

import com.santiovox.quilproduction.runtime.isLink
import com.santiovox.quilproduction.runtime.tree
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import com.santiovox.quilproduction.runtime.files

/**
 * Transforma arquivos que não são uma página (script, programa de DOS, .bat, planilha, vídeo, modelo 3D, um projeto inteiro...) num app do Quil:
 * uma pasta com `index.html`, `quil.json`, `abrir.json` e os originais, intactos, em `arquivo/`. Quem abre é o runtime `abridor`.
 */
object Wrappers {
    class Wrapped(val main: String?, val files: Int, val notes: List<String>)

    private class Item(val path: String, val size: Long, val format: FormatSniffer.Format)

    /** Tipos que FAZEM alguma coisa sozinhos: se só houver um na pasta, é ele que abre. */
    private val RUNNABLE = setOf("windows", "dos", "disk", "flash", "react", "batch", "code", "wasm", "epub", "office")
    private val PREFERRED = listOf("main.py", "__main__.py", "app.py", "run.py", "src/app.tsx", "src/app.jsx", "app.tsx", "app.jsx", "index.tsx", "index.jsx", "main.tsx", "main.jsx", "index.js", "main.js", "app.js", "index.ts", "main.ts",
        "main.c", "main.cpp", "main.go", "main.java", "main.lua", "main.rb", "index.php", "autoexec.bat", "autorun.bat", "start.bat", "iniciar.bat", "run.bat", "jogar.bat", "jogo.bat", "go.bat", "play.bat")
    private const val MAX_LISTED = 5000

    /** [dir] já tem os originais em `arquivo/`. [forced] é usado quando o próprio importador já sabe o formato (ex.: um EPUB extraído). */
    fun wrap(dir: File, template: String, id: String, title: String, forced: Pair<String, FormatSniffer.Format>? = null, wanted: String? = null): Wrapped {
        val root = File(dir, FOLDER)
        val items = root.files().take(MAX_LISTED).map { f ->
            val path = f.relativeTo(root).invariantSeparatorsPath
            Item(path, f.length(), if (forced?.first == path) forced.second else FormatSniffer.sniff(f, f.name))
        }.sortedWith(compareBy({ it.path.count { c -> c == '/' } }, { it.path.lowercase() })).toList()
        if (items.isEmpty()) throw ImportException("Não há arquivos para abrir.")
        val main = forced?.first ?: wanted?.takeIf { w -> items.any { it.path == w } } ?: chooseMain(items)
        val used = (if (main != null) items.filter { it.path == main } else items) + items.filter { it.format.kind in RUNNABLE }
        val runtimes = linkedSetOf("abridor")
        val permissions = linkedSetOf<String>()
        for (f in used.map { it.format }) when (f.kind) {
            // "linux" (a máquina x86 inteira) só é pedida se a pessoa escolher o FreeDOS ou se for uma imagem de disco
            "dos", "disk", "batch" -> { permissions += "linux"; runtimes += "dos"; if (f.kind == "batch") runtimes += "windows" }
            "windows" -> { runtimes += "windows"; permissions += "termux"; permissions += "network.internet" } // o Linux só é usado por programas de 64 bits e .NET
            "flash" -> runtimes += "ruffle"
            "react" -> { runtimes += "react"; runtimes += "typescript" }
            "code" -> when (f.lang) {
                "python" -> runtimes += "pyodide"
                "javascript" -> Unit
                "typescript" -> runtimes += "typescript"
                else -> { permissions += "termux"; permissions += "network.internet" }
            }
        }
        if (items.any { it.format.kind in setOf("report", "unknown") }) permissions += "storage.files" // "Guardar uma cópia"
        File(dir, "index.html").writeText(template, Charsets.UTF_8)
        File(dir, "abrir.json").writeText(
            JSONObject().put("title", title).put("main", main ?: JSONObject.NULL)
                .put("files", JSONArray(items.map { json(it) })).toString(), Charsets.UTF_8,
        )
        File(dir, "quil.json").writeText(
            JSONObject().put("id", id).put("name", title.take(40)).put("version", "1").put("entry", "index.html").put("zoom", "fixed")
                .put("description", items.firstOrNull { it.path == main }?.format?.label ?: "${items.size} arquivos")
                .put("permissions", JSONArray(permissions.toList())).put("runtimes", JSONArray(runtimes.toList())).toString(1), Charsets.UTF_8,
        )
        val notes = buildList {
            add(if (main != null) "abre como: ${items.first { it.path == main }.format.label} ($main)" else "${items.size} arquivos: o app mostra a lista e abre cada um")
            items.filter { it.format.kind == "windows" }.take(3).forEach { add("${it.path}: ${it.format.label}. ${it.format.reason}") }
        }
        return Wrapped(main, items.size, notes)
    }

    private fun json(i: Item): JSONObject {
        val f = i.format
        val details = JSONObject(f.details)
        if (f.reason.isNotEmpty()) details.put("motivo", f.reason)
        if (f.paths.isNotEmpty()) details.put("caminhos", JSONArray(f.paths))
        return JSONObject().put("path", i.path).put("size", i.size).put("kind", f.kind).put("label", f.label).put("lang", f.lang).put("details", details)
    }

    private fun chooseMain(items: List<Item>): String? {
        if (items.size == 1) return items[0].path
        PREFERRED.forEach { p -> items.firstOrNull { it.path.equals(p, true) && it.format.kind in RUNNABLE }?.let { return it.path } }
        // na mesma ordem de importância, o único programa da pasta (sem contar instaladores e bibliotecas de outras pastas)
        for (kind in RUNNABLE) {
            val hits = items.filter { it.format.kind == kind && !Regex("(^|/)([^/]*(setup|install|instalar|redist|crash|patch)|unins|vc_?red|dxsetup|dotnet|oalinst|readme|leia-?me|config)[^/]*$", RegexOption.IGNORE_CASE).containsMatchIn(it.path) }
            if (hits.size == 1) return hits[0].path
            if (hits.size > 1) return null
        }
        return null
    }

    // ------------------------------------------------------------------ página de entrada de um pacote sem manifesto

    /**
     * A página inicial de um site sem manifesto: index/default/home na raiz (qualquer caixa), a única página, a página de quadros, a que mais
     * liga para as outras ou, se o site está numa subpasta (`dist/`, `public/`...), a dela. null = o pacote não tem página nenhuma.
     */
    fun findEntry(dir: File): Pair<String, String?>? {
        val pages = dir.walkTopDown().onEnter { !it.isLink() && it.name !in setOf("node_modules", ".git", ".svn", "__pycache__") }
            .filter { it.isFile && it.extension.lowercase() in setOf("html", "htm", "xhtml", "shtml", "hta") }.take(3000)
            .map { it.relativeTo(dir).invariantSeparatorsPath to it }.toList()
        if (pages.isEmpty()) return null
        val byDepth = pages.groupBy { it.first.count { c -> c == '/' } }.toSortedMap()
        for ((depth, list) in byDepth) {
            for (name in com.santiovox.quilproduction.runtime.StaticFiles.INDEXES) {
                val hits = list.filter { it.second.name.equals(name, true) }
                val best = hits.minByOrNull { h -> listOf("dist", "build", "out", "public", "www", "site", "htdocs", "public_html", "docs").indexOf(h.first.substringBefore('/').lowercase()).let { if (it < 0) 99 else it } }
                if (best != null) return best.first to (if (depth > 0) "a página inicial está em ${best.first}" else null)
            }
        }
        val top = byDepth.values.first()
        if (top.size == 1) return top[0].first to null
        val read = top.take(400).associate { (p, f) -> p to runCatching { f.inputStream().use { s -> String(s.readNBytesCompat(200_000), Charsets.ISO_8859_1) } }.getOrDefault("").lowercase() }
        val frames = read.entries.firstOrNull { "<frameset" in it.value }?.key
        val names = top.map { it.second.name.lowercase() }
        val chosen = frames ?: read.maxByOrNull { (p, html) -> names.count { it != p.substringAfterLast('/').lowercase() && it in html } }!!.key
        return chosen to "o site não tem index.html; a página inicial escolhida foi $chosen (a que leva às outras)"
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val b = ByteArray(n)
        var at = 0
        while (at < n) { val r = read(b, at, n - at); if (r < 0) break; at += r }
        return b.copyOf(at)
    }

    /** O que um zip é quando não é um site: devolve a explicação para recusar, o formato para embrulhar, ou null. */
    fun special(dir: File): FormatSniffer.Format? {
        fun has(name: String) = File(dir, name).exists()
        val names = dir.list().orEmpty()
        return when {
            has(QuilPatchFormat.MANIFEST) -> refuse("Atualização de app (.quilpatch)", "Ela se aplica a um app já instalado.", "Abra os detalhes do app e escolha aplicar o arquivo de atualização.")
            has("AndroidManifest.xml") && names.any { it.endsWith(".dex") } -> refuse("Aplicativo Android (APK)", "Um APK é instalado pelo próprio Android, não pelo Quil.", "Abra o arquivo pelo gerenciador de arquivos do aparelho.")
            names.any { it.endsWith(".apk", true) } && names.none { it.endsWith(".html", true) } -> refuse("Pacote de aplicativo Android", "Contém APKs, que são instalados pelo Android, não pelo Quil.", "Use o instalador do aparelho.")
            has("[Content_Types].xml") || (has("content.xml") && has("mimetype")) -> FormatSniffer.Format("office", "Documento do Office")
            has("META-INF/container.xml") -> FormatSniffer.Format("epub", "Livro (EPUB)")
            has("META-INF/MANIFEST.MF") && dir.tree().take(4000).any { it.extension == "class" } && findEntry(dir) == null ->
                refuse("Programa Java (JAR)", "É Java já compilado.", "No Linux nativo do Quil: pkg install openjdk-17 e java -jar arquivo.jar (programas de texto). Com o código-fonte .java, importe a fonte.")
            else -> null
        }
    }

    private fun refuse(label: String, reason: String, vararg paths: String) = FormatSniffer.Format("report", label, reason = reason, paths = paths.toList())

    /** Frase para a tela de erro: o que é, por que não abre e o que dá para fazer. */
    fun explain(f: FormatSniffer.Format): String = buildString {
        append(f.label).append(". ").append(f.reason)
        f.details.forEach { (k, v) -> append("\n").append(k).append(": ").append(v) }
        if (f.paths.isNotEmpty()) append("\n\nO que dá para fazer:").also { f.paths.forEach { p -> append("\n• ").append(p) } }
    }

    /** Projeto que ainda precisa ser compilado (Vite, Next, CRA): abriria uma página em branco sem explicação. */
    fun sourceProjectNotice(dir: File, entry: File): String? {
        if (!File(dir, "package.json").isFile) return null
        val html = runCatching { entry.readText() }.getOrDefault("")
        return if (Regex("""src\s*=\s*["'][^"']+\.(tsx?|jsx|vue|svelte)["']""").containsMatchIn(html))
            "este é o CÓDIGO-FONTE de um projeto que precisa ser compilado (npm run build). Se abrir em branco, importe a pasta gerada (dist ou build) ou os arquivos .jsx/.tsx" else null
    }

    @Throws(IOException::class)
    fun moveInto(dir: File) {
        val inner = File(dir.parentFile, dir.name + ".in")
        if (!dir.renameTo(inner)) throw IOException("não foi possível preparar a pasta")
        dir.mkdirs()
        if (!inner.renameTo(File(dir, FOLDER))) throw IOException("não foi possível preparar a pasta")
    }

    const val FOLDER = "arquivo"
}
