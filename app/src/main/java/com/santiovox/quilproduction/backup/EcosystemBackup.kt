package com.santiovox.quilproduction.backup

import com.santiovox.quilproduction.runtime.files
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import com.santiovox.quilproduction.data.freeBytes
import com.santiovox.quilproduction.runtime.AppKeys
import com.santiovox.quilproduction.runtime.BridgeMethods
import com.santiovox.quilproduction.runtime.ChunkedAead
import com.santiovox.quilproduction.runtime.SecretVault
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import com.santiovox.quilproduction.runtime.wipe

/**
 * `.quilbackup` — backup INTEGRAL do Quil Production (V5 §48–50).
 *
 * Conteúdo: tudo o que é persistente na pasta do app — `files/` (apps, dados, bancos dos apps, Linux nativo, projetos do
 * agente, modelos), `shared_prefs/` (todas as configurações: launchers, widgets, papéis, acessos, modos), `databases/`
 * (cópia consistente com a trava de escrita do SQLite) e as pastas do WebView (`app_webview*`: localStorage,
 * IndexedDB, OPFS das máquinas virtuais). Formato: ZIP em fluxo com `manifest.json` no fim (inventário com SHA-256 de
 * cada arquivo e a lista do que ficou de fora, com o motivo). Com senha: o ZIP inteiro vai cifrado em blocos AES-GCM
 * ([ChunkedAead], PBKDF2-HMAC-SHA256); só então os segredos (cofres presos ao Android Keystore) podem ir junto,
 * decifrados dentro do arquivo cifrado e recifrados com as chaves do aparelho de destino.
 *
 * Restaurar: o arquivo é conferido (hashes, nomes, espaço) numa pasta de preparo; o Quil reinicia e aplica ANTES de
 * abrir bancos ou o WebView ([applyPendingRestore]); o estado anterior fica guardado para desfazer ([scheduleUndo]).
 */
object EcosystemBackup {
    const val FORMAT = "quilbackup/1"
    private const val STAGING = "restore_staging"
    private const val ROLLBACK = "restore_rollback"
    private const val READY = "READY.json"
    private const val UNDO = "restore_undo"
    private val ROOTS = listOf("files", "shared_prefs", "databases")
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024 * 1024

    class Options(
        val includeLinuxPackages: Boolean = false,
        val includeSecrets: Boolean = false,
        val includeWebData: Boolean = true,
    )

    class Report(val files: Int, val bytes: Long, val omitted: List<Pair<String, String>>, val notes: List<String>) {
        fun toJson(): JSONObject = JSONObject().put("files", files).put("bytes", bytes)
            .put("omitted", JSONArray(omitted.map { JSONObject().put("path", it.first).put("reason", it.second) }))
            .put("notes", JSONArray(notes))
    }

    class Cancelled : Exception("cancelado")

    private fun dataDir(c: Context) = File(c.applicationInfo.dataDir)

    // ------------------------------------------------------------------ o que entra

    private fun webRoots(c: Context): List<String> = dataDir(c).listFiles()?.filter { it.isDirectory && it.name.startsWith("app_webview") }?.map { it.name }.orEmpty()

