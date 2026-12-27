package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.util.Base64
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.freeBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/**
 * O que o navegador guarda para um app (localStorage, IndexedDB, arquivos do OPFS, Cache API e cookies), numa pasta: `dados.ndjson` e `b/<n>`.
 * Serve para levar o app a outro aparelho, guardar uma versão antes de atualizar e trocar de processo ou de motor.
 *
 * Quem lê e grava é uma página do próprio Quil aberta escondida na origem do app (assets/porta/porta.js), porque só dentro da origem o navegador
 * entrega esses dados. O app precisa estar fechado. Depois de gravar, tudo é lido de novo e comparado com a cópia ([sum]).
 *
 * Uma chegada fica em `files/web-chegada/<app>` até estar no disco do navegador; se o Quil morrer antes, a próxima abertura refaz ([settle]).
 */
object WebData {
    const val LINES = "dados.ndjson"
    private const val STATE = "estado.json"
    private val NAME = Regex("dados\\.ndjson|b/\\d{1,9}")
    /** Onde o navegador guarda os dados do app: cada motor e cada processo tem a própria pasta. */
    enum class Place { WEBVIEW, SEALED, GECKO }
    fun place(c: Context, appId: String) = if (Isolation.strict(c, appId)) Place.SEALED else if (WebEngines.of(c, appId) == WebEngine.GECKO) Place.GECKO else Place.WEBVIEW

    /** Um por vez: dois WebViews gravando na mesma origem se atropelariam. */
    private val turn = Mutex()

    fun validPath(path: String) = NAME.matches(path)

    // ------------------------------------------------------------------ marca do conteúdo

    /** Linhas que não contam: o que não pôde ser copiado e os cookies (o navegador arredonda a validade). */
    private fun counts(line: String) = !line.startsWith("{\"k\":\"x\"") && !line.startsWith("{\"k\":\"ck\"")

    private class Marker {
        private val lines = MessageDigest.getInstance("SHA-256")
        private val blobs = sortedMapOf<Int, MessageDigest>()
        var any = false; private set
        fun text(chunk: String) = chunk.split('\n').forEach { if (it.isNotEmpty() && counts(it)) { any = true; lines.update(it.toByteArray()); lines.update(10) } }
        fun blob(n: Int, b: ByteArray, off: Int = 0, len: Int = b.size - off) = blobs.getOrPut(n) { MessageDigest.getInstance("SHA-256") }.update(b, off, len)
        fun drop(n: Int) { blobs.remove(n) }
        fun value(): String {
            if (!any) return ""
            for ((n, d) in blobs) { lines.update("b$n:".toByteArray()); lines.update(d.digest()) }
            return lines.digest().joinToString("") { "%02x".format(it) }
        }
    }

