package com.santiovox.quilproduction.runtime

import android.content.Context
import android.util.Base64
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.freeBytes
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Python e Node AGENDADOS (Quil.scheduler com `script.engine: 'python' | 'node'`): o mesmo motor nativo isolado do
 * `Quil.python`/`Quil.node`, com o app fechado. Sem página, não há a quem perguntar: a ponte `quil` só atende a pasta
 * privada do app e HTTP com as permissões de rede já salvas como "Permitir" (o resto recebe `permission_denied`).
 * Substitui o comando agendado do Termux.
 */
object NativeJobs {
    /** O Android dá poucos minutos a um trabalho "expresso" com o app fechado: 3 min é o teto seguro. */
    const val TIMEOUT_MS = 3 * 60_000L
    private const val MAX_OUTPUT = 2L * 1024 * 1024
    private const val MAX_READ = 64L * 1024 * 1024

    fun runtime(engine: String): NativeRuntime? = when (engine) {
        "python" -> NativeRuntimeModule.PYTHON
        "node" -> NativeRuntimeModule.NODE
        else -> null
    }

    /** As mesmas regras do escopo private do Quil.fs (sem `..`, sem sair da pasta). */
    internal fun resolve(root: File, raw: String, allowRoot: Boolean = false): File {
        val base = root.also { it.mkdirs() }.canonicalFile
        val rel = raw.split('/').filter { it.isNotEmpty() }
        if (rel.isEmpty() && !allowRoot) throw BridgeException("bad_path", "Caminho vazio")
        if (rel.any { it == ".." || it == "." || it.contains('\u0000') || it.contains('\\') }) throw BridgeException("bad_path", "Caminho inválido")
        val f = File(base, rel.joinToString("/")).canonicalFile
        if (f.path != base.path && !f.path.startsWith(base.path + File.separator)) throw BridgeException("bad_path", "Caminho fora da pasta do app")
        return f
    }

    private fun entry(f: File) = JSONObject().put("name", f.name).put("isDir", f.isDirectory).put("size", if (f.isFile) f.length() else 0L).put("mtime", f.lastModified())

    private suspend fun broker(c: Context, app: AppEntity, m: String, p: JSONObject, body: ByteArray): Pair<JSONObject, ByteArray> = withContext(Dispatchers.IO) {
        val root = c.container.repository.dataDir(app.id)
        val empty = ByteArray(0)
        when (m) {
            "fs.read" -> {
                val f = resolve(root, p.optString("path"))
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                if (f.length() > MAX_READ) throw BridgeException("too_large", "Arquivo maior que 64 MB")
                JSONObject().put("size", f.length()) to f.readBytes()
            }
            "fs.write" -> {
                val f = resolve(root, p.optString("path"))
                if (root.freeBytes < 128L * 1024 * 1024) throw BridgeException("no_space", "Pouco espaço livre no aparelho")
                f.parentFile?.mkdirs()
                if (p.optBoolean("append", false)) f.appendBytes(body) else {
                    val tmp = File(f.parentFile, ".${f.name}.quil-tmp")
                    tmp.writeBytes(body)
                    if (!tmp.renameTo(f)) { f.writeBytes(body); tmp.delete() }
                }
                JSONObject().put("size", f.length()) to empty
            }
            "fs.list" -> {
                val d = resolve(root, p.optString("path"), allowRoot = true)
                if (!d.isDirectory) throw BridgeException("not_found", "Pasta não encontrada")
                JSONObject().put("entries", JSONArray(d.listFiles().orEmpty().sortedBy { it.name.lowercase() }.take(5000).map { entry(it) })) to empty
            }
            "fs.stat" -> {
                val f = resolve(root, p.optString("path"), allowRoot = true)
                (if (f.exists()) entry(f).put("exists", true) else JSONObject().put("exists", false)) to empty
            }
            "fs.mkdir" -> {
                val f = resolve(root, p.optString("path"), allowRoot = true)
                if (!f.isDirectory && !f.mkdirs()) throw BridgeException("io_error", "Não foi possível criar a pasta")
                JSONObject() to empty
            }
            "fs.remove" -> {
                val f = resolve(root, p.optString("path"))
                val ok = !f.exists() || (if (f.isDirectory) { if (p.optBoolean("recursive")) f.wipe() else f.delete() } else f.delete())
                if (!ok) throw BridgeException("io_error", "Não foi possível apagar")
                JSONObject().put("removed", true) to empty
            }
            "http.fetch" -> fetch(c, app, p, body)
            else -> throw BridgeException("unknown_method", "A ponte do agendamento não tem '$m'")
        }
    }

