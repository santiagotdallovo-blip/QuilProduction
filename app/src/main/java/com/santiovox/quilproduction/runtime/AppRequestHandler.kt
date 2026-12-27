package com.santiovox.quilproduction.runtime

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Atende as requisições do WebView de UM app (shouldInterceptRequest, em thread de IO do WebView).
 *
 *  - `https://<meu-id>.invalid/…`        -> serve os arquivos do app (www/), com cabeçalhos de segurança, Range e index de pastas.
 *  - `https://<meu-id>.invalid/_quil/data/…` -> a pasta de dados privada do app (Quil.fs), também com Range.
 *  - `*.invalid` de OUTRO app             -> 403. Um app nunca carrega nem embute outro app.
 *  - qualquer outro host (internet)       -> por estado de `network.internet`: permitida passa; negada 403;
 *                                            "perguntar" mostra o diálogo e espera a resposta (só https).
 *
 * `data:`, `blob:` e WebSocket não passam por aqui; ficam sob responsabilidade do CSP.
 */
class AppRequestHandler(
    private val appId: String,
    private val registry: AppRegistry,
    private val repo: AppRepository,
    private val gate: PermissionGate,
    private val assets: android.content.res.AssetManager,
    private val debug: DebugRecorder? = null,
) {
    private val host = VirtualHost.host(appId)

    fun handle(request: WebResourceRequest): WebResourceResponse? {
        val response = route(request)
        val u = request.url
        val where = "${u.scheme}://${u.host}${u.path?.take(200).orEmpty()}" // sem a query: pode carregar segredo
        if (response == null) debug?.add(appId, "net", "info", "${request.method} $where (internet)")
        else {
            val code = response.statusCode
            debug?.add(appId, "net", if (code >= 400) "warn" else "info", "${request.method} $where -> $code")
        }
        return response
    }

    private fun route(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        val scheme = url.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val h = url.host?.lowercase() ?: return null

        val app = registry.get(appId) ?: return deny(503, "Service Unavailable", "Quil: app indisponível")

        if (h == host) {
            if (scheme != "https") return deny(400, "Bad Request", "Quil: use https")
            return serve(app, request)
        }
        if (h.endsWith(VirtualHost.SUFFIX)) {
            return deny(403, "Forbidden", "Quil: acesso entre apps é bloqueado")
        }
        return when (gate.peek(QuilPermission.NETWORK_INTERNET)) {
            PermState.ALLOW -> null
            PermState.DENY -> deny(403, "Forbidden", "Quil: este app não tem a permissão network.internet")
            PermState.ASK -> {
                // Só https passa pela página; http puro (rede local) só pela Quil.http, que checa o destino.
                if (scheme != "https") deny(403, "Forbidden", "Quil: http puro só pela rede nativa (Quil.http.fetch)")
                else if (gate.checkBlocking(QuilPermission.NETWORK_INTERNET)) null
                else deny(403, "Forbidden", "Quil: acesso à internet não permitido")
            }
        }
    }

    private fun serve(app: AppEntity, request: WebResourceRequest): WebResourceResponse {
        val method = request.method.uppercase()
        if (method != "GET" && method != "HEAD") return deny(405, "Method Not Allowed", "Quil: método não permitido")

        val path = request.url.path ?: "/"
        val file: File?
        if (path.startsWith(DATA_PREFIX)) {
            file = PathResolver.resolve(repo.dataDir(app.id).also { it.mkdirs() }, path.removePrefix(DATA_PREFIX))
        } else if (path.startsWith(BuiltinRuntimes.PREFIX)) {
            return serveRuntime(app, path, method)
        } else if (path.startsWith(LinuxModule.PREFIX)) {
            return serveLinux(app, path.removePrefix(LinuxModule.PREFIX), method)
        } else if (path.startsWith("/_quil/")) {
            return deny(404, "Not Found", "404")
        } else {
            val www = repo.wwwDir(app.id)
            val effective = if (path.isEmpty() || path == "/") "/" + app.entry else path
            file = StaticFiles.find(www, effective, spaFallback = request.isForMainFrame && PathResolver.looksLikeRoute(path), entry = app.entry)
        }
        if (file == null) return deny(404, "Not Found", "404")

        val mime = MimeTypes.forName(file.name)
        val headers = LinkedHashMap(SecurityHeaders.build({ gate.peek(it) }))
        if (app.threads) headers += WebThreads.HEADERS
        if (app.legacy) headers["Content-Security-Policy"] = SecurityHeaders.legacy(headers["Content-Security-Policy"])
        val encoding = when {
            // Arquivo que não é UTF-8: sem codificação no cabeçalho, valem o <meta> da página e, para CSS e JS, a codificação da PÁGINA.
            // É o que faz o texto de um site antigo (Latin-1, Shift-JIS) sair certo.
            MimeTypes.isText(mime) -> if (com.santiovox.quilproduction.importer.Utf8.isValidCached(file)) "utf-8" else null
            else -> null
        }
        headers["Accept-Ranges"] = "bytes"
        val size = file.length()
        // ATENÇÃO (medido no WebView do Android 16/17): para pedidos com `Range`, o Chromium pré-posiciona o fluxo
        // devolvido por shouldInterceptRequest (pula `início` bytes) e calcula o Content-Length. Se EU também pulasse, o
        // corte valia duas vezes ("bytes=1-2" de "abc" voltava "c"; arquivos grandes davam "Failed to fetch").
        // Então: o fluxo vai do INÍCIO do arquivo até o FIM do trecho (o Chromium pula o começo), e o status/Content-Range
        // 206 são nossos, para o fetch/<video>/WASM enxergarem uma resposta parcial de verdade. Não defino Content-Length.
        return when (val r = ByteRanges.parse(headerIgnoreCase(request.requestHeaders, "Range"), size)) {
            is ByteRanges.Result.Partial -> {
                headers["Content-Range"] = "bytes ${r.start}-${r.end}/$size"
                val stream = if (method == "HEAD") empty() else LimitedInputStream(FileInputStream(file), r.end + 1)
                WebResourceResponse(mime, encoding, 206, "Partial Content", headers, stream)
            }
            ByteRanges.Result.Unsatisfiable -> {
                headers["Content-Range"] = "bytes */$size"
                WebResourceResponse(mime, encoding, 416, "Range Not Satisfiable", headers, empty())
            }
            ByteRanges.Result.Whole ->
                WebResourceResponse(mime, encoding, 200, "OK", headers, if (method == "HEAD") empty() else FileInputStream(file))
        }
    }

    /** Runtime embutido (asset do Quil), só para o app que o declarou. */
    private fun serveRuntime(app: AppEntity, path: String, method: String): WebResourceResponse {
        val (info, asset) = BuiltinRuntimes.assetFor(app, path)
            ?: return deny(404, "Not Found", "Quil: declare o runtime em \"runtimes\" no manifesto")
        val stream = try {
            if (method == "HEAD") empty() else assets.open(asset)
        } catch (_: java.io.IOException) {
            return deny(404, "Not Found", "404")
        }
        val mime = MimeTypes.forName(asset)
        val headers = LinkedHashMap(SecurityHeaders.build({ gate.peek(it) }))
        if (app.threads) headers += WebThreads.HEADERS
        headers["Cache-Control"] = "max-age=31536000, immutable"
        headers["X-Quil-Runtime"] = "${info.name} ${info.version}"
        return WebResourceResponse(mime, if (MimeTypes.isText(mime)) "utf-8" else null, 200, "OK", headers, stream)
    }

    /** Arquivos do Linux interno (motor, kernel, disco): só com a permissão `linux` concedida. */
    private fun serveLinux(app: AppEntity, rest: String, method: String): WebResourceResponse {
        // xterm também serve a apps sem a permissão? Não: o terminal só faz sentido com a máquina ou o Termux.
        if (gate.peek(QuilPermission.LINUX) != PermState.ALLOW && !(rest.startsWith("xterm") || rest == "addon-fit.js")) {
            return deny(403, "Forbidden", "Quil: peça a permissão linux (Quil.linux.start) antes")
        }
        val stream = try {
            LinuxModule.open(assets, rest)
        } catch (_: java.io.IOException) {
            null
        } ?: return deny(404, "Not Found", "404")
        val mime = LinuxModule.mime(rest)
        val headers = LinkedHashMap(SecurityHeaders.build({ gate.peek(it) }))
        if (app.threads) headers += WebThreads.HEADERS
        headers["Cache-Control"] = "no-store" // o disco não deve ocupar também o cache do WebView
        val body = if (method == "HEAD") empty().also { stream.close() } else stream
        return WebResourceResponse(mime, if (MimeTypes.isText(mime)) "utf-8" else null, 200, "OK", headers, body)
    }

    private fun headerIgnoreCase(h: Map<String, String>?, name: String): String? =
        h?.entries?.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun empty(): InputStream = ByteArrayInputStream(ByteArray(0))

    private fun deny(code: Int, reason: String, body: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain", "utf-8", code, reason,
            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff") + SecurityHeaders.CLOSED,
            ByteArrayInputStream(body.toByteArray()),
        )

    companion object {
        /** Os dados privados do app (Quil.fs, scope "private") também são servidos aqui, com Range. */
        const val DATA_PREFIX = "/_quil/data/"
    }
}

/** Devolve no máximo [limit] bytes de [input] (do começo do arquivo até o fim do trecho pedido, nas respostas 206). */
internal class LimitedInputStream(input: InputStream, private var limit: Long) : FilterInputStream(input) {
    override fun read(): Int {
        if (limit <= 0) return -1
        val b = super.read()
        if (b >= 0) limit--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (limit <= 0) return -1
        val n = super.read(b, off, minOf(len.toLong(), limit).toInt())
        if (n > 0) limit -= n
        return n
    }

    // O Chromium pula o começo do fluxo com skip(): isso TEM de contar contra o limite, senão o trecho sai mais comprido.
    override fun skip(n: Long): Long {
        if (limit <= 0 || n <= 0) return 0
        val s = super.skip(minOf(n, limit))
        if (s > 0) limit -= s
        return s
    }

    override fun available(): Int = minOf(super.available().toLong(), limit).toInt()
}
