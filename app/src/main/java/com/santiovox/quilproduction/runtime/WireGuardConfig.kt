package com.santiovox.quilproduction.runtime

/**
 * Prepara o texto de uma configuração WireGuard (formato wg-quick) fornecida por um app. Quem decide QUAIS
 * aplicativos do aparelho passam pela VPN é o Quil, nunca o texto do app: as linhas de inclusão e exclusão são
 * descartadas e, por padrão, só o tráfego do próprio Quil entra no túnel.
 */
object WireGuardConfig {
    const val MAX_CHARS = 8_000
    private val APP_LINES = Regex("""^\s*(IncludedApplications|ExcludedApplications)\s*=.*$""", RegexOption.IGNORE_CASE)
    private val SECTION = Regex("""^\s*\[Interface]\s*(#.*)?$""", RegexOption.IGNORE_CASE)

    fun scoped(text: String, ownPackage: String, allApps: Boolean): String {
        if (text.length > MAX_CHARS) throw BridgeException("too_large", "Configuração grande demais")
        val lines = text.lines().filterNot { APP_LINES.matches(it) }
        if (lines.none { SECTION.matches(it) }) throw BridgeException("bad_args", "Configuração sem a seção [Interface]")
        if (allApps) return lines.joinToString("\n")
        val out = ArrayList<String>(lines.size + 2)
        for (line in lines) {
            out.add(line)
            if (SECTION.matches(line)) out.add("IncludedApplications = $ownPackage")
        }
        return out.joinToString("\n")
    }
}
