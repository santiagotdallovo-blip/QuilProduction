package com.santiovox.quilproduction

import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.DownloadFetch
import com.santiovox.quilproduction.runtime.HttpRequestSpec
import com.santiovox.quilproduction.runtime.SecretInjector
import com.santiovox.quilproduction.runtime.SecretPolicy
import com.santiovox.quilproduction.runtime.DownloadRequest
import com.santiovox.quilproduction.runtime.NativeHttp
import com.santiovox.quilproduction.runtime.NetException
import com.santiovox.quilproduction.runtime.NetPolicy
import com.santiovox.quilproduction.runtime.PartMeta
import com.santiovox.quilproduction.runtime.SafeRestore
import com.santiovox.quilproduction.runtime.Scheduler
import com.santiovox.quilproduction.runtime.SecretVault
import com.santiovox.quilproduction.runtime.VaultKeys
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Falhas que a revisão da V3 encontrou: perda ou corrupção de dados e falha silenciosa. */
class V3ReliabilityTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val policy = NetPolicy(allowPublic = false, allowLan = true, allowLoopback = true)

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    // ------------------------------------------------------------------ retomada de download

    private fun fetch(part: File, path: String = "/a", sha: Boolean = false) {
        val url = server.url(path).toString()
        DownloadFetch.run(
            NativeHttp(), DownloadRequest(url, emptyMap(), 5_000, resume = true, maxBytes = 1_000_000, hasChecksum = sha),
            policy, part, cancelled = { false }, onCall = {}, onProgress = { _, _ -> },
        )
    }

    private fun partial(content: String, path: String, validator: String?): File {
        val part = tmp.newFile("x-${System.nanoTime()}.part")
        part.writeText(content)
        PartMeta(server.url(path).toString(), validator).save(PartMeta.fileFor(part))
        return part
    }

    @Test
    fun resumesTheSameUnchangedFileWithIfRange() {
        val part = partial("01234", "/a", "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-9/10").setHeader("ETag", "\"v1\"").setBody("56789"))
        fetch(part)
        assertEquals("0123456789", part.readText())
        val sent = server.takeRequest()
        assertEquals("bytes=5-", sent.getHeader("Range"))
        assertEquals("\"v1\"", sent.getHeader("If-Range"))
    }

    @Test
    fun changedFileIsDownloadedFromTheStart() {
        val part = partial("01234", "/a", "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(200).setHeader("ETag", "\"v2\"").setBody("ABCDEFGH"))
        fetch(part)
        assertEquals("ABCDEFGH", part.readText())
    }

    @Test
    fun serverThatIgnoresIfRangeButChangedTheFileIsNotAppended() {
        val part = partial("01234", "/a", "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-9/10").setHeader("ETag", "\"v2\"").setBody("VWXYZ"))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("ETag", "\"v2\"").setBody("QRSTUVWXYZ"))
        fetch(part)
        assertEquals("QRSTUVWXYZ", part.readText())
        server.takeRequest()
        assertEquals(null, server.takeRequest().getHeader("Range"))
    }

    @Test
    fun partialFromAnotherAddressIsDiscarded() {
        val part = partial("01234", "/a", "\"v1\"")
        server.enqueue(MockResponse().setBody("outro arquivo"))
        fetch(part, path = "/b")
        assertEquals("outro arquivo", part.readText())
        assertEquals(null, server.takeRequest().getHeader("Range"))
    }

    @Test
    fun withoutValidatorOrChecksumItStartsOver() {
        val part = partial("01234", "/a", null)
        server.enqueue(MockResponse().setBody("novo"))
        fetch(part)
        assertEquals("novo", part.readText())
        assertEquals(null, server.takeRequest().getHeader("Range"))
    }

    @Test
    fun withChecksumItMayResumeWithoutValidator() {
        val part = partial("01234", "/a", null)
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-9/10").setBody("56789"))
        fetch(part, sha = true)
        assertEquals("0123456789", part.readText())
    }

    @Test
    fun wrongRangeNeverBecomesTheWholeFile() {
        val part = partial("01234", "/a", "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 7-9/10").setHeader("ETag", "\"v1\"").setBody("789"))
        server.enqueue(MockResponse().setBody("0123456789"))
        fetch(part)
        assertEquals("0123456789", part.readText())
    }

    @Test
    fun unrequestedPartialResponseIsAnError() {
        val part = File(tmp.root, "novo.part")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-1/10").setBody("01"))
        try {
            fetch(part)
            throw AssertionError("deveria falhar")
        } catch (e: NetException) {
            assertEquals("http_error", e.code)
        }
    }

    @Test
    fun weakEtagIsNotAValidator() {
        assertEquals("Wed, 01 Jan 2026 00:00:00 GMT", PartMeta.validatorOf("W/\"x\"", "Wed, 01 Jan 2026 00:00:00 GMT"))
        assertEquals(null, PartMeta.validatorOf("W/\"x\"", null))
    }

    // ------------------------------------------------------------------ restauração de backup

    private fun dir(name: String, vararg files: Pair<String, String>): File {
        val d = File(tmp.root, name)
        for ((path, text) in files) File(d, path).also { it.parentFile?.mkdirs() }.writeText(text)
        d.mkdirs()
        return d
    }

    @Test
    fun replaceSwapsTheWholeFolder() {
        val from = dir("bk/data", "novo.txt" to "n", "sub/a.txt" to "a")
        val target = dir("app/data", "velho.txt" to "v")
        assertEquals(2, SafeRestore.apply(listOf(from to target), replace = true))
        assertFalse(File(target, "velho.txt").exists())
        assertEquals("a", File(target, "sub/a.txt").readText())
        assertEquals(listOf("data"), target.parentFile!!.list()!!.toList())
    }

    @Test
    fun failureWhileCopyingKeepsEverythingThatWasThere() {
        val a = dir("bk/data", "novo.txt" to "n")
        val b = dir("bk/db", "x.db" to "banco novo")
        val data = dir("app/data", "velho.txt" to "v")
        val db = dir("app/db", "x.db" to "banco velho")
        var calls = 0
        try {
            SafeRestore.apply(listOf(a to data, b to db), replace = true) { from, to ->
                if (++calls == 2) throw IOException("sem espaço")
                from.copyRecursively(to)
            }
            throw AssertionError("deveria falhar")
        } catch (_: IOException) {
        }
        assertEquals("v", File(data, "velho.txt").readText())
        assertEquals("banco velho", File(db, "x.db").readText())
        assertEquals(setOf("data", "db"), data.parentFile!!.list()!!.toSet())
    }

    @Test
    fun mergeKeepsOtherFilesAndOverwritesTheSame() {
        val from = dir("bk/data", "igual.txt" to "novo", "extra/e.txt" to "e")
        val target = dir("app/data", "igual.txt" to "velho", "meu.txt" to "m")
        SafeRestore.apply(listOf(from to target), replace = false)
        assertEquals("novo", File(target, "igual.txt").readText())
        assertEquals("m", File(target, "meu.txt").readText())
        assertEquals("e", File(target, "extra/e.txt").readText())
    }

    @Test
    fun missingSourceLeavesTheTargetAlone() {
        val target = dir("app/db", "x.db" to "fica")
        assertEquals(0, SafeRestore.apply(listOf(File(tmp.root, "nao-existe") to target), replace = true))
        assertEquals("fica", File(target, "x.db").readText())
    }

    @Test
    fun interruptedSwapIsRecovered() {
        val target = File(tmp.root, "app/data")
        dir("app/data.restore-old", "velho.txt" to "v")
        SafeRestore.recover(target)
        assertEquals("v", File(target, "velho.txt").readText())
    }

    /** O processo morreu depois de tudo copiado, em cada ponto das renomeações: na volta, ou tudo é novo. Nunca uma pasta de cada época. */
    @Test
    fun aSwapCutAfterTheJournalIsFinishedForEveryFolder() {
        for (step in 0..4) {
            val base = tmp.newFolder("morte$step")
            val names = listOf("data", "db")
            for (n in names) { File(base, n).mkdirs(); File(base, "$n/v").writeText("velho"); File(base, "$n.restore-new").mkdirs(); File(base, "$n.restore-new/v").writeText("novo") }
            File(base, "restore-journal").writeText(names.joinToString("\n") { File(base, it).absolutePath })
            val moves = names.flatMap { listOf(File(base, it) to File(base, "$it.restore-old"), File(base, "$it.restore-new") to File(base, it)) }
            moves.take(step).forEach { (a, b) -> assertTrue(a.renameTo(b)) }
            SafeRestore.recover(File(base, "db")) // qualquer uma das pastas resolve todas
            for (n in names) assertEquals("passo $step, $n", "novo", File(base, "$n/v").readText())
            assertEquals(names.toSet(), base.list()!!.toSet())
        }
    }

    /** Sem o diário inteiro no disco, nada do que foi copiado vale: volta o que havia. */
    @Test
    fun withoutTheJournalTheOldFoldersComeBack() {
        val base = tmp.newFolder("sem"); File(base, "data.restore-old").mkdirs(); File(base, "data.restore-old/v").writeText("velho"); File(base, "data.restore-new").mkdirs(); File(base, "restore-journal.tmp").writeText("pela met")
        SafeRestore.recover(File(base, "data")); assertEquals("velho", File(base, "data/v").readText())
    }

    // ------------------------------------------------------------------ cofre de segredos

    private class MemoryKeys : VaultKeys {
        val keys = HashMap<String, SecretKey>()
        override fun obtain(alias: String, auth: Boolean) = keys.getOrPut(alias) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        override fun delete(alias: String) { keys.remove(alias) }
    }

    @Test
    fun rotationReEncryptsAndDropsTheOldKey() {
        val keys = MemoryKeys()
        val file = tmp.newFile("secrets.json").also { it.delete() }
        val vault = SecretVault(file, "quil.app.secrets", keys)
        vault.set("token", "abc")
        vault.set("senha", "123")
        assertEquals(2, vault.rotate())
        assertEquals("abc", vault.get("token"))
        assertEquals(1, keys.keys.size)
        assertFalse("quil.app.secrets" in keys.keys)
        assertTrue(keys.keys.keys.single().startsWith("quil.app.secrets"))
        // um cofre novo (processo reiniciado) lê com a chave gravada no arquivo
        assertEquals("123", SecretVault(file, "quil.app.secrets", keys).get("senha"))
        assertEquals(2, vault.rotate())
        assertEquals("123", vault.get("senha"))
    }

    @Test
    fun failedRotationKeepsTheVaultReadable() {
        val keys = MemoryKeys()
        val file = tmp.newFile("secrets2.json").also { it.delete() }
        val vault = SecretVault(file, "quil.app.secrets", keys)
        vault.set("token", "abc")
        // um item adulterado faz a rotação falhar no meio
        val o = JSONObject(file.readText())
        o.getJSONObject("items").put("zz", JSONObject().put("iv", "AAAAAAAAAAAAAAAA").put("ct", "AAAAAAAAAAAAAAAAAAAAAAAAAAA="))
        file.writeText(o.toString())
        assertTrue(runCatching { vault.rotate() }.isFailure)
        assertEquals("abc", vault.get("token"))
        assertEquals(setOf("quil.app.secrets"), keys.keys.keys)
    }

    @Test
    fun clearRemovesFileAndKeys() {
        val keys = MemoryKeys()
        val file = tmp.newFile("secrets3.json").also { it.delete() }
        val vault = SecretVault(file, "quil.app.secrets", keys)
        vault.set("a", "b")
        vault.rotate()
        vault.clear()
        assertFalse(file.exists())
        assertTrue(keys.keys.isEmpty())
    }

    // ------------------------------------------------------------------ regras dos segredos

    private fun vault(keys: MemoryKeys, clock: () -> Long = { 1_000L }) =
        SecretVault(tmp.newFile("s-${System.nanoTime()}.json").also { it.delete() }, "quil.app.secrets", keys, clock)

    @Test
    fun hostBoundSecretCannotBeReadAndOnlyGoesToItsHost() {
        val v = vault(MemoryKeys())
        v.set("api", "sk-1", SecretPolicy.parse(JSONObject().put("hosts", org.json.JSONArray().put("api.exemplo.com").put("*.cdn.exemplo.com")), 0))
        assertCode("secret_not_exportable") { v.get("api") }
        assertEquals("sk-1", v.useFor("api", "api.exemplo.com"))
        assertEquals("sk-1", v.useFor("api", "a.cdn.exemplo.com"))
        for (host in listOf("cdn.exemplo.com", "evil.com", "api.exemplo.com.evil.com", "xapi.exemplo.com")) {
            assertCode("secret_host_denied") { v.useFor("api", host) }
        }
    }

    @Test
    fun editingTheRuleInTheFileBreaksDecryption() {
        val keys = MemoryKeys()
        val file = tmp.newFile("regra.json").also { it.delete() }
        val v = SecretVault(file, "quil.app.secrets", keys)
        v.set("api", "sk-1", SecretPolicy(hosts = listOf("api.exemplo.com"), exportable = false))
        val o = JSONObject(file.readText())
        o.getJSONObject("items").getJSONObject("api").getJSONObject("policy").put("exportable", true)
        file.writeText(o.toString())
        assertCode("vault_corrupted") { v.get("api") }
    }

    @Test
    fun expiredSecretIsDeleted() {
        var t = 1_000L
        val v = vault(MemoryKeys()) { t }
        v.set("temp", "x", SecretPolicy(expiresAt = 2_000))
        assertEquals("x", v.get("temp"))
        t = 2_000
        assertCode("secret_expired") { v.get("temp") }
        assertEquals(emptyList<String>(), v.keys())
    }

    @Test
    fun authSecretsUseTheirOwnKeyAndSurviveRotation() {
        val keys = MemoryKeys()
        val v = vault(keys)
        v.set("normal", "a")
        v.set("forte", "b", SecretPolicy(auth = true))
        assertEquals(1, v.rotate())
        assertEquals("a", v.get("normal"))
        assertEquals("b", v.get("forte"))
        assertTrue("quil.app.secrets.auth" in keys.keys)
    }

    @Test
    fun placeholdersOnlyTravelEncryptedAndToTheHost() {
        val headers = mapOf("Authorization" to "Bearer {{secret:api}}", "Accept" to "*/*")
        val used = mutableListOf<String>()
        val out = SecretInjector.expand(headers, "api.exemplo.com", secure = true) { n, h -> used += "$n@$h"; "sk-9" }
        assertEquals("Bearer sk-9", out["Authorization"])
        assertEquals(listOf("api@api.exemplo.com"), used)
        assertEquals(setOf("Authorization"), SecretInjector.namesIn(headers))
        assertCode("secret_host_denied") { SecretInjector.expand(headers, "192.168.0.10", secure = false) { _, _ -> "sk" } }
        assertEquals("Bearer sk", SecretInjector.expand(headers, "127.0.0.1", secure = false) { _, _ -> "sk" }["Authorization"])
    }

    @Test
    fun secretHeadersDoNotFollowRedirectsToAnotherOrigin() {
        val other = MockWebServer().apply { start(); enqueue(MockResponse().setBody("ok")) }
        try {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/x").toString()))
            val spec = HttpRequestSpec(server.url("/a").toString(), headers = mapOf("X-Meu" to "segredo", "X-Livre" to "1"), secretHeaders = setOf("x-meu"))
            NativeHttp().fetch(spec, policy)
            val arrived = other.takeRequest()
            assertEquals(null, arrived.getHeader("X-Meu"))
            assertEquals("1", arrived.getHeader("X-Livre"))
        } finally {
            other.shutdown()
        }
    }

    private fun assertCode(code: String, block: () -> Unit) {
        try {
            block()
            throw AssertionError("deveria falhar com $code")
        } catch (e: BridgeException) {
            assertEquals(code, e.code)
        }
    }

    // ------------------------------------------------------------------ agendamento

    @Test
    fun schedulingNeedsPermanentPermissions() {
        val saved = mapOf(QuilPermission.SCHEDULE to PermState.ALLOW, QuilPermission.NOTIFICATIONS to PermState.ASK)
        val needed = listOf(QuilPermission.SCHEDULE, QuilPermission.NOTIFICATIONS)
        assertEquals(listOf(QuilPermission.NOTIFICATIONS), Scheduler.missingPermanent(needed) { saved[it] ?: PermState.ASK })
        assertEquals(emptyList<QuilPermission>(), Scheduler.missingPermanent(listOf(QuilPermission.SCHEDULE)) { PermState.ALLOW })
    }
}
