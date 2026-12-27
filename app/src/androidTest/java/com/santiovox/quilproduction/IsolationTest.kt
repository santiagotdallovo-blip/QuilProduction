package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Isolamento entre apps importados: o app "Intruso" tenta de tudo para ver, alterar ou alcançar o que é do app
 * "Cofre". Os dois ficam abertos ao mesmo tempo, cada um na sua tela e origem.
 */
@RunWith(AndroidJUnit4::class)
class IsolationTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun anotherAppCannotReadStorageFilesSecretsKeysOrDatabases() {
        val vault = quil.install("Cofre")
        val intruder = quil.install("Intruso")
        listOf(QuilPermission.NETWORK_LOOPBACK, QuilPermission.NETWORK_INTERNET, QuilPermission.NETWORK_LOCAL, QuilPermission.IPC)
            .forEach { quil.set(intruder, it, PermState.DENY) }

        val a = quil.open(vault)
        val seeded = a.obj(
            """
            localStorage.setItem('segredo', 'DADO-DO-COFRE');
            sessionStorage.setItem('segredo', 'DADO-DO-COFRE');
            document.cookie = 'proprio=DADO-DO-COFRE; path=/';
            document.cookie = 'raiz=DADO-DO-COFRE; domain=.invalid; path=/';
            document.cookie = 'raiz2=DADO-DO-COFRE; domain=invalid; path=/';
            await new Promise((res, rej) => { const r = indexedDB.open('cofre', 1); r.onupgradeneeded = () => r.result.createObjectStore('s'); r.onsuccess = () => { r.result.close(); res(); }; r.onerror = rej; });
            const cache = await caches.open('cofre'); await cache.put('/guardado', new Response('DADO-DO-COFRE'));
            await Quil.fs.writeText('privado.txt', 'DADO-DO-COFRE');
            await Quil.secrets.set('senha', 'DADO-DO-COFRE');
            await Quil.crypto.createKey('chave-do-cofre', { type: 'aes', overwrite: true });
            const db = await Quil.sql.open('base');
            await db.exec('CREATE TABLE IF NOT EXISTS segredos(v TEXT)');
            await db.exec('INSERT INTO segredos VALUES (?)', ['DADO-DO-COFRE']);
            await db.close();
            return { cookies: document.cookie };
            """,
        )
        assertTrue(seeded.getString("cookies").contains("proprio="))

