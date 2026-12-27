package com.santiovox.quilproduction.runtime

import org.json.JSONObject
import java.io.File

/**
 * Registro de atividade POR APP (arquivo em apps/<id>/audit.log): decisões de permissão, servidores abertos, comandos
 * executados, conexões, downloads, backups. É o que o usuário vê em Detalhes > Atividade.
 *
 * Nunca grava conteúdo sensível: nada de corpo de requisição, stdin, segredos ou tokens. Textos são cortados e trechos
 * com cara de credencial são mascarados. Rotaciona em [maxBytes] (guarda a metade mais recente).
 */
class AuditLog(
    private val appDir: (String) -> File,
    private val maxBytes: Long = 256 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Onde a gravação acontece. No app, uma thread própria (a ponte roda na thread principal); nos testes, na hora. */
    private val executor: java.util.concurrent.Executor = java.util.concurrent.Executor { it.run() },
) {

    fun log(appId: String, type: String, detail: String = "") {
        val t = clock()
        executor.execute { write(appId, t, type, detail) }
    }

    @Synchronized
    private fun write(appId: String, t: Long, type: String, detail: String) {
        try {
            val dir = appDir(appId)
            if (!dir.isDirectory) return
            val f = File(dir, FILE)
            if (f.length() > maxBytes) rotate(f)
            val line = JSONObject().put("t", t).put("type", type.take(40)).put("detail", redact(detail).take(MAX_DETAIL))
            f.appendText(line.toString() + "\n", Charsets.UTF_8)
        } catch (_: Exception) {
            // o registro nunca derruba o app
        }
    }

    /** Entradas mais recentes primeiro. */
    @Synchronized
    fun read(appId: String, limit: Int = 200): List<JSONObject> {
        val f = File(appDir(appId), FILE)
        if (!f.isFile) return emptyList()
        return f.readLines(Charsets.UTF_8).asReversed().asSequence()
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .take(limit.coerceIn(1, 2000)).toList()
    }

    @Synchronized
    fun clear(appId: String) {
        File(appDir(appId), FILE).delete()
    }

    private fun rotate(f: File) {
        val lines = f.readLines(Charsets.UTF_8)
        f.writeText(lines.takeLast(lines.size / 2).joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    companion object {
        const val FILE = "audit.log"
        private const val MAX_DETAIL = 400

        private val PATTERNS = listOf(
            // cabeçalhos e pares com cara de segredo: Authorization: Bearer x, password=..., token: ..., api_key=...
            Regex("(?i)(authorization\\s*[:=]\\s*)(bearer\\s+|basic\\s+)?\\S+"),
            Regex("(?i)((?:password|passwd|senha|secret|token|api[_-]?key|private[_-]?key)\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|\\S+)"),
            // credenciais embutidas em URL: https://usuario:senha@host
            Regex("(?i)([a-z][a-z0-9+.-]*://)[^/\\s:@]+:[^/\\s@]+@"),
        )

        fun redact(s: String): String {
            var out = s.replace('\n', ' ').replace('\r', ' ')
            out = PATTERNS[0].replace(out) { it.groupValues[1] + "***" }
            out = PATTERNS[1].replace(out) { it.groupValues[1] + "***" }
            out = PATTERNS[2].replace(out) { it.groupValues[1] + "***@" }
            // chaves longas soltas (sk-..., ghp_..., AKIA...)
            out = Regex("\\b(sk-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|AKIA[0-9A-Z]{16})\\b").replace(out, "***")
            return out
        }
    }
}
