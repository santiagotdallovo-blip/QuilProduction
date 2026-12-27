package com.santiovox.quilproduction.importer

import java.io.File
import java.io.RandomAccessFile

/**
 * Diz o que um arquivo É pelos BYTES dele (a extensão só desempata texto, onde não há assinatura). Não executa nada e não confia em nada:
 * lê no máximo 64 KB do começo e, para .exe, os cabeçalhos. Sem dependência do Android (testado na JVM).
 */
object FormatSniffer {
    /**
     * [kind] é o abridor que atende o arquivo (ver assets/abridor/abridor.js) ou um tipo tratado pelo importador (html, zip, archive, mhtml...).
     * [details] vai para a tela, em pares "nome: valor".
     */
    class Format(val kind: String, val label: String, val lang: String = "", val details: Map<String, String> = emptyMap(), val paths: List<String> = emptyList(), val reason: String = "")

    const val HTML = "html"
    const val ZIP = "zip"
    const val ARCHIVE = "archive"
    const val MHTML = "mhtml"
    const val UNKNOWN = "unknown"

    /** Extensões de texto e o que fazer com elas. */
    private val TEXT = mapOf(
        "bat" to Format("batch", "Arquivo em lotes do Windows"), "cmd" to Format("batch", "Arquivo em lotes do Windows"),
        "py" to code("Python", "python"), "pyw" to code("Python", "python"), "js" to code("JavaScript", "javascript"), "mjs" to code("JavaScript", "javascript"),
        "cjs" to code("JavaScript", "javascript"), "ipynb" to code("Caderno Jupyter (Python)", "python"),
        "jsx" to Format("react", "Componente React"), "tsx" to Format("react", "Componente React"), "ts" to code("TypeScript", "typescript"), "c" to code("C", "c"), "cpp" to code("C++", "cpp"), "cc" to code("C++", "cpp"),
        "cxx" to code("C++", "cpp"), "go" to code("Go", "go"), "java" to code("Java", "java"), "lua" to code("Lua", "lua"), "pl" to code("Perl", "perl"), "rb" to code("Ruby", "ruby"),
        "php" to code("PHP", "php"), "sh" to code("Shell", "bash"), "bash" to code("Shell", "bash"),
        "csv" to Format("csv", "Tabela CSV"), "tsv" to Format("csv", "Tabela TSV"), "json" to Format("json", "JSON"), "geojson" to Format("json", "GeoJSON"),
        "md" to Format("markdown", "Markdown"), "markdown" to Format("markdown", "Markdown"), "obj" to Format("model3d", "Modelo 3D (OBJ)"),
        "ps1" to Format("report", "Script do PowerShell", reason = "O PowerShell é um programa do Windows e não existe no Android.", paths = listOf("Abrir como texto e pedir a uma IA que converta para Python, JavaScript ou .bat: os três rodam no Quil.")),
        "vbs" to Format("report", "Script VBScript", reason = "O VBScript só existe no Windows.", paths = listOf("Pedir a uma IA que converta para JavaScript ou .bat: os dois rodam no Quil.")),
    )

    private fun code(label: String, lang: String) = Format("code", label, lang)

    fun sniff(file: File, displayName: String?): Format {
        val head = ByteArray(minOf(64 * 1024L, file.length()).toInt())
        file.inputStream().use { var at = 0; while (at < head.size) { val n = it.read(head, at, head.size - at); if (n < 0) break; at += n } }
        val ext = displayName.orEmpty().substringAfterLast('.', "").lowercase()
        return binary(file, head, ext) ?: text(head, ext) ?: Format(UNKNOWN, "Arquivo de formato desconhecido", reason = "O Quil não reconheceu este formato pelo conteúdo.", paths = listOf("Ver os bytes, guardar uma cópia ou usar este arquivo como dado de um app feito para ele."))
    }

    private fun ByteArray.starts(vararg b: Int, at: Int = 0): Boolean = size >= at + b.size && b.indices.all { this[at + it] == b[it].toByte() }
    private fun ByteArray.ascii(at: Int, text: String): Boolean = size >= at + text.length && text.indices.all { this[at + it] == text[it].code.toByte() }

