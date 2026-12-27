package com.santiovox.quilproduction.runtime

/** Um comando para o Linux nativo do Quil. [path] já vem resolvido por [TermuxProtocol.resolvePath]. */
class TermuxSpec(
    val path: String,
    val args: List<String> = emptyList(),
    val stdin: String? = null,
    val workdir: String? = null,
    val label: String? = null,
)


/**
 * Regras de comandos e pacotes do Linux nativo do Quil (os caminhos e nomes do Termux continuam aceitos).
 * Parte pura, sem Android, para ser testada. Desde a V5 o Quil não fala com o app Termux: nada aqui chama outro app.
 */
object TermuxProtocol {
    /** Limites do Quil abaixo do teto de transação do Android (~1 MB no total; textos viajam em UTF-16). */
    const val MAX_STDIN_CHARS = 180_000
    const val MAX_ARGS_CHARS = 60_000
    const val MAX_ARGS = 256


    private val PROGRAM = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,127}")

    /** Nome de pacote (pkg, pip, npm) sem opções, sem URL e sem espaços — vai como argumento separado, nunca por shell. */
    private val PACKAGE_NAME = Regex("[A-Za-z0-9@][A-Za-z0-9@._+/=<>~!^,\\[\\]*-]{0,99}")

    /** `nome=época:versão` do dpkg (golang=3:1.27.5): o único uso de ":" aceito; URLs (https://, file:) continuam recusadas. */
    private val PACKAGE_EPOCH_VERSION = Regex("[A-Za-z0-9][A-Za-z0-9+._-]{0,60}=[0-9]{1,3}:[A-Za-z0-9.+~_-]{1,60}")

    /** "python" -> `$PREFIX/bin/python`; caminhos absolutos, `~/…` e `$PREFIX/…` passam como estão. */
    fun resolvePath(command: String): String {
        val c = command.trim()
        if (c.isEmpty() || c.length > 4096 || c.any { it == '\u0000' || it == '\n' || it == '\r' }) {
            throw BridgeException("bad_args", "command inválido")
        }
        if (c.startsWith("/") || c.startsWith("~/") || c.startsWith("\$PREFIX/")) return c
        if (!PROGRAM.matches(c)) {
            throw BridgeException("bad_args", "command: nome de um programa (ex.: python) ou caminho absoluto, ~/… ou \$PREFIX/…")
        }
        return "\$PREFIX/bin/$c"
    }

    fun checkWorkdir(dir: String?): String? {
        if (dir.isNullOrEmpty()) return null
        // O Termux só expande "~/" e "$PREFIX/" (com a barra): "~" sozinho virava a pasta "/~".
        if (dir == "~" || dir == "\$PREFIX") return "$dir/"
        if (dir.startsWith("~") && !dir.startsWith("~/")) throw BridgeException("bad_args", "cwd: use ~/ (não ~usuario)")
        if (dir.length > 4096 || dir.contains('\u0000') || !(dir.startsWith("/") || dir.startsWith("~") || dir.startsWith("\$PREFIX"))) {
            throw BridgeException("bad_args", "cwd: caminho absoluto, ~/… ou \$PREFIX/…")
        }
        return dir
    }

    fun checkArgs(args: List<String>): List<String> {
        if (args.size > MAX_ARGS) throw BridgeException("too_large", "Argumentos demais (máx. $MAX_ARGS)")
        if (args.sumOf { it.length } > MAX_ARGS_CHARS) throw BridgeException("too_large", "Argumentos grandes demais; passe o conteúdo por stdin")
        if (args.any { it.contains('\u0000') }) throw BridgeException("bad_args", "Argumento com caractere nulo")
        return args
    }

    fun checkStdin(s: String?): String? {
        if (s != null && s.length > MAX_STDIN_CHARS) {
            throw BridgeException("too_large", "stdin maior que $MAX_STDIN_CHARS caracteres; envie em pedaços (Quil.linux.writeFile)")
        }
        return s
    }

    fun checkPackages(names: List<String>): List<String> {
        if (names.isEmpty() || names.size > 50) throw BridgeException("bad_args", "Informe de 1 a 50 pacotes")
        names.forEach { if (!PACKAGE_NAME.matches(it) && !PACKAGE_EPOCH_VERSION.matches(it)) throw BridgeException("bad_package", "Nome de pacote recusado: ${it.take(60)}") }
        return names
    }

    /** null se o Termux executou o comando (mesmo que o programa tenha saído com erro). */

    /** Script bash com o id do app em $1 e [args] a partir de $2 (argumentos separados: sem injeção). */
    fun bash(script: String, appId: String, vararg args: String): TermuxSpec {
        require(VirtualHost.isValidId(appId)) { "id de app inválido" }
        return TermuxSpec(resolvePath("bash"), listOf("-c", script, "quil", appId) + args)
    }

    private const val DPKG_OPTIONS = "-o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold"

    /** Modo não interativo e conclusão de instalações interrompidas (mantendo as configurações do usuário). */
    private const val PKG_PREPARE = "export DEBIAN_FRONTEND=noninteractive; shift\n" +
        "dpkg --force-confdef --force-confold --configure -a </dev/null >&2\n"

    /** O que o apt escreve enquanto o repositório é publicado: por alguns minutos o índice e os arquivos dele não batem. */
    private const val PUBLISHING = "Hash Sum mismatch|Mirror sync in progress|has unexpected size"

    /** Repete o comando até 3 vezes (15, 30 e 45 s) só quando o motivo é [PUBLISHING]; qualquer outra falha sai na hora. */
    private const val PKG_AGAIN = "again() {\n" +
        "  n=0; L=\"\${TMPDIR:-/tmp}/quil-pkg.$$\"\n" +
        "  while :; do\n" +
        "    \"$@\" 2>\"\$L\"; r=$?; cat \"\$L\" >&2; n=$((n+1))\n" +
        "    [ \$r -ne 0 ] && [ \$n -le 3 ] && grep -qE '$PUBLISHING' \"\$L\" || break\n" +
        "    echo \"O repositório está sendo publicado agora; nova tentativa em $((n*15)) s.\" >&2; sleep $((n*15))\n" +
        "    rm -rf \"\$PREFIX\"/var/lib/apt/lists/*; apt-get update >&2\n" +
        "  done\n" +
        "  rm -f \"\$L\"; return \$r\n" +
        "}\n"

    /** Dica para as falhas que têm um próximo passo claro. */
    fun packageHint(output: String): String? = when {
        output.contains("CANNOT LINK EXECUTABLE") -> "Biblioteca do ambiente antigo desatualizada: passe para o Linux do Quil (Ajustes) ou rode Quil.packages.update() e tente de novo."
        Regex(PUBLISHING).containsMatchIn(output) -> "O repositório de pacotes está sendo publicado agora. Tente de novo em alguns minutos."
        else -> null
    }

    /** Comando (e argumentos) para gerenciar pacotes; pip e npm ficam num ambiente separado por app. */
    fun packageCommand(manager: String, action: String, appId: String, packages: List<String>, ignoreScripts: Boolean, old: Boolean = false): TermuxSpec {
        fun bash(script: String, args: List<String>) = bash(script, appId, *args.toTypedArray())
        return when (manager) {
            // o Linux do Quil: assets/linux-base/bin/pkg traduz os nomes do Termux e chama o apk
            "pkg", "apk" -> if (!old) when (action) {
                // "apk": nomes e versões exatos da Alpine (o lock de dependências); "pkg": também os nomes do Termux
                "install", "remove", "search" -> TermuxSpec("pkg", listOf(action) + (if (manager == "apk") listOf("--exato") else emptyList()) + packages)
                "update" -> TermuxSpec("pkg", listOf("upgrade") + packages)
                "list" -> TermuxSpec("pkg", listOf("list-installed"))
                else -> throw BridgeException("bad_args", "Ação desconhecida: $action")
            } else when (action) {
                // Sem terminal para responder: o dpkg NUNCA pode perguntar (travou 13 min num "openssl.cnf ?" no teste
                // real). Antes, termina uma configuração que tenha sido interrompida.
                "install" -> bash(PKG_PREPARE + PKG_AGAIN + "again pkg install -y $DPKG_OPTIONS \"\$@\"", packages)
                "remove" -> bash(PKG_PREPARE + "exec apt-get remove -y $DPKG_OPTIONS \"\$@\"", packages)
                "update" -> bash(PKG_PREPARE + PKG_AGAIN + "again pkg upgrade -y $DPKG_OPTIONS", emptyList())
                "list" -> TermuxSpec(resolvePath("pkg"), listOf("list-installed"))
                "search" -> TermuxSpec(resolvePath("pkg"), listOf("search") + packages)
                else -> throw BridgeException("bad_args", "Ação desconhecida: $action")
            }
            "pip" -> {
                val need = if (old || action == "list") "" else "command -v python >/dev/null || pkg install -y python >&2\n"
                val venv = "set -e\nV=\"\$HOME/quil/\$1/venv\"; shift\n$need[ -x \"\$V/bin/python\" ] || python -m venv \"\$V\"\n"
                val pip = "exec \"\$V/bin/pip\" --disable-pip-version-check "
                when (action) {
                    "install" -> bash(venv + pip + "install \"\$@\"", packages)
                    "update" -> bash(venv + pip + "install --upgrade \"\$@\"", packages)
                    "remove" -> bash(venv + pip + "uninstall -y \"\$@\"", packages)
                    "list" -> bash(venv + pip + "list --format=json", emptyList())
                    else -> throw BridgeException("bad_args", "Ação desconhecida: $action (pip não tem busca)")
                }
            }
            "npm" -> {
                val need = if (old || action == "list") "" else "command -v npm >/dev/null || pkg install -y nodejs >&2\n"
                val dir = "set -e\nD=\"\$HOME/quil/\$1/node\"; shift\n${need}mkdir -p \"\$D\"\n"
                val flags = "--prefix \"\$D\" --no-fund --no-audit" + if (ignoreScripts) " --ignore-scripts" else ""
                when (action) {
                    "install" -> bash(dir + "exec npm install $flags \"\$@\"", packages)
                    "update" -> bash(dir + "exec npm update $flags \"\$@\"", packages)
                    "remove" -> bash(dir + "exec npm uninstall $flags \"\$@\"", packages)
                    "list" -> bash(dir + "exec npm ls --prefix \"\$D\" --json --depth=0", emptyList())
                    "search" -> bash(dir + "exec npm search --json \"\$@\"", packages)
                    else -> throw BridgeException("bad_args", "Ação desconhecida: $action")
                }
            }
            else -> throw BridgeException("bad_args", "Gerenciador desconhecido: use pkg (ou apk), pip ou npm")
        }
    }
}