    /** Marca do conteúdo de uma pasta de cópia; "" se o app não guardou nada no navegador. */
    fun sum(dir: File): String {
        val f = File(dir, LINES)
        if (!f.isFile) return ""
        val m = Marker()
        f.bufferedReader().useLines { l -> l.forEach { m.text(it) } }
        File(dir, "b").listFiles()?.filter { it.name.toIntOrNull() != null }?.sortedBy { it.name.toInt() }?.forEach { b ->
            val buf = ByteArray(256 * 1024); b.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; m.blob(b.name.toInt(), buf, 0, n) } }
        }
        return m.value()
    }

    /** O que ficou de fora de uma cópia: (onde, por quê). */
    fun skipped(dir: File): List<Pair<String, String>> = File(dir, LINES).takeIf { it.isFile }?.useLines { l ->
        l.filter { it.startsWith("{\"k\":\"x\"") }.mapNotNull { runCatching { JSONObject(it).let { o -> o.optString("w") to o.optString("y") } }.getOrNull() }.toList()
    }.orEmpty()

    // ------------------------------------------------------------------ copiar e devolver

    class Copy(val sum: String, val count: JSONObject, val skipped: List<Pair<String, String>>)

    /** Copia para [dir] (criada aqui). Lança se a leitura não terminar: uma cópia pela metade nunca é devolvida como boa. */
    suspend fun export(c: Context, appId: String, dir: File, at: Place = place(c, appId)): Copy = turn.withLock {
        dir.wipe(); dir.mkdirs()
        try {
            val r = work(c, at, "read", appId, dir, "")
            val sum = withContext(Dispatchers.IO) { sum(dir) }
            if (sum != r.getString("sum")) throw BridgeException("io_error", "A cópia dos dados do navegador não confere")
            Copy(sum, r.getJSONObject("count"), withContext(Dispatchers.IO) { skipped(dir) })
        } catch (e: Throwable) { dir.wipe(); throw e }
    }

    /** A marca do que o navegador tem agora, sem copiar nada. */
    suspend fun sumOf(c: Context, appId: String, at: Place = place(c, appId)): String = turn.withLock { work(c, at, "read", appId, null, "").getString("sum") }

    private fun home(c: Context) = File(c.filesDir, "web-chegada")
    private fun box(c: Context, appId: String) = File(home(c), appId)

    /** Há dados esperando entrar no navegador? Enquanto houver, o app não pode abrir (abriria sem eles). */
    fun pending(c: Context, appId: String) = File(box(c, appId), STATE).isFile

    fun forget(c: Context, appId: String) { box(c, appId).wipe() }

    /** Deixa uma cópia ([from], que é consumida) esperando para entrar. [merge]: só acrescenta (pacotes da 4.12, que traziam uma parte). */
    fun queue(c: Context, appId: String, from: File, merge: Boolean = false) {
        val box = box(c, appId); box.wipe(); box.parentFile!!.mkdirs()
        SafeRestore.move(from, box)
        if (!File(box, LINES).isFile) File(box, LINES).writeText("")
        writeState(box, JSONObject().put("key", UUID.randomUUID().toString()).put("merge", merge).put("written", false))
    }

    private fun writeState(box: File, o: JSONObject) {
        val tmp = File(box, "$STATE.tmp")
        FileOutputStream(tmp).use { it.write(o.toString().toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(File(box, STATE))) throw BridgeException("io_error", "Não foi possível registrar a chegada dos dados")
    }

    /**
     * Põe no navegador o que estiver esperando e confere. Pode ser chamada de novo quantas vezes for preciso: o app não abre antes de terminar, então
     * recomeçar não apaga trabalho de ninguém. A cópia só sai daqui quando o navegador já teve tempo de gravar no disco.
     */
    suspend fun settle(c: Context, appId: String, at: Place = place(c, appId)) {
        val box = box(c, appId)
        turn.withLock { alone(c) {
            val state = runCatching { JSONObject(File(box, STATE).readText()) }.getOrNull() ?: return@alone
            val key = state.getString("key"); WebEngines.remember(c, appId)
            // o Quil fechou logo depois de gravar: se a marca está no disco, tudo o que veio antes dela também está
            if (state.optBoolean("written") && work(c, at, "marked", appId, null, key).getJSONObject("r").optBoolean("marked")) { finish(c, appId, key, at); return@alone }
            val merge = state.optBoolean("merge")
            work(c, at, "write", appId, box, key, merge)
            if (!merge) {
                val got = work(c, at, "read", appId, null, "").getString("sum")
                if (got != withContext(Dispatchers.IO) { sum(box) }) throw BridgeException("io_error", "Os dados do navegador não ficaram iguais aos da cópia. Nada foi dado como pronto; tente de novo.")
            }
            withContext(Dispatchers.IO) { writeState(box, state.put("written", true)) }
            c.container.appScope.launch {
                delay(6_000)
                runCatching { turn.withLock { if (runCatching { JSONObject(File(box, STATE).readText()).getString("key") }.getOrNull() == key) finish(c, appId, key, at) } }
            }
        } }
    }

    /** O processo principal e o sem rede não gravam ao mesmo tempo. A trava é do sistema: some sozinha se o processo morrer. */
    private suspend fun alone(c: Context, block: suspend () -> Unit) {
        val file = withContext(Dispatchers.IO) { home(c).mkdirs(); java.io.RandomAccessFile(File(home(c), "trava"), "rw") }
        try { val lock = withContext(Dispatchers.IO) { file.channel.lock() }; try { block() } finally { lock.release() } } finally { file.close() }
    }

    // primeiro a cópia, depois a marca: ao contrário, uma queda no meio faria a chegada recomeçar por cima do uso do app
    private suspend fun finish(c: Context, appId: String, key: String, at: Place) {
        withContext(Dispatchers.IO) { box(c, appId).wipe() }
        runCatching { work(c, at, "unmark", appId, null, key) }
    }

    /** Muda os dados do app entre o processo comum e o sem rede (cada um tem a própria pasta do WebView). A origem só é limpa depois de conferir. */
    suspend fun move(c: Context, appId: String, toSealed: Boolean) {
        if (WebViewFactory.unsupportedReason() != null) return // o processo sem rede usa o WebView: antigo demais, o app nunca abriu lá
        // fora do modo estrito o app volta ao motor que a pessoa tinha escolhido para ele
        val open = if (WebEngines.usual(c, appId) == WebEngine.GECKO) Place.GECKO else Place.WEBVIEW
        if (Build.VERSION.SDK_INT < 28 && open != Place.GECKO) return // nestas versões os dois processos usam a mesma pasta do WebView
        if (toSealed) relocate(c, appId, open, Place.SEALED) else relocate(c, appId, Place.SEALED, open)
    }

    /** Muda os dados do app de motor. [chosen] grava a escolha quando os dados já estão, conferidos, no motor novo. */
    internal suspend fun move(c: Context, appId: String, from: WebEngine, to: WebEngine, chosen: () -> Unit) {
        fun p(e: WebEngine) = if (e == WebEngine.GECKO) Place.GECKO else Place.WEBVIEW
        // o WebView antigo demais também não consegue ler o que guardou: o app nunca abriu nele, não há o que levar
        if (WebViewFactory.unsupportedReason() != null) { chosen(); return }
        relocate(c, appId, p(from), p(to), chosen)
    }

    private suspend fun relocate(c: Context, appId: String, from: Place, to: Place, done: () -> Unit = {}) {
        val dir = File(c.cacheDir, "web-mudanca-${UUID.randomUUID()}")
        try {
            export(c, appId, dir, from)
            withContext(Dispatchers.IO) { queue(c, appId, dir) }
            settle(c, appId, to)
            done()
            turn.withLock { runCatching { work(c, from, "wipe", appId, null, "") } }
        } catch (e: Throwable) { forget(c, appId); throw e } finally { dir.wipe() }
    }

    private suspend fun work(c: Context, at: Place, op: String, appId: String, dir: File?, key: String, merge: Boolean = false): JSONObject =
        if (at == Place.SEALED && !NetSeal.sealed) SealedWebData.ask(c, op, appId, dir, key, merge) else Page(c, op, appId, dir, key, merge, at == Place.GECKO).run()

    // ------------------------------------------------------------------ a página escondida

    internal class Page(private val c: Context, private val op: String, private val appId: String, private val dir: File?, private val key: String, private val merge: Boolean, private val gecko: Boolean = false) {
        private val done = CompletableDeferred<JSONObject>()
        private val main = Handler(Looper.getMainLooper())
        private val disk = Executors.newSingleThreadExecutor()
        private val marker = Marker()
        @Volatile private var last = SystemClock.elapsedRealtime()
        private var out: FileOutputStream? = null
        private var part: Pair<Int, FileOutputStream>? = null
        private val writes = op == "read" && dir != null

        suspend fun run(): JSONObject = if (gecko) viaGecko() else viaWebView()

        /** Uma mensagem da página; a resposta sai na mesma ordem. */
        private fun heard(text: String?, bytes: ByteArray?, reply: (String) -> Unit) {
            last = SystemClock.elapsedRealtime()
            disk.execute {
                var id = 0
                val error = try {
                    if (bytes != null) { val b = java.nio.ByteBuffer.wrap(bytes); id = b.int; blob(b.int, bytes, 8) }
                    else { val o = JSONObject(text!!); id = o.getInt("id"); take(o) }
                    null
                } catch (e: BridgeException) { if (e.code == "no_space") "sem_espaco" else e.message } catch (e: Exception) { e.message ?: e.toString() }
                reply(JSONObject().put("id", id).also { if (error != null) it.put("error", error) }.toString())
            }
        }

        private suspend fun answered(): JSONObject {
            while (!done.isCompleted) {
                withTimeoutOrNull(1_000) { done.join() }
                if (!done.isCompleted && SystemClock.elapsedRealtime() - last > IDLE_MS) done.completeExceptionally(BridgeException("timeout", "O navegador do aparelho não respondeu durante a cópia dos dados"))
            }
            return done.await()
        }

        private fun closeFiles() { disk.execute { runCatching { out?.close() }; runCatching { part?.second?.close() } }; disk.shutdown() }
        private fun file(path: String) = dir?.takeIf { op == "write" && validPath(path) }?.let { File(it, path) }?.takeIf { it.isFile }
        private fun config(bin: Boolean) = JSONObject().put("op", op).put("key", key).put("merge", merge).put("bin", bin)
        private fun script() = c.assets.open("porta/porta.js").bufferedReader().use { it.readText() }

        private suspend fun viaGecko(): JSONObject = withContext(Dispatchers.Main) {
            val script = withContext(Dispatchers.IO) { script() }
            val page = com.santiovox.quilproduction.gecko.GeckoStore(c, appId, config(true), script, ::file, { t, b, r -> heard(t, b, r) }) { m -> done.completeExceptionally(BridgeException("io_error", m)) }
            try { answered() } finally { page.close(); closeFiles() }
        }

        @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
        private suspend fun viaWebView(): JSONObject = withContext(Dispatchers.Main) {
            WebViewFactory.unsupportedReason()?.let { throw BridgeException("unsupported", it) }
            val origin = VirtualHost.origin(appId)
            val script = withContext(Dispatchers.IO) { script() }
            val config = config(QuilBridge.binarySupported)
            val web = WebView(c)
            try {
                web.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false }
                web.webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                        android.util.Log.w("QuilPorta", "${m.message()} (linha ${m.lineNumber()})")
                        // um erro fora do try da página nunca chegaria como resposta: sem isto a cópia esperaria o tempo todo
                        if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR && m.message().startsWith("Uncaught")) done.completeExceptionally(BridgeException("io_error", "Os dados do navegador não puderam ser copiados: ${m.message().take(200)}"))
                        return true
                    }
                }
                web.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        last = SystemClock.elapsedRealtime()
                        // o próprio loadDataWithBaseURL passa por aqui como «data:»; respondido com 404, a página abria vazia e nunca respondia
                        if (request.isForMainFrame && request.url.scheme == "data") return null
                        val path = request.url.path.orEmpty().removePrefix("/_quil/porta/d/")
                        val f = if (request.url.host == VirtualHost.host(appId)) file(path) else null
                        // nada sai para a rede nem chega aos arquivos do app
                        return if (f == null) WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        else WebResourceResponse("application/octet-stream", null, 200, "OK", mapOf("Cache-Control" to "no-store"), FileInputStream(f))
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        done.completeExceptionally(BridgeException("io_error", "O navegador do aparelho parou durante a cópia dos dados")); return true
                    }
                }
                WebViewCompat.addWebMessageListener(web, "__quilPorta", setOf(origin)) { _, m, _, isMain, reply ->
                    if (!isMain) return@addWebMessageListener
                    val bytes = if (m.type == WebMessageCompat.TYPE_ARRAY_BUFFER) m.arrayBuffer else null
                    heard(if (bytes == null) m.data.orEmpty() else null, bytes) { r -> main.post { runCatching { reply.postMessage(r) } } }
                }
                // com um endereço de base, e não navegando até ele: um Service Worker do app responderia à navegação no lugar desta página
                web.loadDataWithBaseURL("$origin/_quil/porta/", "<!doctype html><meta charset=utf-8><script>window.__porta=$config</script><script>$script</script>", "text/html", "utf-8", null)
                answered()
            } finally {
                web.stopLoading(); web.destroy(); closeFiles()
            }
        }

        private fun space(n: Int) { if (dir!!.freeBytes < n + MARGIN) throw BridgeException("no_space", "Falta espaço para copiar os dados do navegador") }

        private fun blob(n: Int, b: ByteArray, off: Int) {
            marker.blob(n, b, off)
            if (!writes) return
            space(b.size)
            val o = part?.takeIf { it.first == n }?.second ?: run { part?.second?.close(); FileOutputStream(File(dir, "b/$n").also { it.parentFile!!.mkdirs() }).also { part = n to it } }
            o.write(b, off, b.size - off)
        }

        private fun take(o: JSONObject) {
            when (o.getString("op")) {
                "lines" -> { val d = o.getString("d"); marker.text(d); if (writes) { space(d.length); (out ?: FileOutputStream(File(dir, LINES)).also { out = it }).write(d.toByteArray()) } }
                "blob" -> blob(o.getInt("n"), Base64.decode(o.getString("b"), Base64.NO_WRAP), 0)
                "drop" -> { val n = o.getInt("n"); marker.drop(n); if (writes) { part?.takeIf { it.first == n }?.let { it.second.close(); part = null }; File(dir, "b/$n").delete() } }
                "end" -> {
                    if (writes) { if (out == null) out = FileOutputStream(File(dir, LINES)); out!!.fd.sync(); out!!.close(); out = null; part?.second?.close(); part = null }
                    done.complete(JSONObject().put("sum", marker.value()).put("count", o.getJSONObject("count")).put("r", o.optJSONObject("r") ?: JSONObject()))
                }
                "fail" -> {
                    val m = o.optString("message")
                    done.completeExceptionally(
                        if (m == "sem_espaco") BridgeException("no_space", "Falta espaço para copiar os dados do navegador")
                        else if (o.optString("name") == "QuotaExceededError") BridgeException("quota", "O navegador deste aparelho não aceitou o tamanho dos dados do app")
                        else BridgeException("io_error", "Os dados do navegador não puderam ser copiados: ${m.take(200)}"),
                    )
                }
            }
        }
    }

    private const val IDLE_MS = 60_000L
    private const val MARGIN = 64L * 1024 * 1024
}