    /** null = entra; texto = motivo de ficar de fora. [rel] usa '/'. */
    private fun exclusion(rel: String, o: Options): String? {
        val parts = rel.split('/')
        val name = parts.last()
        if (rel.startsWith("files/termux/lixo")) return "lixeira do Linux nativo"
        if (parts[0] == "q") return "sockets e temporários do Linux nativo"
        if (rel.startsWith("files/jogos/instalacoes")) return "instalação de jogo pela metade (recomece no aparelho novo)"
        if (rel.startsWith("files/termux/comum")) return "motor do Quil que pode ser baixado de novo"
        if (parts.size >= 5 && parts[0] == "files" && parts[1] == "termux" && parts[2] == "apps") {
            when (parts[4]) {
                "usr" -> if (!o.includeLinuxPackages) return "pacotes do Linux nativo (recriáveis com pkg; marque \"incluir pacotes\")"
                // só a lista do que o app instalou: a raiz é refeita na primeira vez, com estes pacotes
                "linux" -> if (parts.getOrNull(5) == "raiz.nova" || (!o.includeLinuxPackages && rel.substringAfter("/linux/") != "raiz/etc/apk/world")) return "pacotes do Linux nativo (recriáveis com pkg; marque \"incluir pacotes\")"
                "cache", "proot-tmp" -> return "cache do Linux nativo"
                "casas" -> return "cópia de trabalho dos programas do Windows (o que eles gravaram vai com os dados do app)"
                "raiz" -> return "raiz falsa do proot (recriada sozinha)"
            }
        }
        if (name == "secrets.json" || name == "dbkeys.json" || rel == "files/agent/segredos.json" || rel == "files/steam/segredos.json") {
            return "cofre preso ao Android Keystore deste aparelho (" + (if (o.includeSecrets) "os valores vão em secrets/, cifrados pela senha" else "marque \"incluir segredos\" com senha") + ")"
        }
        // V5 §32/§53: tokens OAuth nunca saem do aparelho (nem com senha). As contas, provedores e autorizações por app vão
        // (shared_prefs/contas.xml): depois de restaurar, cada conta pede um novo login e os apps continuam autorizados.
        if (rel == "files/contas/segredos.json") return "tokens das contas conectadas (presos a este aparelho: reconecte cada conta depois de restaurar)"
        if (name == "netseal-recusado") return "marca deste aparelho"
        if (rel == "shared_prefs/modelos_medidos.xml") return "medidas de velocidade deste aparelho (refeitas no outro)"
        if (parts[0] == "databases" && name.startsWith("androidx.work.workdb")) return "fila do WorkManager do Android (tarefas pendentes não voltam sozinhas)"
        if (parts[0] == "databases" && (name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal"))) return null // vão com a cópia consistente
        if (parts.any { it in setOf("Cache", "Code Cache", "GPUCache", "ShaderCache", "GrShaderCache", "DawnCache", "DawnGraphiteCache", "blob_storage", "Crashpad") }) {
            return "cache do WebView (recriável)"
        }
        if (parts[0].startsWith("app_webview") && !o.includeWebData) return "dados do WebView (desmarcado)"
        return null
    }

    // ------------------------------------------------------------------ exportar

    /** Escreve o backup em [out] (não fecha). Lança [Cancelled] se [cancelled] virar true. */
    fun export(c: Context, out: OutputStream, password: CharArray?, o: Options, cancelled: () -> Boolean = { false }, progress: (Long) -> Unit = {}): Report {
        if (o.includeSecrets && password == null) throw IllegalArgumentException("Segredos só vão num backup com senha")
        if (password == null) return writeZip(c, out, o, cancelled, progress)
        // ZIP numa ponta do cano, cifragem na outra: nada inteiro na memória nem em arquivo temporário
        val pipeIn = PipedInputStream(1 shl 20)
        val pipeOut = PipedOutputStream(pipeIn)
        var report: Report? = null
        var error: Throwable? = null
        val writer = thread(name = "quilbackup-zip") {
            try { pipeOut.use { report = writeZip(c, it, o, cancelled, progress) } } catch (t: Throwable) { error = t; runCatching { pipeOut.close() } }
        }
        try {
            ChunkedAead.encrypt(pipeIn, NonClosing(out), password)
        } finally {
            runCatching { pipeIn.close() }
            writer.join()
        }
        error?.let { throw it }
        return report ?: throw IllegalStateException("backup sem relatório")
    }

    private class NonClosing(o: OutputStream) : FilterOutputStream(o) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    /**
     * `apply()` grava os SharedPreferences depois, numa fila do Android: um ajuste mudado segundos antes do backup ainda pode
     * não estar no XML (medido no BackupTest da 4.12.0: a conexão do agente salva com apply() ficou fora). Um commit() sem
     * mudanças grava a foto atual da memória na hora. Só alcança as preferências deste processo; as do `:selado` são do
     * próprio processo dele e já estão no disco quando ele grava com commit.
     */
    internal fun flushPreferences(c: Context) {
        val dir = File(dataDir(c), "shared_prefs")
        val onDisk = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".xml") }?.map { it.name.removeSuffix(".xml") }.orEmpty()
        // um arquivo criado AGORA com apply() ainda não aparece na pasta: por isso os nomes conhecidos também (SharedPrefsNamesTest
        // confere que a lista cobre todo getSharedPreferences do código)
        for (name in (onDisk + KNOWN_PREFERENCES).toSet()) runCatching {
            val prefs = c.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (name in onDisk || prefs.all.isNotEmpty()) prefs.edit().commit()
        }
    }