    /** HTTP com as permissões SALVAS (com o app fechado não há como perguntar). */
    private fun fetch(c: Context, app: AppEntity, p: JSONObject, body: ByteArray): Pair<JSONObject, ByteArray> {
        val url = p.optString("url")
        val parsed = url.toHttpUrlOrNull() ?: throw BridgeException("bad_url", "URL inválida")
        val http = c.container.http
        val loopback = NetAccess.isLoopbackHost(parsed.host)
        val classes = if (loopback) emptySet() else http.classify(parsed.host)
        if (!loopback && (classes.size != 1 || NetClass.NEVER in classes)) throw BridgeException("network_blocked", NativeHttp.BLOCKED_MESSAGE)
        val permission = when {
            loopback -> QuilPermission.NETWORK_LOOPBACK
            NetClass.PUBLIC in classes -> QuilPermission.NETWORK_INTERNET
            else -> QuilPermission.NETWORK_LOCAL
        }
        if (app.stateOf(permission) != PermState.ALLOW) {
            throw BridgeException("permission_denied", "Agendado: '${permission.id}' precisa estar como Permitir", permission.id)
        }
        val headers = p.optJSONObject("headers")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } }.orEmpty()
        val policy = NetPolicy(
            allowPublic = app.stateOf(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW,
            allowLan = app.stateOf(QuilPermission.NETWORK_LOCAL) == PermState.ALLOW,
            allowLoopback = loopback,
        )
        val r = try {
            http.fetch(
                HttpRequestSpec(url, p.optString("method", "GET").uppercase(), headers, if (p.optBoolean("hasBody")) body else null,
                    p.optLong("timeout", 30_000).coerceIn(1_000, 120_000)),
                policy,
            )
        } catch (e: NetException) {
            throw BridgeException(e.code, e.message ?: "falha de rede")
        }
        return JSONObject().put("status", r.status).put("statusText", r.statusText).put("url", r.url).put("headers", JSONObject(r.headers)) to r.body
    }

    /**
     * Roda o código com INPUT = {data, fetched: [], previous, now} (como os scripts agendados) e devolve
     * {ok, result, stdout, stderr, exitCode, ms}. `result` é o JSON da última linha impressa (se houver).
     */
    suspend fun run(c: Context, app: AppEntity, engine: String, code: String, input: JSONObject): JSONObject {
        val rt = runtime(engine) ?: throw BridgeException("bad_args", "engine: js, python ou node")
        rt.missing(c)?.let { throw BridgeException("unsupported", it) }
        val prelude = if (rt == NativeRuntimeModule.PYTHON) "import sys, json\nINPUT = json.loads(sys.stdin.read() or 'null')\n"
        else "const INPUT = JSON.parse(require('fs').readFileSync(0, 'utf8') || 'null');\n"
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val done = CompletableDeferred<RuntimeExit>()
        val started = System.currentTimeMillis()
        val session = IsolatedBinding.open {
            RuntimeSession(
                c, "job_${app.id.take(8)}_${System.nanoTime()}", rt.id, if (rt == NativeRuntimeModule.NODE) "commonjs" else null, prelude + code, "[]",
                TIMEOUT_MS, MAX_OUTPUT,
                onOutput = { stream, data -> (if (stream == 2) err else out).write(data) },
                broker = { m, q, body -> broker(c, app, m, q, body) },
                onExit = { done.complete(it) },
            )
        }
        try {
            session.write(input.toString().toByteArray(Charsets.UTF_8), eof = true)
            val r = done.await()
            r.error?.let { throw BridgeException("sandbox_error", it) }
            val stdout = out.toString("UTF-8")
            val last = stdout.trim().lineSequence().lastOrNull { it.isNotBlank() }
            val result: Any = last?.let { runCatching { org.json.JSONTokener(it).nextValue() }.getOrNull() } ?: JSONObject.NULL
            return JSONObject().put("ok", r.code == 0 && !r.timedOut).put("exitCode", r.code).put("timedOut", r.timedOut)
                .put("result", result).put("stdout", stdout.takeLast(20_000)).put("stderr", err.toString("UTF-8").takeLast(20_000))
                .put("ms", System.currentTimeMillis() - started).put("engine", rt.id)
        } finally {
            session.close()
        }
    }
}