/** O mesmo trabalho dentro do processo `:selado`, onde ficam os dados dos apps sem rede. */
class SealedWebData : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            val b = m.data; val to = m.replyTo ?: return
            scope.launch {
                val out = Bundle()
                try {
                    val id = b.getString("appId").orEmpty()
                    require(NetSeal.sealed && VirtualHost.isValidId(id))
                    out.putString("json", WebData.Page(this@SealedWebData, b.getString("op")!!, id, b.getString("dir")?.let(::File), b.getString("key").orEmpty(), b.getBoolean("merge")).run().toString())
                } catch (e: Throwable) { out.putString("code", (e as? BridgeException)?.code ?: "io_error"); out.putString("message", e.message ?: e.toString()) }
                runCatching { to.send(Message.obtain().apply { data = out }) }
            }
        }
    }).binder

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        internal suspend fun ask(c: Context, op: String, appId: String, dir: File?, key: String, merge: Boolean): JSONObject {
            val got = CompletableDeferred<Bundle>()
            val conn = object : ServiceConnection {
                override fun onServiceConnected(n: ComponentName, s: IBinder) {
                    val reply = Messenger(object : Handler(Looper.getMainLooper()) { override fun handleMessage(m: Message) { got.complete(m.data) } })
                    val msg = Message.obtain().apply { data = Bundle().apply { putString("op", op); putString("appId", appId); putString("dir", dir?.path); putString("key", key); putBoolean("merge", merge) }; replyTo = reply }
                    try { Messenger(s).send(msg) } catch (e: android.os.RemoteException) { got.completeExceptionally(e) }
                }
                override fun onServiceDisconnected(n: ComponentName) { got.completeExceptionally(BridgeException("io_error", "O processo sem rede parou durante a cópia dos dados")) }
                override fun onNullBinding(n: ComponentName) { got.completeExceptionally(BridgeException("io_error", "O processo sem rede não respondeu")) }
            }
            val app = c.applicationContext
            if (!app.bindService(Intent(app, SealedWebData::class.java), conn, Context.BIND_AUTO_CREATE)) { runCatching { app.unbindService(conn) }; throw BridgeException("io_error", "O processo sem rede não abriu") }
            try {
                val b = got.await()
                return b.getString("json")?.let { JSONObject(it) } ?: throw BridgeException(b.getString("code") ?: "io_error", b.getString("message") ?: "falha")
            } finally { runCatching { app.unbindService(conn) } }
        }
    }
}