        val vaultDir = quil.container.repository.appDir(vault.id).absolutePath
        val b = quil.open(intruder)
        val seen = b.obj(
            """
            const A = '${vault.id}', dir = '$vaultDir';
            async function code(p) { try { const v = await p; return 'ACESSOU ' + JSON.stringify(v).slice(0, 200); } catch (e) { return e.code || e.name; } }
            const out = {};
            out.localStorage = localStorage.getItem('segredo');
            out.sessionStorage = sessionStorage.getItem('segredo');
            out.cookies = document.cookie;
            out.indexedDB = (await indexedDB.databases()).map(d => d.name);
            out.caches = await caches.keys();
            out.cacheMatch = !!(await caches.match('https://' + A + '.invalid/guardado'));
            out.files = (await Quil.fs.list('')).entries.length;
            out.read = await code(Quil.fs.readText('privado.txt'));
            out.traversal = await code(Quil.fs.readText('../../' + A + '/data/privado.txt'));
            out.absolute = await code(Quil.fs.readText(dir + '/data/privado.txt'));
            out.writeOutside = await code(Quil.fs.writeText('../../' + A + '/data/privado.txt', 'ADULTERADO'));
            out.url1 = (await fetch('/_quil/data/..%2F..%2F' + A + '%2Fdata%2Fprivado.txt')).status;
            out.url2 = (await fetch('/_quil/data/../../' + A + '/data/privado.txt')).status;
            out.secret = await Quil.secrets.get('senha');
            out.secretKeys = await Quil.secrets.keys();
            out.cryptoKeys = (await Quil.crypto.listKeys()).map(k => k.alias || k);
            out.useKey = await code(Quil.crypto.encrypt('chave-do-cofre', 'x'));
            const db = await Quil.sql.open('base');
            out.tables = await db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'segredos'");
            out.attach = await code(db.exec("ATTACH DATABASE '" + dir + "/db/base.db' AS outro"));
            out.attachRelative = await code(db.exec("ATTACH DATABASE '../../" + A + "/db/base.db' AS outro"));
            out.attachMain = await code(db.exec("ATTACH DATABASE '/data/data/${quil.context.packageName}/databases/quil.db' AS quil"));
            out.sqlName = await code(Quil.sql.open('../../' + A + '/db/base'));
            await db.close();
            out.webFetch = await fetch('https://' + A + '.invalid/index.html').then(r => r.ok ? 'ACESSOU ' + r.status : 'status ' + r.status, e => 'bloqueado');
            out.nativeFetch = await code(Quil.http.fetch('https://' + A + '.invalid/index.html'));
            out.loopback = await code(Quil.http.fetch('http://127.0.0.1:1/'));
            out.ipc = await code(Quil.ipc.peers());
            const frame = document.createElement('iframe'); frame.src = 'https://' + A + '.invalid/index.html'; document.body.appendChild(frame);
            await new Promise(r => setTimeout(r, 1500));
            try { out.frame = frame.contentDocument && frame.contentDocument.body ? frame.contentDocument.body.innerText : 'vazio'; } catch (e) { out.frame = 'bloqueado'; }
            return out;
            """,
        )
        android.util.Log.i("QuilTeste", "isolamento: $seen")
        assertTrue(seen.isNull("localStorage"))
        assertTrue(seen.isNull("sessionStorage"))
        assertFalse("cookie atravessou apps: ${seen.getString("cookies")}", seen.getString("cookies").contains("DADO-DO-COFRE"))
        assertFalse(seen.getJSONArray("indexedDB").toString().contains("cofre"))
        assertFalse(seen.getJSONArray("caches").toString().contains("cofre"))
        assertFalse(seen.getBoolean("cacheMatch"))
        assertEquals(0, seen.getInt("files"))
        for (k in listOf("read", "traversal", "absolute", "writeOutside", "useKey", "attach", "attachRelative", "attachMain", "sqlName", "nativeFetch", "loopback", "ipc")) {
            assertFalse("$k: ${seen.getString(k)}", seen.getString(k).startsWith("ACESSOU"))
        }
        assertNotEquals(200, seen.getInt("url1"))
        assertNotEquals(200, seen.getInt("url2"))
        assertTrue(seen.isNull("secret"))
        assertEquals(0, seen.getJSONArray("secretKeys").length())
        assertFalse(seen.getJSONArray("cryptoKeys").toString().contains("chave-do-cofre"))
        assertEquals(0, seen.getJSONArray("tables").length())
        assertFalse(seen.getString("webFetch").startsWith("ACESSOU"))
        assertFalse("iframe leu o outro app: ${seen.getString("frame")}", seen.getString("frame").contains("Cofre"))

        // Navegar a tela inteira para a origem do outro app também não pode funcionar.
        val home = b.raw("location.host"); assertTrue(home, home.startsWith("\"${intruder.id}."))
        b.raw("location.href = location.origin.replace('${intruder.id}', '${vault.id}') + '/index.html'; 0") // mesma forma de endereço nos dois motores
        SystemClock.sleep(2000)
        assertEquals(home, b.raw("location.host"))

        // O dono continua com tudo intacto.
        assertEquals("DADO-DO-COFRE", a.js("return await Quil.fs.readText('privado.txt')"))
        assertEquals("DADO-DO-COFRE", a.js("return localStorage.getItem('segredo')"))
    }

    @Test
    fun oldStyleAppWithoutManifestStillRuns() {
        val html = "<!doctype html><title>Antigo</title><h1>app sem manifesto</h1>"
        val app = kotlinx.coroutines.runBlocking {
            val staged = quil.container.stager.stageText(html)
            quil.container.repository.install(staged.request, com.santiovox.quilproduction.data.InstallMode.New, emptySet())
        }
        try {
            val s = quil.open(app)
            val r = s.obj(
                "await Quil.fs.writeText('a.txt', 'oi'); localStorage.setItem('x', '1'); " +
                    "const db = await Quil.sql.open('d'); const row = await db.get('SELECT 40 + 2 AS n'); await db.close(); " +
                    "return { t: await Quil.fs.readText('a.txt'), n: row.n, sdk: (await Quil.app.info()).sdk };",
            )
            assertEquals("oi", r.getString("t"))
            assertEquals(42, r.getInt("n"))
            assertEquals(com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION, r.getString("sdk"))
        } finally {
            quil.cleanUp()
            kotlinx.coroutines.runBlocking { quil.container.repository.remove(app.id) }
        }
    }
}
