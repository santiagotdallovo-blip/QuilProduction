package com.santiovox.quilproduction

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.DebugRecorder
import com.santiovox.quilproduction.runtime.RepairPackage
import com.santiovox.quilproduction.runtime.SecretVault
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M-H11: um segredo usado de verdade (cofre, cabeçalho de um pedido, erro que o cita) não pode aparecer em lugar nenhum fora do cofre:
 * nem nos arquivos do Quil, nem no pacote de reparo, no texto para a IA, no histórico, no relatório de depuração, no registro do Android ou numa notificação.
 */
@RunWith(AndroidJUnit4::class)
class CredentialsTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val canary = "Kn4ri0" + java.lang.Long.toString(System.nanoTime(), 36) + "Zq"

    @Before fun grant() { if (Build.VERSION.SDK_INT >= 33) quil.instrumentation.uiAutomation.grantRuntimePermission(c.packageName, Manifest.permission.POST_NOTIFICATIONS) }
    @After fun clean() = quil.cleanUp()

    private val forms by lazy {
        listOf(canary.toByteArray(), canary.toByteArray(Charsets.UTF_16LE)) + (0..2).map { pad ->
            // o mesmo texto dentro de um base64, em cada um dos três alinhamentos (sem as pontas, que dependem do vizinho)
            android.util.Base64.encode(ByteArray(pad) { 65 } + canary.toByteArray(), android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING).let { it.copyOfRange(4, it.size - 3) }
        }
    }

    private fun has(bytes: ByteArray): Boolean = forms.any { f -> (0..bytes.size - f.size).any { i -> bytes[i] == f[0] && f.indices.all { bytes[i + it] == f[it] } } }

    private fun leaks(root: File): List<String> = root.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }.filter { it.isFile && it.length() in 1..40_000_000 }
        .filter { f -> runCatching { has(f.readBytes()) }.getOrDefault(false) }.map { it.relativeTo(root).path }.toList()

    @Test
    fun aSecretInUseStaysOnlyInTheVault() {
        assertTrue("o detector acha o que procura", has("x=$canary;".toByteArray()) && has(android.util.Base64.encode("ab$canary--".toByteArray(), 0)) && !has("nada".toByteArray()))
        val got = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    s.soTimeout = 5_000; val r = s.getInputStream().bufferedReader(); val sb = StringBuilder()
                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; sb.append(l).append('\n') }
                    got += sb.toString(); s.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 2\r\nConnection: close\r\n\r\nno".toByteArray())
                }
            }
        }
        val permissions = listOf("network.loopback", "notifications", "network.internet")
        val app = quil.install("Cofre", permissions)
        try {
            val s = quil.open(app)
            s.js(
                """
                await Quil.secrets.set('chave', '$canary', { hosts: ['127.0.0.1'], exportable: false });
                await Quil.secrets.set('visivel', '$canary');
                const r = await Quil.http.fetch('http://127.0.0.1:${server.localPort}/x', { headers: { Authorization: 'Bearer {{secret:chave}}' } });
                await Quil.notifications.show({ title: 'Conta', body: 'Resposta ' + r.status });
                const t = await Quil.secrets.get('visivel');
                console.error('falhou: Authorization: Bearer ' + t); console.warn('api_key=' + t);
                Quil.http.fetch('http://127.0.0.1:1/?token=' + t).catch(e => console.error(e.message));
                setTimeout(() => { throw new Error('sem acesso, token=' + t); }, 0);
                await new Promise(ok => setTimeout(ok, 1500)); return 1
                """,
            )
            assertTrue("o segredo foi mesmo usado", got.any { "Bearer $canary" in it })

            val repo = quil.container.repository; val www = File(repo.appDir(app.id), "www").takeIf { it.isDirectory } ?: repo.appDir(app.id)
            val found = ArrayList<String>()
            fun check(where: String, text: String) { if (has(text.toByteArray())) found += "$where: " + text.lines().filter { canary in it }.take(2) }
            val zip = ByteArrayOutputStream().also { RepairPackage.write(c, quil.container.diagnostics, app, www, RepairPackage.PARTS.keys, it) }
            var entries = 0
            ZipInputStream(ByteArrayInputStream(zip.toByteArray())).use { z -> while (true) { val e = z.nextEntry ?: break; entries++; check("pacote de reparo, ${e.name}", z.readBytes().decodeToString()) } }
            assertTrue("o pacote tem conteúdo", entries > 3)
            check("texto para a IA", RepairPackage.text(c, quil.container.diagnostics, quil.container.limitations, app, www, 400_000))
            val events = quil.container.debug.events(app.id)
            check("relatório de depuração", DebugRecorder.report(emptyList(), events, quil.container.audit.read(app.id).map { it.toString() }))
            check("histórico", quil.container.audit.read(app.id).joinToString("\n"))
            c.getSystemService(NotificationManager::class.java).activeNotifications.forEach { n -> check("notificação", n.notification.extras.keySet().joinToString { k -> @Suppress("DEPRECATION") "$k=${n.notification.extras.get(k)}" }) }
            check("registro do Android", Runtime.getRuntime().exec(arrayOf("logcat", "-d", "--pid=${android.os.Process.myPid()}")).inputStream.use { it.readBytes().decodeToString() })
            s.close()
            found += leaks(c.dataDir).map { "arquivo $it" }
            found += leaks(File(c.getExternalFilesDir(null)!!.parentFile!!.path)).map { "arquivo externo $it" }
            assertEquals("lugares com o segredo", emptyList<String>(), found)

            // trocar a chave: tudo continua legível e a antiga deixa de existir
            val vault = SecretVault.of(app.id, repo.appDir(app.id))
            val before = File(repo.appDir(app.id), "secrets.json").readText()
            assertEquals(2, vault.rotate())
            assertEquals(canary, vault.get("visivel")); assertEquals(canary, vault.useFor("chave", "127.0.0.1"))
            val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val old = org.json.JSONObject(before).optString("alias").ifEmpty { com.santiovox.quilproduction.runtime.AppKeys.secretsAlias(app.id) }
            assertTrue("a chave antiga foi apagada", !store.containsAlias(old))
            File(repo.appDir(app.id), "secrets.json").writeText(before)
            assertTrue("o cofre antigo não abre mais", runCatching { SecretVault(File(repo.appDir(app.id), "secrets.json"), com.santiovox.quilproduction.runtime.AppKeys.secretsAlias(app.id)).get("visivel") }.getOrNull() != canary)
        } finally { server.close() }
    }
}
