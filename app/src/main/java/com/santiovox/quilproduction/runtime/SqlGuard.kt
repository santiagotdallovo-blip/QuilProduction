package com.santiovox.quilproduction.runtime

/**
 * Filtro do SQL que um app manda ao SQLite nativo. O SQLite do Android roda DENTRO do processo do Quil, com acesso
 * a todos os arquivos do Quil: sem este filtro um app faria `ATTACH '/data/data/.../quil.db'` (e leria as
 * permissões e dados de outros apps) ou `VACUUM INTO '/qualquer/caminho'` (gravaria onde quisesse).
 *
 * É uma lista de bloqueio sobre o SQL com comentários e textos entre aspas REMOVIDOS (para `'attach'` dentro de
 * um texto continuar funcionando). Um comando por vez.
 */
object SqlGuard {
    private val BLOCKED_WORDS = setOf("attach", "detach", "load_extension")
    private val BLOCKED_PRAGMAS = setOf("writable_schema", "temp_store_directory", "data_store_directory", "trusted_schema", "key", "rekey")

    /** Devolve a mensagem de erro, ou null se o SQL pode rodar. */
    fun check(sql: String): String? {
        if (sql.isBlank()) return "SQL vazio"
        if (sql.length > 1_000_000) return "SQL grande demais"
        val clean = strip(sql).lowercase()
        val trimmed = clean.trim().trimEnd(';').trim()
        if (';' in trimmed) return "Envie um comando SQL por chamada (use sql.batch para vários)"
        val words = Regex("[a-z_][a-z0-9_]*").findAll(trimmed).map { it.value }.toList()
        for (w in words) if (w in BLOCKED_WORDS) return "Comando bloqueado pelo Quil: $w"
        if (Regex("\\bvacuum\\b[^;]*\\binto\\b").containsMatchIn(trimmed)) return "VACUUM INTO é bloqueado pelo Quil"
        val pragma = Regex("\\bpragma\\s+(?:[a-z_][a-z0-9_]*\\s*\\.\\s*)?([a-z_][a-z0-9_]*)").find(trimmed)
        if (pragma != null && pragma.groupValues[1] in BLOCKED_PRAGMAS) return "PRAGMA bloqueado pelo Quil: ${pragma.groupValues[1]}"
        return null
    }

    /** Troca comentários e textos/identificadores entre aspas por espaço. */
    internal fun strip(sql: String): String {
        val out = StringBuilder(sql.length)
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                c == '-' && sql.startsWith("--", i) -> {
                    val e = sql.indexOf('\n', i)
                    i = if (e < 0) sql.length else e
                    out.append(' ')
                }
                c == '/' && sql.startsWith("/*", i) -> {
                    val e = sql.indexOf("*/", i + 2)
                    i = if (e < 0) sql.length else e + 2
                    out.append(' ')
                }
                c == '\'' || c == '"' || c == '`' -> {
                    i++
                    while (i < sql.length) {
                        if (sql[i] == c) {
                            if (i + 1 < sql.length && sql[i + 1] == c) { i += 2; continue } // aspas duplicadas = escape
                            break
                        }
                        i++
                    }
                    i++
                    out.append(' ')
                }
                c == '[' -> {
                    val e = sql.indexOf(']', i + 1)
                    i = if (e < 0) sql.length else e + 1
                    out.append(' ')
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }
}