    private fun binary(file: File, h: ByteArray, ext: String): Format? = when {
        h.starts(0x50, 0x4B, 3, 4) || h.starts(0x50, 0x4B, 5, 6) -> Format(ZIP, "ZIP")
        h.ascii(0, "MZ") -> exe(file, h, ext)
        h.starts(0x7F, 0x45, 0x4C, 0x46) -> elf(h)
        h.starts(0, 0x61, 0x73, 0x6D) -> Format("wasm", "WebAssembly")
        h.ascii(0, "FWS") || h.ascii(0, "CWS") || h.ascii(0, "ZWS") -> Format("flash", "Flash (SWF ${h.getOrElse(3) { 0 }.toInt()})")
        h.ascii(0, "%PDF") -> Format("pdf", "PDF")
        h.starts(0x89, 0x50, 0x4E, 0x47) -> Format("image", "Imagem PNG")
        h.starts(0xFF, 0xD8, 0xFF) -> Format("image", "Imagem JPEG")
        h.ascii(0, "GIF8") -> Format("image", "Imagem GIF")
        h.ascii(0, "RIFF") && h.ascii(8, "WEBP") -> Format("image", "Imagem WebP")
        h.ascii(0, "RIFF") && h.ascii(8, "WAVE") -> Format("audio", "Áudio WAV")
        h.ascii(0, "RIFF") && h.ascii(8, "AVI") -> Format("video", "Vídeo AVI")
        h.ascii(4, "ftyp") -> when {
            h.ascii(8, "avif") || h.ascii(8, "avis") -> Format("image", "Imagem AVIF")
            h.ascii(8, "heic") || h.ascii(8, "heix") || h.ascii(8, "mif1") -> Format("image", "Imagem HEIF")
            h.ascii(8, "M4A") -> Format("audio", "Áudio M4A")
            else -> Format("video", "Vídeo MP4")
        }
        h.starts(0x1A, 0x45, 0xDF, 0xA3) -> Format("video", if (String(h, 0, minOf(64, h.size), Charsets.ISO_8859_1).contains("webm")) "Vídeo WebM" else "Vídeo Matroska")
        h.ascii(0, "ID3") || (h.size > 1 && h[0] == 0xFF.toByte() && (h[1].toInt() and 0xE6) == 0xE2) -> Format("audio", "Áudio MP3")
        h.ascii(0, "OggS") -> Format("audio", "Áudio Ogg")
        h.ascii(0, "fLaC") -> Format("audio", "Áudio FLAC")
        h.ascii(0, "BM") && h.size > 14 && h.starts(0, 0, 0, 0, at = 6) -> Format("image", "Imagem BMP")
        h.starts(0, 0, 1, 0) && ext == "ico" -> Format("image", "Ícone")
        h.ascii(0, "glTF") -> Format("model3d", "Modelo 3D (GLB)")
        h.ascii(0, "wOFF") || h.ascii(0, "wOF2") || h.ascii(0, "OTTO") || h.starts(0, 1, 0, 0, 0) -> Format("font", "Fonte")
        h.starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> Format(ARCHIVE, "7-Zip", "7z")
        h.starts(0x1F, 0x8B) -> Format(ARCHIVE, "GZip", "gz")
        h.ascii(0, "BZh") -> Format(ARCHIVE, "BZip2", "bz2")
        h.starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0) -> Format(ARCHIVE, "XZ", "xz")
        h.ascii(257, "ustar") -> Format(ARCHIVE, "TAR", "tar")
        h.ascii(0, "Rar!") -> Format(ARCHIVE, "RAR", "rar")
        h.ascii(0, "MSCF") -> Format(ARCHIVE, "CAB do Windows", "cab")
        h.ascii(2, "-lh") && h.size > 6 && h[6] == '-'.code.toByte() -> Format(ARCHIVE, "LHA", "lha")
        h.ascii(0, "070701") || h.ascii(0, "070702") || h.ascii(0, "070707") -> Format(ARCHIVE, "CPIO", "cpio")
        h.starts(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) && ext == "msi" -> msi(file)
        h.ascii(0, "SQLite format 3") -> Format("report", "Banco SQLite", reason = "É um banco de dados, não um app.", paths = listOf("Um app do Quil abre este banco com Quil.sql (importe-o pelo app que for usá-lo)."))
        h.ascii(0, "GGUF") -> Format("report", "Modelo de linguagem (GGUF)", reason = "É um modelo de IA, não um app.", paths = listOf("Abra um app de conversa do Quil e escolha este arquivo: Quil.llm carrega modelos GGUF no aparelho."))
        h.starts(0xCA, 0xFE, 0xBA, 0xBE) -> Format("report", "Classe Java", reason = "É código Java compilado.", paths = listOf("O Linux nativo do Quil tem o Java: use Quil.languages ou o terminal."))
        isIso(file) -> Format("disk", "Imagem de CD/DVD (ISO)")
        isBootDisk(h, file.length()) -> Format("disk", "Imagem de disco")
        h.size >= 84 && ext == "stl" -> Format("model3d", "Modelo 3D (STL)")
        // programa .COM do DOS: não tem assinatura; vale a extensão, o tamanho máximo de um segmento e não ser texto
        ext == "com" && file.length() <= 65280 && h.any { it == 0.toByte() || it.toInt() and 0xFF >= 0x80 } -> Format("dos", "Programa de DOS (.COM)")
        else -> null
    }

    private fun isIso(file: File): Boolean = file.length() > 0x8006 && RandomAccessFile(file, "r").use { r -> r.seek(0x8001); val b = ByteArray(5); r.readFully(b); String(b, Charsets.US_ASCII) == "CD001" }

    /** Setor de arranque (55 AA) numa imagem com tamanho de disquete ou múltiplo de setor com tabela de partições. */
    private fun isBootDisk(h: ByteArray, size: Long): Boolean {
        if (h.size < 512 || h[510] != 0x55.toByte() || h[511] != 0xAA.toByte() || size % 512 != 0L) return false
        val floppy = size in setOf(163840L, 184320L, 327680L, 368640L, 737280L, 1228800L, 1474560L, 1720320L, 2949120L)
        return floppy || (0 until 4).any { val t = h[446 + it * 16 + 4].toInt() and 0xFF; t != 0 && (h[446 + it * 16].toInt() and 0x7F) == 0 }
    }

    private fun elf(h: ByteArray): Format {
        val machine = if (h.size > 19) (h[18].toInt() and 0xFF) or ((h[19].toInt() and 0xFF) shl 8) else 0
        val arch = mapOf(3 to "x86 (32 bits)", 40 to "ARM (32 bits)", 62 to "x86-64", 183 to "ARM64", 243 to "RISC-V")[machine] ?: "máquina $machine"
        return Format("report", "Programa de Linux (ELF)", details = mapOf("Processador" to arch), reason = "É um programa de Linux compilado para $arch.",
            paths = listOf("No Linux nativo do Quil (terminal) ele roda se o processador for o deste aparelho.", "Com o código-fonte (.c, .cpp, .go), importe a fonte: o Quil compila e executa."))
    }

    /** MZ: programa de DOS puro, 16 bits (Windows 3), ou PE (Windows de 32/64 bits). */
    private fun exe(file: File, h: ByteArray, ext: String): Format {
        fun u16(b: ByteArray, o: Int) = if (o + 1 < b.size && o >= 0) (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) else 0
        fun u32(b: ByteArray, o: Int) = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)
        val reloc = u16(h, 0x18)
        val at = if (reloc >= 0x40 || u32(h, 0x3C) in 0x40..(file.length() - 4)) u32(h, 0x3C) else 0L
        val sig = if (at in 0x40..(file.length() - 4)) readAt(file, at, 264) else ByteArray(0)
        val name = if (ext == "scr") "Protetor de tela" else "Programa"
        return when {
            sig.ascii(0, "PE") && sig.starts(0, 0, at = 2) -> {
                val machine = mapOf(0x14C to "x86 (32 bits)", 0x8664 to "x64 (64 bits)", 0xAA64 to "ARM64", 0x1C4 to "ARM")[u16(sig, 4)] ?: "0x%x".format(u16(sig, 4))
                val plus = u16(sig, 24) == 0x20B
                val dll = u16(sig, 22) and 0x2000 != 0
                val driver = u16(sig, 24 + 68) == 1
                val subsystem = mapOf(1 to "driver", 2 to "janelas", 3 to "console (texto)")[u16(sig, 24 + 68)] ?: "outro"
                val net = u32(sig, 24 + (if (plus) 112 else 96) + 14 * 8) != 0L
                val packer = packer(file)
                val details = linkedMapOf("Processador" to machine, "Tipo" to subsystem, ".NET" to if (net) "sim" else "não").also { m -> packer?.let { m["Feito com"] = it } }
                val cpu = u16(sig, 4)
                val lang = when { net -> "net"; cpu == 0x14C -> "x86"; cpu == 0x8664 -> "x64"; cpu == 0xAA64 -> "arm64"; else -> "" }
                when {
                    driver -> Format("report", "Driver do Windows", details = details, reason = "É um driver: fala com o hardware do computador e só funciona dentro do Windows de verdade.", paths = listOf("Procure o programa que usa este driver: ele pode rodar sem o driver."))
                    dll && ext != "scr" -> Format("report", "Biblioteca do Windows (DLL)", details = details, reason = "É uma peça usada por outros programas; não abre sozinha.", paths = listOf("Importe a pasta (ou o ZIP) com o .exe que usa esta biblioteca: o Quil abre o programa com ela junto."))
                    lang.isEmpty() -> Format("report", "$name do Windows", details = details, reason = "É para o processador $machine, que nenhum motor do Quil executa.", paths = listOf("Procure a versão de 32 ou 64 bits (x86/x64) do mesmo programa."))
                    else -> Format("windows", "$name do Windows", lang, details = details, reason = when (lang) {
                        "x86" -> "Roda no Windows embutido do Quil (Wine), sem internet."
                        "net" -> "É .NET: roda com o Mono no Linux do Quil, que é baixado na primeira vez."
                        else -> "É de 64 bits: roda com o Wine no Linux do Quil, que é baixado na primeira vez."
                    }, paths = buildList {
                        if (packer == "Electron") add("É um app Electron: por dentro é HTML e JavaScript. Extraia a pasta resources/app (ou app.asar) e importe-a: fica muito mais leve.")
                        if (lang != "x86") add("Se existir a versão de 32 bits do mesmo programa, ela abre sem baixar nada.")
                        add("Programas que dependem de proteção contra cópia, anticheat ou driver próprio não funcionam.")
                    })
                }
            }
            sig.ascii(0, "NE") -> Format("windows", "$name do Windows 3.x (16 bits)", "win16", details = linkedMapOf("Processador" to "x86 (16 bits)", "Tipo" to "janelas"), reason = "Roda no Windows embutido do Quil (Wine), sem internet.",
                paths = listOf("Se não abrir, importe a imagem de disco (.img) do Windows 3.x com o programa instalado: a máquina virtual do Quil a inicia."))
            else -> Format("dos", "$name de DOS")
        }
    }

    /** Instalador MSI: o resumo do pacote diz o processador ("Intel;1033", "x64;1033", "Arm64;0"). */
    private fun msi(file: File): Format {
        val span = 4 shl 20
        val text = String(readAt(file, 0, span), Charsets.ISO_8859_1) + if (file.length() > span) String(readAt(file, maxOf(span.toLong(), file.length() - span), span), Charsets.ISO_8859_1) else ""
        val cpu = Regex("(Intel64|Intel|x64|AMD64|Arm64);\\d", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.lowercase()
        val lang = when (cpu) { "x64", "amd64" -> "x64"; "arm64" -> "arm64"; else -> "x86" }
        return Format("windows", "Instalador do Windows (MSI)", lang, details = linkedMapOf("Processador" to when (lang) { "x64" -> "x64 (64 bits)"; "arm64" -> "ARM64"; else -> "x86 (32 bits)" }, "Tipo" to "instalador"),
            reason = "O instalador roda com o Wine no Linux do Quil, que é baixado na primeira vez. Quando ele terminar, o programa instalado passa a abrir por aqui.")
    }

    private fun readAt(file: File, at: Long, n: Int): ByteArray = RandomAccessFile(file, "r").use { r ->
        r.seek(at)
        ByteArray(minOf(n.toLong(), file.length() - at).toInt()).also { r.readFully(it) }
    }

    /** Só reconhece marcas de texto dos empacotadores comuns nos primeiros e nos últimos 2 MB. */
    private fun packer(file: File): String? {
        val span = 2 shl 20
        val a = String(readAt(file, 0, span), Charsets.ISO_8859_1)
        val b = if (file.length() > span) String(readAt(file, maxOf(0, file.length() - span), span), Charsets.ISO_8859_1) else ""
        return listOf("Electron" to "electron.asar", "Electron" to "Electron/", "Inno Setup (instalador)" to "Inno Setup", "NSIS (instalador)" to "NullsoftInst", "PyInstaller (Python)" to "pyi-windows-manifest", "PyInstaller (Python)" to "_MEIPASS",
            "AutoIt" to "AutoIt v3", "7-Zip autoextraível" to "7zS.sfx", "UPX" to "UPX0").firstOrNull { (_, mark) -> mark in a || mark in b }?.first
    }

    /** Texto: com BOM, UTF-8, UTF-16 sem BOM (metade dos bytes nula) ou codificação antiga de 8 bits. */
    private fun text(h: ByteArray, ext: String): Format? {
        val s = when (encoding(h) ?: return null) {
            "utf-16le" -> String(h, Charsets.UTF_16LE)
            "utf-16be" -> String(h, Charsets.UTF_16BE)
            else -> String(h, Charsets.ISO_8859_1)
        }.removePrefix("\uFEFF").removePrefix("ï»¿")
        val low = s.lowercase()
        TEXT[ext]?.let { return it }
        if (ext == "stl" && low.trimStart().startsWith("solid")) return Format("model3d", "Modelo 3D (STL)")
        if (Regex("(?m)^content-type:\\s*multipart/related", RegexOption.IGNORE_CASE).containsMatchIn(s) || ext in setOf("mht", "mhtml")) return Format(MHTML, "Página salva (MHTML)")
        if (looksLikeHtml(low, ext)) return Format(HTML, "Página HTML")
        val first = low.trimStart()
        return when {
            first.startsWith("<svg") || (first.startsWith("<?xml") && "<svg" in low) -> Format("image", "Imagem SVG")
            first.startsWith("#!") -> first.lineSequence().first().let { l -> TEXT.values.firstOrNull { it.lang.isNotEmpty() && it.lang in l } ?: if ("node" in l) code("JavaScript", "javascript") else if ("sh" in l) code("Shell", "bash") else Format("text", "Texto") }
            first.startsWith("@echo") || first.startsWith("echo off") || Regex("(?m)^\\s*(@?echo off|goto \\w+|set /[ap] |%~dp0)").containsMatchIn(low) -> TEXT["bat"]
            (first.startsWith("{") || first.startsWith("[")) && s.trimEnd().let { it.endsWith("}") || it.endsWith("]") } -> TEXT["json"]
            else -> Format("text", "Texto")
        }
    }

    /** Marcadores de HTML, incluindo páginas antigas sem `<html>` (só `<title>`, `<frameset>`, `<table>`, `<font>`...). */
    fun looksLikeHtml(lower: String, ext: String = ""): Boolean {
        if (listOf("<html", "<!doctype html", "<body", "<head>", "<head ", "<frameset", "<canvas", "<main").any { it in lower }) return true
        val weak = listOf("<title", "<table", "<script", "<div", "<font", "<center", "<h1", "<p>", "<br", "<a href", "<img", "<form", "<style", "<meta", "<marquee", "<object", "<embed", "<applet").count { it in lower }
        return weak >= (if (ext in setOf("html", "htm", "xhtml", "shtml", "hta", "asp")) 1 else 2) || (lower.trimStart().startsWith("<") && weak >= 1 && !lower.trimStart().startsWith("<?xml") && !lower.trimStart().startsWith("<svg"))
    }

    /** null = não é texto. */
    fun encoding(h: ByteArray): String? {
        if (h.isEmpty()) return "utf-8"
        if (h.starts(0xFF, 0xFE)) return "utf-16le"
        if (h.starts(0xFE, 0xFF)) return "utf-16be"
        val even = h.indices.count { it % 2 == 0 && h[it] == 0.toByte() }
        val odd = h.indices.count { it % 2 == 1 && h[it] == 0.toByte() }
        if (even + odd > 0) {
            val half = h.size / 2
            return when { half >= 8 && odd > half * 0.7 && even < half * 0.05 -> "utf-16le"; half >= 8 && even > half * 0.7 && odd < half * 0.05 -> "utf-16be"; else -> null }
        }
        val control = h.count { it in 1..8 || it in 14..26 || it in 28..31 }
        return if (control > h.size / 50) null else "utf-8" // ou uma codificação de 8 bits: quem lê decide pela validade
    }
}