    /** Todos os nomes de SharedPreferences que o código do Quil usa. A lista `limpeza-web` viaja de propósito: os restos do navegador vão na mesma cópia, e o outro aparelho termina de apagar. */
    internal val KNOWN_PREFERENCES = listOf(
        "agent", "appwidgets", "boas_vindas", "contas", "diagnostics", "gecko-quedas", "isolation", "jogos-saves", "launcher", "limitations", "limpeza-web", "modelos_medidos", "papel_animado", "quil-controle",
        "quil-aparencia", "quil-debug", "quil-desempenho", "quil-home-view", "quil-interface", "quil-leitura", "quil-central", "quil-oficina", "quil-perfil", "quilpatch", "quil-servidores", "quil-widgets", "quil_avisos", "quil_perfis", "steam", "termux_interno", "tiles", "trusted_mode",
    )

    private val APP_DB = Regex("files/apps/([^/]+)/db")

    /** Bancos de um app: ele pode estar aberto e gravando, então vão de uma cópia que se sabe inteira. */
    private fun appDatabases(c: Context, dir: File, rel: String, notes: MutableList<String>, add: (String, InputStream) -> Unit) {
        val stage = File(c.cacheDir, "backup-bancos-${java.util.UUID.randomUUID()}"); val id = APP_DB.matchEntire(rel)!!.groupValues[1]
        try {
            if (kotlinx.coroutines.runBlocking { com.santiovox.quilproduction.data.LiveCopy.databases(c, id, dir, stage) }) notes += "o app $id gravava sem parar e foi fechado para a cópia dos bancos"
            stage.files().sortedBy { it.path }.forEach { add("$rel/${it.relativeTo(stage).invariantSeparatorsPath}", it.inputStream()) }
        } catch (e: Exception) {
            if (e is Cancelled) throw e
            notes += "bancos do app $id não copiados: ${e.message}"
        } finally { stage.wipe() }
    }

