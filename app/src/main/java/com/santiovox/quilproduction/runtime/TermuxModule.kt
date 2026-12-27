package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.permissions.QuilPermission
import org.json.JSONArray
import org.json.JSONObject

/**
 * API `Quil.termux` e `Quil.packages` para o Linux nativo do Quil (Quil Native Linux Engine, [TermuxInternal]).
 *
 * V5 §06 — independência do app Termux: o Quil não procura, não chama e não depende do app Termux. Não há mais
 * RUN_COMMAND, nem `<queries>` para `com.termux` (o Quil nem consegue ver se ele está instalado), nem preferência
 * automática por ele. Os nomes `termux.*` ficam por compatibilidade com apps antigos e levam ao motor do próprio Quil:
 * - modo de código confiável ligado ([TrustedMode]) → Linux nativo ([LinuxBase]: Alpine e o repositório do Quil);
 * - desligado → o SDK leva o pedido à máquina virtual (v86, isolada no processo do WebView), com os caminhos do Termux.
 */
object TermuxModule {
    /** Pedidos antigos com `backend: 'external'` passam a usar o motor do Quil (adaptador de compatibilidade). */
    private val BACKENDS = setOf("auto", "internal", "external")

    fun backend(requested: String?): String {
        val b = requested?.takeIf { it.isNotBlank() } ?: "auto"
        if (b !in BACKENDS) throw BridgeException("bad_args", "backend: auto ou internal")
        return "internal"
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        // Sem permissão: só diz qual motor um pedido usaria (nada é executado).
        m["termux.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val trusted = TrustedMode.enabled(c)
            val native = TermuxInternal.available(c)
            JSONObject()
                // O app Termux não é usado nem procurado (V5): estes campos ficam por compatibilidade.
                .put("installed", false)
                .put("version", JSONObject.NULL)
                .put("androidPermission", false)
                .put("externalApp", "not_used")
                .put("quilPermission", ctx.gate.peek(QuilPermission.TERMUX).name.lowercase())
                .put("trustedMode", trusted)
                .put("backend", if (trusted && native) "internal" else "linux")
                .put("internal", TermuxInternal.status(c, ctx.app.id))
        }

        // Passo a passo do motor do Quil (não há configuração em outro app).
        m["termux.setup"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            val c = ctx.services.context
            val trusted = TrustedMode.enabled(c)
            val steps = JSONArray()
            if (!TermuxInternal.available(c)) {
                steps.put("${LinuxBase.missing(c) ?: "O Linux nativo não veio para este processador."} O app usa a máquina virtual do Quil (Linux interno).")
            } else if (!trusted) {
                steps.put("O app usa a máquina virtual do Quil (isolada). Para o Linux nativo, mais rápido e com milhares de pacotes, ligue Ajustes > Modo de código confiável.")
                steps.put("${NativeWall.inWords} Só ligue para apps em que você confia.")
            } else {
                steps.put("Deixe a permissão \"${QuilPermission.TERMUX.title}\" em Permitir para este app (Detalhes do app > Permissões).")
                steps.put("Na primeira execução o Quil pede a sua confirmação; depois prepara o ambiente (~70 MB) sozinho, sem precisar de internet.")
            }
            JSONObject()
                .put("installed", false)
                .put("androidPermission", false)
                .put("command", "")
                .put("trustedMode", trusted)
                .put("fallback", if (trusted && TermuxInternal.available(c)) "internal" else "quil")
                .put("steps", steps)
        }

        m["termux.run"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            backend(p.optString("backend", ""))
            TermuxInternal.run(ctx, p).put("backend", "internal")
        }

        // Confirmação das restaurações de dependências (Quil.packages.restore): o resumo vem do SDK, a pergunta e o registro
        // são do Quil. O lock é o que o app diz que vai aplicar; quem tem a permissão "termux" executa o que quiser por
        // termux.run, então isto é cortesia de transparência (como a das outras ações de pacotes).
        m["packages.confirm"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            backend(p.optString("backend", ""))
            TermuxInternal.ensureAllowed(ctx)
            val lines = p.optJSONArray("lines")?.let { a -> (0 until minOf(a.length(), 40)).map { summaryLine(a.optString(it)) } }.orEmpty()
            if (lines.isEmpty()) throw BridgeException("bad_args", "lines: informe o resumo do que será restaurado")
            val verb = when (p.optString("action", "restore")) { "remove" -> "remover"; else -> "restaurar" }
            val ok = ctx.services.host.confirm(
                "Dependências no Linux nativo",
                "«${ctx.app.name}» quer $verb as dependências abaixo (resumo informado pelo app, neste Linux só dele):\n${lines.joinToString("\n")}",
                verb.replaceFirstChar { it.uppercase() },
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            ctx.audit("packages", "$verb dependências (${lines.size} linhas) (Linux nativo)")
            JSONObject().put("confirmed", true)
        }

        // Gerenciador de pacotes do Linux nativo. A confirmação mostra exatamente o que será instalado. Atenção: ela é
        // uma cortesia deste método — quem tem a permissão "termux" pode executar qualquer coisa por termux.run.
        for (action in listOf("install", "remove", "update", "list", "search")) {
            m["packages.$action"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
                backend(p.optString("backend", ""))
                val manager = p.optString("manager", "pkg")
                val raw = p.optJSONArray("packages")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val needsNames = action == "install" || action == "remove" || action == "search" || (action == "update" && manager == "pip")
                val names = if (needsNames || raw.isNotEmpty()) TermuxProtocol.checkPackages(raw) else raw
                val ignoreScripts = p.optBoolean("ignoreScripts", false)
                TermuxInternal.ensureAllowed(ctx)
                val spec = TermuxProtocol.packageCommand(manager, action, ctx.app.id, names, ignoreScripts, old = LinuxBase.usesOld(TermuxInternal.paths(ctx.services.context, ctx.app.id).base))
                if (action == "install" || action == "remove" || action == "update") {
                    val verb = mapOf("install" to "instalar", "remove" to "remover", "update" to "atualizar")[action]
                    val where = when (manager) {
                        "pip" -> "pip, ambiente Python só deste app"
                        "npm" -> "npm, pasta só deste app"
                        else -> "pkg, no Linux nativo deste app"
                    }
                    val list = if (names.isEmpty()) "todos os pacotes instalados" else names.joinToString(", ")
                    val scripts = if (manager == "npm" && !ignoreScripts && action != "remove") "\n\nOs scripts de instalação dos pacotes serão executados." else ""
                    val ok = ctx.services.host.confirm(
                        "Pacotes no Linux nativo",
                        "«${ctx.app.name}» quer $verb ($where):\n$list$scripts",
                        verb!!.replaceFirstChar { it.uppercase() },
                    )
                    if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
                }
                ctx.audit("packages", "$manager $action ${names.joinToString(" ")} (Linux nativo)")
                val timeout = p.optLong("timeout", if (action == "list" || action == "search") 120_000L else 900_000L).coerceIn(5_000, MAX_TIMEOUT_MS)
                // Baixar pacotes é ir à internet: pede network.internet (os programas do pacote rodam com essa rede). O que veio no APK
                // instala sem ela: {offline: true} não pede nada e usa só o repositório do Quil.
                val system = manager == "pkg" || manager == "apk"
                val offline = p.optBoolean("offline", false)
                val needsNet = !offline && action != "list" && !(system && action == "remove")
                val r = TermuxInternal.runSpec(ctx, spec, timeout, forceNetwork = needsNet)
                if (!r.optBoolean("ok")) TermuxProtocol.packageHint(r.optString("stdout") + r.optString("stderr"))?.let { r.put("hint", it) }
                // O ambiente antigo guardava os .deb baixados, que não servem a mais ninguém.
                if (system && (action == "install" || action == "update")) r.put("cacheFreed", TermuxInternal.cleanPackageCache(ctx))
                r
            }
        }
    }

    /** Texto de uma linha do resumo informado pelo app: sem quebras de linha nem controles, cortado. */
    private fun summaryLine(s: String) = s.filter { it >= ' ' && it != '\u007f' }.take(120)

    private const val MAX_TIMEOUT_MS = 30 * 60_000L
}
