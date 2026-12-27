package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.TermuxProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TermuxProtocolTest {
    private val appId = "abcdefghijklmnop"

    private fun code(block: () -> Unit): String = try {
        block(); "ok"
    } catch (e: BridgeException) {
        e.code
    }

    @Test
    fun programNamesResolveInsidePrefix() {
        assertEquals("\$PREFIX/bin/python", TermuxProtocol.resolvePath("python"))
        assertEquals("/data/data/com.termux/files/usr/bin/ls", TermuxProtocol.resolvePath("/data/data/com.termux/files/usr/bin/ls"))
        assertEquals("~/script.sh", TermuxProtocol.resolvePath("~/script.sh"))
        assertEquals("\$PREFIX/bin/g++", TermuxProtocol.resolvePath("g++"))
    }

    @Test
    fun shellSyntaxIsNotAProgramName() {
        for (bad in listOf("", "ls; rm -rf /", "a b", "x\ny", "../bin/ls", "-rf", "\$(id)", "a|b")) {
            assertEquals(bad, "bad_args", code { TermuxProtocol.resolvePath(bad) })
        }
    }

    @Test
    fun packageNamesRejectOptionsAndUrls() {
        TermuxProtocol.checkPackages(listOf("requests", "numpy>=1.2,<3", "uvicorn[standard]", "@types/node", "lodash@^4.17", "python-numpy", "g++", "lua54=5.4.9", "golang=3:1.27.5"))
        for (bad in listOf("--index-url=http://x", "-y", "https://evil/p.tar.gz", "git+ssh://x", "a b", "x;y", "\$(id)", "", "file:../x", "a=b:c", "x=1:2:3 y", "http=1:ftp://x/y")) {
            assertEquals(bad, "bad_package", code { TermuxProtocol.checkPackages(listOf(bad)) })
        }
        assertEquals("bad_args", code { TermuxProtocol.checkPackages(emptyList()) })
    }

    @Test
    fun packageCommandsPassNamesAsArgumentsNeverInTheScript() {
        for (manager in listOf("pkg", "pip", "npm")) {
            val spec = TermuxProtocol.packageCommand(manager, "install", appId, listOf("left-pad"), ignoreScripts = false)
            assertTrue(spec.args.last() == "left-pad")
            assertTrue("o nome do pacote não pode entrar no texto do script", spec.args.none { it.contains("left-pad") && it.length > "left-pad".length })
        }
        val pip = TermuxProtocol.packageCommand("pip", "install", appId, listOf("x"), false)
        assertEquals(listOf("-c", pip.args[1], "quil", appId, "x"), pip.args)
        assertTrue(pip.args[1].contains("\$HOME/quil/\$1/venv"))
        assertTrue(TermuxProtocol.packageCommand("npm", "install", appId, listOf("x"), true).args[1].contains("--ignore-scripts"))
        assertEquals("bad_args", code { TermuxProtocol.packageCommand("apt", "install", appId, listOf("x"), false) })
        for (action in listOf("install", "remove", "update")) {
            val spec = TermuxProtocol.packageCommand("pkg", action, appId, if (action == "update") emptyList() else listOf("python"), false, old = true)
            val script = spec.args[1]
            assertTrue(script, "--force-confold" in script && "DEBIAN_FRONTEND=noninteractive" in script && "--configure -a" in script)
            // o pacote vai como argumento separado, nunca dentro do script
            assertTrue("python" !in script)
        }
        // no Linux do Quil quem trabalha é o pkg da base (assets/linux-base/bin/pkg): programa e nomes, sem script nenhum
        TermuxProtocol.packageCommand("pkg", "install", appId, listOf("python", "git"), false).let { assertEquals("pkg" to listOf("install", "python", "git"), it.path to it.args) }
        assertEquals(listOf("install", "--exato", "git=2.52.0-r0"), TermuxProtocol.packageCommand("apk", "install", appId, listOf("git=2.52.0-r0"), false).args)
        assertEquals(listOf("upgrade"), TermuxProtocol.packageCommand("pkg", "update", appId, emptyList(), false).args)
        assertTrue(TermuxProtocol.packageHint("CANNOT LINK EXECUTABLE \"ffmpeg\": ...") != null)
        assertTrue(TermuxProtocol.packageHint("ok") == null)
        assertEquals("~/", TermuxProtocol.checkWorkdir("~"))
        assertEquals("\$PREFIX/", TermuxProtocol.checkWorkdir("\$PREFIX"))
        assertEquals("~/x", TermuxProtocol.checkWorkdir("~/x"))
        assertEquals("bad_args", code { TermuxProtocol.checkWorkdir("~root") })
        assertEquals("bad_args", code { TermuxProtocol.packageCommand("pip", "search", appId, listOf("x"), false) })
    }

    @Test(expected = IllegalArgumentException::class)
    fun appIdCannotCarryShellText() {
        TermuxProtocol.bash("echo", "x\"; rm -rf ~; \"")
    }

    /** Roda o script de verdade, com `pkg`, `apt-get`, `dpkg` e `sleep` de mentira: [failures] é o que cada tentativa escreve ao falhar. */
    private fun install(vararg failures: String): Pair<Int, String> {
        val bash = listOf("/bin/bash", "C:/Program Files/Git/bin/bash.exe").firstOrNull { java.io.File(it).isFile }
        org.junit.Assume.assumeTrue("sem bash neste computador", bash != null)
        val dir = java.nio.file.Files.createTempDirectory("quil-pkg").toFile()
        failures.forEachIndexed { i, f -> java.io.File(dir, "falha${i + 1}").writeText(f + "\n") }
        java.io.File(dir, "log").writeText("")
        val fake = "D='${dir.path.replace('\\', '/')}'; export TMPDIR=\"\$D\" PREFIX=\"\$D/usr\"; mkdir -p \"\$PREFIX/var/lib/apt/lists\"\n" +
            "dpkg() { :; }; sleep() { echo \"sleep \$1\" >>\"\$D/log\"; }; apt-get() { echo \"apt-get \$1\" >>\"\$D/log\"; }\n" +
            "pkg() { echo \"pkg \$1\" >>\"\$D/log\"; k=$(grep -c '^pkg' \"\$D/log\"); [ -f \"\$D/falha\$k\" ] || return 0; cat \"\$D/falha\$k\" >&2; return 100; }\n"
        val args = TermuxProtocol.packageCommand("pkg", "install", appId, listOf("clang"), false, old = true).args
        // num arquivo, e não em -c: o Windows estraga as aspas dos argumentos. args = -c, script, "quil" ($0), id do app ($1), pacotes
        val script = java.io.File(dir, "script.sh").apply { writeText(fake + args[1]) }
        val p = ProcessBuilder(listOf(bash!!, script.path.replace('\\', '/')) + args.drop(3)).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString(); val code = p.waitFor()
        assertTrue(out, "syntax error" !in out)
        return (code to java.io.File(dir, "log").readText().trim().replace("\n", ", ")).also { dir.deleteRecursively() }
    }

    @Test
    fun aRepositoryBeingPublishedIsRetriedAndOtherFailuresAreNot() {
        assertEquals(0 to "pkg install", install())
        val sync = "E: Failed to fetch https://x/Packages.gz  File has unexpected size (1 != 2). Mirror sync in progress?"
        assertEquals(0 to "pkg install, sleep 15, apt-get update, pkg install", install(sync))
        assertEquals("desiste depois de três", 100 to "pkg install, sleep 15, apt-get update, pkg install, sleep 30, apt-get update, pkg install, sleep 45, apt-get update, pkg install", install(sync, sync, sync, sync))
        assertEquals("sem rede não adianta esperar", 100 to "pkg install", install("E: Some index files failed to download. Could not resolve host"))
        assertEquals(100 to "pkg install", install("E: Unable to locate package clang"))
        assertTrue(TermuxProtocol.packageHint(sync)!!.contains("em alguns minutos"))
    }

    @Test
    fun limitsProtectTheBinderTransaction() {
        assertEquals("too_large", code { TermuxProtocol.checkStdin("a".repeat(TermuxProtocol.MAX_STDIN_CHARS + 1)) })
        assertEquals("too_large", code { TermuxProtocol.checkArgs(listOf("a".repeat(TermuxProtocol.MAX_ARGS_CHARS + 1))) })
        assertEquals("bad_args", code { TermuxProtocol.checkArgs(listOf("a\u0000b")) })
        assertEquals("bad_args", code { TermuxProtocol.checkWorkdir("relativo/caminho") })
        assertNull(TermuxProtocol.checkWorkdir(""))
    }

}
