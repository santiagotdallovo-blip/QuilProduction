package com.santiovox.quilproduction.runtime

/**
 * Tira segredos de textos que vão para a central Feedback e Erros e para pacotes de manutenção (.quilrepair):
 * cabeçalhos de autorização, tokens, senhas, JWT, credenciais em URL e chaves conhecidas. Melhor esforço: um segredo
 * sem formato reconhecível pode passar, então o pacote de manutenção só sai com a confirmação do usuário.
 */
object Redactor {
    const val MASK = "[oculto]"

    private val RULES: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("(?i)(authorization\\s*[:=]\\s*)(?:bearer|basic|token|digest)?\\s*[^\\s\"',;]+") to { m -> m.groupValues[1] + MASK },
        Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9\\-._~+/]{8,}=*") to { m -> m.groupValues[1] + " " + MASK },
        Regex(
            "(?i)((?:api[_-]?key|apikey|x-api-key|access[_-]?token|refresh[_-]?token|id[_-]?token|token|secret|client[_-]?secret|" +
                "password|passwd|senha|pwd|private[_-]?key|session|cookie)\"?\\s*[:=]\\s*\"?)[^\\s\"'&,;}<]+",
        ) to { m -> m.groupValues[1] + MASK },
        Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}") to { _ -> MASK },
        Regex("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s:@]+:[^/\\s@]+@") to { m -> m.groupValues[1] + MASK + "@" },
        Regex("\\b(sk-[A-Za-z0-9_-]{16,}|sk-ant-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|" +
            "AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[abprs]-[A-Za-z0-9-]{10,}|glpat-[A-Za-z0-9_-]{20,})\\b") to { _ -> MASK },
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----") to { _ -> MASK },
    )

    fun clean(text: String?): String? {
        if (text.isNullOrEmpty()) return text
        var out: String = text
        for ((regex, replace) in RULES) out = regex.replace(out, replace)
        return out
    }
}