    private fun writeZip(c: Context, raw: OutputStream, o: Options, cancelled: () -> Boolean, progress: (Long) -> Unit): Report {
        flushPreferences(c)
        val zip = ZipOutputStream(raw)
        zip.setLevel(5)
        val inventory = JSONArray()
        val omitted = mutableListOf<Pair<String, String>>()
        val notes = mutableListOf<String>()
        var total = 0L
        val buf = ByteArray(256 * 1024)
        val base = dataDir(c)

        fun add(rel: String, input: InputStream) {
            if (cancelled()) throw Cancelled()
            val md = MessageDigest.getInstance("SHA-256")
            zip.putNextEntry(ZipEntry(rel))
            var size = 0L
            input.use {
                while (true) {
                    val n = it.read(buf); if (n < 0) break
                    md.update(buf, 0, n); zip.write(buf, 0, n); size += n; total += n
                    progress(total)
                }
            }
            zip.closeEntry()
            inventory.put(JSONObject().put("path", rel).put("bytes", size).put("sha256", md.digest().joinToString("") { "%02x".format(it) }))
        }

        // bancos do Quil: cópia consistente (o SQLite segura escritas enquanto copia o arquivo e o WAL)
        val dbDir = File(base, "databases")
        val snapshotted = mutableSetOf<String>()
        dbDir.listFiles()?.filter { it.isFile && !it.name.endsWith("-wal") && !it.name.endsWith("-shm") && !it.name.endsWith("-journal") && !it.name.startsWith("androidx.work.workdb") }?.forEach { f ->
            runCatching {
                val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE)
                try {
                    runCatching { db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() } }
                    db.execSQL("BEGIN IMMEDIATE")
                    try {
                        add("databases/${f.name}", f.inputStream())
                        File(f.path + "-wal").takeIf { it.isFile && it.length() > 0 }?.let { add("databases/${it.name}", it.inputStream()) }
                    } finally { db.execSQL("COMMIT") }
                } finally { db.close() }
                snapshotted += f.name
            }.onFailure { e -> if (e is Cancelled) throw e; notes += "banco ${f.name} copiado sem trava (${e.message})" }
        }

        // o resto, sem seguir links
        val roots = ROOTS + webRoots(c)
        for (root in roots) {
            val dir = File(base, root)
            if (!dir.isDirectory) continue
            val stack = ArrayDeque<File>().apply { add(dir) }
            while (stack.isNotEmpty()) {
                val d = stack.removeLast()
                val children = d.listFiles() ?: continue
                for (f in children.sortedBy { it.name }) {
                    val rel = f.relativeTo(base).path.replace('\\', '/')
                    if (Files.isSymbolicLink(f.toPath())) { omitted += rel to "link simbólico (não é seguido)"; continue }
                    if (root == "databases" && (f.name.removeSuffix("-wal") in snapshotted || f.name in snapshotted)) continue
                    if (root == "databases" && (f.name.endsWith("-shm") || f.name.endsWith("-journal"))) continue
                    val reason = exclusion(rel, o)
                    if (reason != null) {
                        // registra só a pasta, não cada arquivo dentro
                        if (omitted.none { rel.startsWith(it.first + "/") }) omitted += rel to reason
                        continue
                    }
                    if (f.isDirectory && APP_DB.matches(rel)) appDatabases(c, f, rel, notes, ::add)
                    else if (f.isDirectory) stack.add(f)
                    else if (Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        runCatching { add(rel, f.inputStream()) }.onFailure { e -> if (e is Cancelled) throw e; omitted += rel to "ilegível: ${e.message}" }
                    }
                }
            }
        }

        // segredos (só com senha): decifrados aqui, dentro do arquivo cifrado
        if (o.includeSecrets) {
            val vaults = mutableListOf<Triple<String, File, String>>() // escopo, arquivo, alias
            File(base, "files/apps").listFiles()?.filter { it.isDirectory }?.forEach { app ->
                File(app, "secrets.json").takeIf { it.isFile }?.let { vaults += Triple("app-${app.name}", it, AppKeys.secretsAlias(app.name)) }
                File(app, "dbkeys.json").takeIf { it.isFile }?.let { vaults += Triple("db-${app.name}", it, "${AppKeys.prefix(app.name)}dbkeys") }
            }
            File(base, "files/agent/segredos.json").takeIf { it.isFile }?.let { vaults += Triple("agent", it, "quil.agent.secrets") }
            File(base, "files/steam/segredos.json").takeIf { it.isFile }?.let { vaults += Triple("steam", it, "quil.steam.secrets") }
            for ((scope, file, alias) in vaults) {
                val exported = try { SecretVault(file, alias).exportForBackup() } catch (e: Exception) {
                    omitted += "secrets/$scope" to "cofre ilegível: ${e.message}"; continue
                }
                val (values, skipped) = exported
                skipped.forEach { omitted += "secrets/$scope/$it" to "exige autenticação (digital/PIN): não exportado" }
                add("secrets/$scope.json", values.toString().byteInputStream())
            }
        }

        omitted += "Android" to "permissões do Android, acessos especiais (acessibilidade, administrador, notificações...), papel de tela inicial e o app padrão: o Android não deixa exportar; o Quil pede de novo"
        omitted += "contas" to "contas conectadas (OAuth) precisam ser reconectadas no aparelho novo"
        if (!o.includeSecrets) notes += "segredos dos apps e chaves de bancos cifrados NÃO foram incluídos: bancos cifrados (SQLCipher) não abrirão no aparelho novo"
        notes += "copie com os apps do Quil fechados: dados que um app estava gravando no momento podem ficar incompletos"

        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("created", System.currentTimeMillis())
            .put("quil", JSONObject().put("sdk", BridgeMethods.SDK_VERSION).put("package", c.packageName))
            .put("device", JSONObject().put("sdk", Build.VERSION.SDK_INT).put("abi", JSONArray(Build.SUPPORTED_ABIS.toList())))
            .put("options", JSONObject().put("includeLinuxPackages", o.includeLinuxPackages).put("includeSecrets", o.includeSecrets).put("includeWebData", o.includeWebData))
            .put("inventory", inventory)
            .put("omitted", JSONArray(omitted.map { JSONObject().put("path", it.first).put("reason", it.second) }))
            .put("notes", JSONArray(notes))
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(manifest.toString().toByteArray())
        zip.closeEntry()
        zip.finish()
        zip.flush()
        return Report(inventory.length(), total, omitted, notes)
    }

    // ------------------------------------------------------------------ restaurar

    /**
     * Confere e prepara a restauração (nada do estado atual muda). Devolve o resumo do manifesto. Erros: senha errada ou
     * arquivo alterado (`bad_password_or_corrupted`), formato desconhecido, nome perigoso, hash diferente, espaço.
     */
    fun stageRestore(c: Context, input: InputStream, password: CharArray?, cancelled: () -> Boolean = { false }): JSONObject {
        val base = dataDir(c)
        val staging = File(base, STAGING)
        staging.wipe(); staging.mkdirs()
        try {
            val head = java.io.BufferedInputStream(input, 1 shl 16)
            head.mark(8)
            val magic = ByteArray(4).also { head.read(it) }
            head.reset()
            val encrypted = ChunkedAead.isEncrypted(magic)
            if (encrypted && password == null) throw BackupException("password_required", "Este backup tem senha")
            val zipSource: InputStream
            var decryptError: Throwable? = null
            var decryptor: Thread? = null
            if (encrypted) {
                val pi = PipedInputStream(1 shl 20); val po = PipedOutputStream(pi)
                decryptor = thread(name = "quilbackup-decrypt") {
                    try { po.use { ChunkedAead.decrypt(head, it, password!!) } } catch (t: Throwable) { decryptError = t; runCatching { po.close() } }
                }
                zipSource = pi
            } else zipSource = head
            val computed = HashMap<String, Pair<Long, String>>()
            var manifest: JSONObject? = null
            var total = 0L
            val free = staging.freeBytes
            val buf = ByteArray(256 * 1024)
            try {
                ZipInputStream(zipSource).use { zin ->
                    while (true) {
                        val e = zin.nextEntry ?: break
                        if (cancelled()) throw Cancelled()
                        val name = e.name
                        if (name == "manifest.json") { manifest = JSONObject(zin.readBytes().toString(Charsets.UTF_8)); continue }
                        checkName(name)
                        val target = File(staging, name)
                        if (e.isDirectory) { target.mkdirs(); continue }
                        target.parentFile?.mkdirs()
                        val md = MessageDigest.getInstance("SHA-256")
                        var size = 0L
                        target.outputStream().use { out ->
                            while (true) {
                                val n = zin.read(buf); if (n < 0) break
                                size += n; total += n
                                if (total > MAX_TOTAL_BYTES || total > free - 200L * 1024 * 1024) throw BackupException("no_space", "Sem espaço para restaurar (precisa de mais que ${total / (1 shl 20)} MB)")
                                md.update(buf, 0, n); out.write(buf, 0, n)
                            }
                        }
                        computed[name] = size to md.digest().joinToString("") { "%02x".format(it) }
                    }
                }
            } catch (e: Exception) {
                decryptor?.join()
                if (decryptError != null) throw BackupException("bad_password_or_corrupted", "Senha incorreta ou arquivo alterado")
                throw e
            }
            decryptor?.join()
            if (decryptError != null) throw BackupException("bad_password_or_corrupted", "Senha incorreta ou arquivo alterado")
            val m = manifest ?: throw BackupException("corrupted", "Backup sem manifest.json (incompleto?)")
            if (m.optString("format") != FORMAT) throw BackupException("unsupported", "Formato desconhecido: ${m.optString("format")}")
            if (m.optJSONObject("quil")?.optString("package").let { it != null && it != c.packageName && it.removeSuffix(".debug") != c.packageName.removeSuffix(".debug") }) {
                throw BackupException("unsupported", "Backup de outro app")
            }
            val inv = m.getJSONArray("inventory")
            val listed = HashSet<String>()
            for (i in 0 until inv.length()) {
                val it = inv.getJSONObject(i)
                val path = it.getString("path"); listed += path
                val got = computed[path] ?: throw BackupException("corrupted", "Falta no arquivo: $path")
                if (got.first != it.getLong("bytes") || got.second != it.getString("sha256")) throw BackupException("corrupted", "Arquivo alterado: $path")
            }
            (computed.keys - listed).firstOrNull()?.let { throw BackupException("corrupted", "Arquivo fora do inventário: $it") }
            // segredos: recifrados AGORA com as chaves deste aparelho, nos cofres preparados; o texto some
            File(staging, "secrets").listFiles()?.forEach { f ->
                val scope = f.name.removeSuffix(".json")
                val values = JSONObject(f.readText())
                val vault = when {
                    scope.startsWith("app-") -> scope.removePrefix("app-").let { id -> SecretVault(File(staging, "files/apps/$id/secrets.json").apply { parentFile?.mkdirs() }, AppKeys.secretsAlias(id)) }
                    scope.startsWith("db-") -> scope.removePrefix("db-").let { id -> SecretVault(File(staging, "files/apps/$id/dbkeys.json").apply { parentFile?.mkdirs() }, "${AppKeys.prefix(id)}dbkeys") }
                    scope == "agent" -> SecretVault(File(staging, "files/agent/segredos.json").apply { parentFile?.mkdirs() }, "quil.agent.secrets")
                    scope == "steam" -> SecretVault(File(staging, "files/steam/segredos.json").apply { parentFile?.mkdirs() }, "quil.steam.secrets")
                    else -> null
                }
                vault?.importFromBackup(values)
                f.delete()
            }
            File(staging, "secrets").delete()
            // V5 §50: automações restauradas NÃO voltam ativas — ficam pausadas até o usuário reativar em Ajustes
            val schedules = File(staging, "files/$SCHEDULES")
            val paused = schedules.isFile && schedules.renameTo(File(staging, "files/$SCHEDULES_PAUSED"))
            // Nexus: escolhas e histórico voltam; aceitação de rede e opt-in do catálogo externo, não (o usuário revê)
            val nexus = com.santiovox.quilproduction.nexus.NexusRestore.sanitize(File(staging, "files/nexus/state.json"))
            val summary = JSONObject().put("created", m.optLong("created")).put("sdk", m.optJSONObject("quil")?.optString("sdk"))
                .put("files", inv.length()).put("bytes", computed.values.sumOf { it.first }).put("omitted", m.optJSONArray("omitted")).put("notes", m.optJSONArray("notes"))
                .put("schedulesPaused", paused)
                .put("nexusNetworkReset", nexus.networkReset).put("nexusCatalogReset", nexus.catalogReset).put("nexusStateDropped", nexus.dropped)
            File(staging, READY).writeText(summary.toString())
            return summary
        } catch (t: Throwable) {
            staging.wipe()
            throw t
        }
    }

    private fun checkName(name: String) {
        if (name.startsWith("/") || name.contains('\\') || name.split('/').any { it == ".." || it == "." } || name.contains('\u0000')) {
            throw BackupException("corrupted", "Nome perigoso no arquivo: ${name.take(120)}")
        }
        val root = name.substringBefore('/')
        if (root !in ROOTS && !root.startsWith("app_webview") && root != "secrets") throw BackupException("corrupted", "Pasta não esperada: $root")
    }

    private const val SCHEDULES = "schedules.json"
    private const val SCHEDULES_PAUSED = "schedules-restaurados-pausados.json"

    /** Agendamentos restaurados esperando o usuário (não disparam). */
    fun pausedSchedules(c: Context): Int = File(c.filesDir, SCHEDULES_PAUSED).takeIf { it.isFile }
        ?.let { runCatching { JSONObject(it.readText()).length() }.getOrDefault(0) } ?: 0

    /** O usuário reativou: junta aos atuais e arma os alarmes. */
    fun resumeSchedules(c: Context) {
        val f = File(c.filesDir, SCHEDULES_PAUSED)
        if (!f.isFile) return
        val restored = JSONObject(f.readText())
        val current = com.santiovox.quilproduction.runtime.Scheduler.load(c)
        for (k in restored.keys()) if (!current.has(k)) current.put(k, restored.get(k))
        File(c.filesDir, SCHEDULES).writeText(current.toString())
        f.delete()
        com.santiovox.quilproduction.runtime.Scheduler.rearmAll(c)
    }

    fun discardSchedules(c: Context) { File(c.filesDir, SCHEDULES_PAUSED).delete() }

    fun pendingRestore(c: Context): JSONObject? = File(dataDir(c), "$STAGING/$READY").takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    fun cancelPending(c: Context) { File(dataDir(c), STAGING).wipe() }

    /** Existe estado anterior guardado (para desfazer a última restauração)? */
    fun hasRollback(c: Context) = File(dataDir(c), ROLLBACK).isDirectory

    /** Desfaz a última restauração no próximo início. */
    fun scheduleUndo(c: Context) { if (hasRollback(c)) File(dataDir(c), UNDO).writeText("1") }

    fun discardRollback(c: Context) { File(dataDir(c), ROLLBACK).wipe() }

    /**
     * Chamado no início do processo principal, antes de bancos e WebView. Troca as pastas de lugar (renomear é
     * instantâneo); se algo falhar no meio, devolve o que já tinha trocado. Devolve true se aplicou algo.
     */
    fun applyPendingRestore(c: Context): Boolean {
        val base = dataDir(c)
        val undo = File(base, UNDO)
        if (undo.isFile) {
            undo.delete()
            val rb = File(base, ROLLBACK)
            if (rb.isDirectory) { swapIn(base, rb, File(base, "$ROLLBACK.undo")); File(base, "$ROLLBACK.undo").wipe(); return true }
        }
        val staging = File(base, STAGING)
        if (!File(staging, READY).isFile) return false
        File(staging, READY).delete()
        val rollback = File(base, ROLLBACK)
        rollback.wipe()
        swapIn(base, staging, rollback)
        staging.wipe()
        return true
    }

    /** Para cada pasta raiz em [from]: a atual vai para [keep], a nova entra. Desfaz tudo se uma troca falhar. */
    private fun swapIn(base: File, from: File, keep: File) {
        keep.mkdirs()
        val done = mutableListOf<String>()
        val roots = from.listFiles()?.filter { it.isDirectory }?.map { it.name }.orEmpty()
        try {
            for (r in roots) {
                val current = File(base, r)
                if (current.exists() && !current.renameTo(File(keep, r))) throw IllegalStateException("não moveu $r")
                if (!File(from, r).renameTo(current)) {
                    File(keep, r).renameTo(current)
                    throw IllegalStateException("não colocou $r")
                }
                done += r
            }
        } catch (e: Exception) {
            for (r in done.reversed()) { File(base, r).renameTo(File(from, r)); File(keep, r).renameTo(File(base, r)) }
            throw e
        }
    }

    /** Encerra todos os processos do Quil e o abre de novo: a restauração marcada é aplicada antes de qualquer banco abrir. */
    fun restartQuil(c: Context) = com.santiovox.quilproduction.RestartActivity.restart(c)
}

class BackupException(val code: String, message: String) : Exception(message)
