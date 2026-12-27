package com.santiovox.quilproduction.runtime

import android.webkit.MimeTypeMap
import java.io.File

/** Resolve o caminho de uma URL para um arquivo DENTRO de uma pasta, sem permitir escapar dela. */
object PathResolver {
    fun resolve(www: File, rawPath: String): File? {
        if (rawPath.contains('\u0000') || rawPath.contains('\\')) return null
        val segments = rawPath.split('/').filter { it.isNotEmpty() }
        if (segments.any { it == ".." || it == "." }) return null
        return try {
            val base = www.canonicalFile
            val file = File(base, segments.joinToString("/")).canonicalFile
            // canonicalFile segue links simbólicos: um link que aponte para fora também é recusado.
            if (!file.path.startsWith(base.path + File.separator)) null else file.takeIf { it.isFile }
        } catch (_: java.io.IOException) {
            null
        }
    }

    /** Rotas "bonitas" de SPA (sem extensão) caem no index.html em navegações. */
    fun looksLikeRoute(path: String): Boolean = !path.substringAfterLast('/').contains('.')
}

/**
 * Arquivos estáticos de uma pasta: "/" e pastas viram a página inicial; rotas de SPA (sem extensão) caem na entrada do app.
 *
 * O caminho EXATO sempre vence. Só quando ele não existe entram as tolerâncias que os sites antigos precisam (feitos no Windows, onde
 * `Imagens/Logo.GIF` e `imagens/logo.gif` são o mesmo arquivo): nomes sem distinguir maiúsculas, `index.htm`/`default.htm`, `\` como
 * separador e, quando a entrada está numa subpasta (`dist/index.html`), caminhos absolutos contados a partir dela.
 */
object StaticFiles {
    val INDEXES = listOf("index.html", "index.htm", "index.xhtml", "default.html", "default.htm", "home.html", "home.htm")

    fun find(root: File, path: String, spaFallback: Boolean, entry: String = "index.html"): File? {
        val p = path.replace('\\', '/').ifEmpty { "/" }
        inside(root, p)?.let { return it }
        val folder = entry.substringBeforeLast('/', "")
        if (folder.isNotEmpty() && !p.startsWith("/$folder/")) inside(root, "/$folder$p")?.let { return it }
        if (spaFallback && PathResolver.looksLikeRoute(p)) return PathResolver.resolve(root, "/$entry") ?: PathResolver.resolve(root, "/index.html")
        return null
    }

    private fun inside(root: File, p: String): File? {
        if (!p.endsWith("/")) {
            PathResolver.resolve(root, p)?.let { return it }
            PathResolver.resolve(root, "$p/index.html")?.let { return it } // /docs -> /docs/index.html
            anyCase(root, p)?.let { return it }
        }
        for (name in INDEXES) anyCase(root, p.trimEnd('/') + "/" + name)?.let { return it }
        return null
    }

    /** O mesmo caminho sem distinguir maiúsculas; o resultado ainda passa pelo [PathResolver]. */
    private fun anyCase(root: File, p: String): File? {
        PathResolver.resolve(root, p)?.let { return it }
        if (p.contains('\u0000')) return null
        var dir = root
        val real = StringBuilder()
        for (segment in p.split('/').filter { it.isNotEmpty() }) {
            if (segment == "." || segment == "..") return null
            val hit = (if (File(dir, segment).exists()) segment else dir.list()?.firstOrNull { it.equals(segment, ignoreCase = true) }) ?: return null
            real.append('/').append(hit)
            dir = File(dir, hit)
        }
        return PathResolver.resolve(root, real.toString())
    }
}

object MimeTypes {
    private val TABLE = mapOf(
        "html" to "text/html", "htm" to "text/html", "xhtml" to "application/xhtml+xml",
        "js" to "text/javascript", "mjs" to "text/javascript", "cjs" to "text/javascript",
        "css" to "text/css", "json" to "application/json", "map" to "application/json", "jsonld" to "application/ld+json",
        "webmanifest" to "application/manifest+json", "svg" to "image/svg+xml", "wasm" to "application/wasm",
        "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv", "tsv" to "text/tab-separated-values",
        "xml" to "application/xml", "yaml" to "text/yaml", "yml" to "text/yaml", "toml" to "text/plain",
        "woff2" to "font/woff2", "woff" to "font/woff", "ttf" to "font/ttf", "otf" to "font/otf",
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
        "avif" to "image/avif", "ico" to "image/x-icon", "bmp" to "image/bmp",
        "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "ogv" to "video/ogg", "mov" to "video/quicktime",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/ogg",
        "wav" to "audio/wav", "flac" to "audio/flac", "aac" to "audio/aac", "mid" to "audio/midi", "midi" to "audio/midi",
        "pdf" to "application/pdf", "zip" to "application/zip", "gz" to "application/gzip",
        "glb" to "model/gltf-binary", "gltf" to "model/gltf+json", "obj" to "text/plain", "stl" to "model/stl",
        "bin" to "application/octet-stream", "onnx" to "application/octet-stream", "gguf" to "application/octet-stream",
        "tflite" to "application/octet-stream", "safetensors" to "application/octet-stream", "pck" to "application/octet-stream",
        "data" to "application/octet-stream", "mem" to "application/octet-stream",
    )

    fun forName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        TABLE[ext]?.let { return it }
        // Fora do Android (testes na JVM) a classe não existe de verdade: cai no padrão.
        return runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull() ?: "application/octet-stream"
    }

    fun isText(mime: String): Boolean =
        mime.startsWith("text/") || mime in setOf(
            "application/json", "application/xml", "image/svg+xml", "application/manifest+json", "application/ld+json",
            "application/xhtml+xml",
        )
}
