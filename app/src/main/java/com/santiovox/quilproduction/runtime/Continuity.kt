package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.AtomicFile
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallRequest
import com.santiovox.quilproduction.data.freeBytes
import com.santiovox.quilproduction.data.withName
import com.santiovox.quilproduction.importer.BundleExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Continuidade (Horizon): levar um app EM USO para outro aparelho. O pacote `.quilcont` tem o app, a pasta privada, os bancos, o que o navegador
 * guarda para ele ([WebData]: localStorage, IndexedDB, arquivos, caches e cookies) e as sessões que o app guardou com `Quil.session`, uma por
 * pessoa. Não leva permissões, segredos nem perfis.
 *
 * Cada envio e cada recebimento deixa uma marca do conteúdo (`revision`) numa lista. Quem recebe compara as listas e sabe se o pacote é a
 * continuação do que já tem, se é mais antigo, ou se os dois lados mudaram. Nesse caso as DUAS versões ficam: nada é juntado às cegas.
 */
object Continuity {
    const val EXTENSION = "quilcont"
    const val MANIFEST = "continuidade.json"
    /** A 4.12 gravava "quilcont/1": sem a pasta `web` e com uma sessão só, que levava uma cópia do localStorage. Continua sendo aceito. */
    const val FORMAT = "quilcont/2"
    private const val FORMAT_1 = "quilcont/1"
    const val MAX_SESSION = 2_000_000
    private const val MAX_FILES = 250_000
    private const val HISTORY = 60
    private const val MARGIN = 32L * 1024 * 1024

    /** Permissão do app -> recurso do aparelho (mesmos nomes de `requires.features`). */
    private val NEEDS = mapOf("camera" to "camera", "microphone" to "microphone", "nfc" to "nfc", "bluetooth" to "bluetoothLe", "usb" to "usbHost", "location" to "gps", "midi" to "midi")
    val NAMES = mapOf("camera" to "câmera", "microphone" to "microfone", "nfc" to "NFC", "bluetoothLe" to "Bluetooth", "usbHost" to "entrada USB", "gps" to "GPS", "midi" to "MIDI", "touch" to "tela de toque", "vulkan" to "Vulkan")

    enum class Relation { NEW, SAME, FORWARD, BEHIND, CONFLICT }

    // ------------------------------------------------------------------ registro de cada app

    private fun file(c: Context, appId: String) = File(c.filesDir, "continuidade/$appId.json")

    /** Um registro ilegível é posto de lado (`.ruim`), nunca sobrescrito: antes, ele virava "vazio" e a próxima gravação apagava a sessão. */
    @Synchronized fun record(c: Context, appId: String): JSONObject {
        val f = file(c, appId)
        val text = try { AtomicFile(f).readFully().toString(Charsets.UTF_8) } catch (_: java.io.FileNotFoundException) { return JSONObject() }
        return try { JSONObject(text) } catch (_: org.json.JSONException) { f.renameTo(File(f.path + ".ruim")); JSONObject() }
    }

    /** Grava inteiro e no disco antes de trocar: uma queda deixa o registro anterior ou o novo, nunca metade. */
    @Synchronized private fun edit(c: Context, appId: String, change: (JSONObject) -> Unit) {
        val o = record(c, appId).also(change)
        val f = file(c, appId); f.parentFile!!.mkdirs()
        val a = AtomicFile(f); val out = a.startWrite()
        try { out.write(o.toString().toByteArray()); a.finishWrite(out) } catch (e: java.io.IOException) { a.failWrite(out); throw BridgeException("io_error", "Não foi possível guardar a sessão: ${e.message?.take(120)}") }
    }

    fun forget(c: Context, appId: String) { AtomicFile(file(c, appId)).delete(); File(file(c, appId).path + ".ruim").delete(); WebData.forget(c, appId) }
    private fun history(o: JSONObject) = o.optJSONArray("history")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    // ------------------------------------------------------------------ marca do conteúdo

    class Item(val root: String, val path: String, val file: File, val sha: String)

    private fun items(repo: com.santiovox.quilproduction.data.AppRepository, appId: String): List<Item> {
        val out = ArrayList<Item>()
        for ((name, root) in listOf("app" to repo.wwwDir(appId), "data" to repo.dataDir(appId), "db" to repo.dbDir(appId))) {
            if (!root.isDirectory) continue
            val base = root.toPath()
            Files.walk(base).use { s ->
                s.forEach { p ->
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return@forEach
                    val rel = base.relativize(p).toString().replace(File.separatorChar, '/')
                    if (name == "data" && rel.startsWith("${Forge.PINS}/.novo-")) return@forEach
                    out += Item(name, rel, p.toFile(), sha(p.toFile()))
                    if (out.size > MAX_FILES) throw BridgeException("too_large", "O app tem arquivos demais para um pacote de continuidade")
                }
            }
        }
        return out.sortedWith(compareBy({ it.root }, { it.path }))
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(256 * 1024)
        f.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun revision(files: List<Triple<String, String, String>>, session: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((root, path, sha) in files.sortedWith(compareBy({ it.first }, { it.second }))) md.update("$root\u0000$path\u0000$sha\u0000".toByteArray())
        md.update(session.toByteArray())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** O que o app guardou de sessão, em ordem fixa: a de quando ninguém entrou e a de cada pessoa. Sem as horas, que mudam sem o trabalho mudar. */
    private fun sessions(o: JSONObject): String {
        val people = o.optJSONObject("people")
        return JSONArray().put(o.optJSONObject("session")?.opt("state") ?: JSONObject.NULL)
            .also { a -> people?.keys()?.asSequence()?.sorted()?.forEach { id -> people.getJSONObject(id).opt("state")?.let { s -> a.put(id).put(s) } } }.toString()
    }

    private fun marks(items: List<Item>) = items.map { Triple(it.root, it.path, it.sha) }
    private fun revision(files: List<Triple<String, String, String>>, web: String, o: JSONObject) = revision(files, "2\u0000$web\u0000${sessions(o)}")
    /** A marca como a 4.12 calculava: um projeto que saiu de lá ainda é reconhecido. */
    private fun oldRevision(files: List<Triple<String, String, String>>, o: JSONObject) = revision(files, o.optJSONObject("session")?.opt("state")?.toString().orEmpty())

    /** Quem é o quê. [localRevision] é o conteúdo de agora; as listas têm as marcas por onde cada lado já passou. */
    fun relate(localRevision: String, localHistory: List<String>, incoming: String, incomingHistory: List<String>): Relation = when {
        incoming == localRevision -> Relation.SAME
        localRevision in incomingHistory -> Relation.FORWARD
        incoming in localHistory -> Relation.BEHIND
        else -> Relation.CONFLICT
    }

    // ------------------------------------------------------------------ este aparelho

    fun device(c: Context): JSONObject {
        val pm = c.packageManager; val conf = c.resources.configuration; val dm = c.resources.displayMetrics
        val features = listOfNotNull(
            "camera".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }, "microphone".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) }, "nfc".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_NFC) },
            "bluetoothLe".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) }, "usbHost".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST) }, "gps".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS) },
            "midi".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_MIDI) }, "touch".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) }, "vulkan".takeIf { pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION) },
        )
        val form = when {
            conf.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION -> "tv"
            conf.smallestScreenWidthDp >= 600 -> "tablet"
            else -> "phone"
        }
        val tier = DeviceTier.current(c)
        return JSONObject().put("name", listOf(Build.MANUFACTURER.replaceFirstChar { it.uppercase() }, Build.MODEL).joinToString(" ").take(60)).put("form", form).put("tier", tier.getString("tier")).put("choices", tier.getJSONObject("choices"))
            .put("screen", JSONObject().put("width", (dm.widthPixels / dm.density).toInt()).put("height", (dm.heightPixels / dm.density).toInt()).put("density", dm.density.toDouble())).put("features", JSONArray(features)).put("android", Build.VERSION.SDK_INT)
    }

    private fun features(d: JSONObject) = d.optJSONArray("features")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().toSet()

    /** O que o app pode usar, havia na origem e não existe aqui. */
    fun missing(permissions: Collection<String>, from: JSONObject, here: JSONObject): List<String> {
        val used = permissions.mapNotNull { NEEDS[it] } + "touch"
        return used.distinct().filter { it in features(from) && it !in features(here) }
    }

    // ------------------------------------------------------------------ enviar

    /** [left]: o que o navegador não deixou copiar (onde, por quê). [warning]: a última vez que o app tentou guardar a sessão, falhou. */
    class Packed(val file: File, val files: Int, val bytes: Long, val revision: String, val hasSession: Boolean, val left: List<Pair<String, String>>, val warning: String?)

    /** Fecha o app em todo lugar (tela, tela no processo selado, segundo plano) e espera a página soltar os bancos: um banco aberto sairia pela metade. */
    suspend fun quiesce(c: Context, appId: String) {
        withContext(Dispatchers.Main) {
            c.container.keeper.releaseApp(appId)
            c.getSystemService(android.app.ActivityManager::class.java).appTasks.filter { runCatching { it.taskInfo?.baseIntent?.data?.toString() }.getOrNull() == "quil://app/$appId" }.forEach { it.finishAndRemoveTask() }
        }
        // o Android pode levar 10 s para destruir a tela de um app que não responde: com 8 s o envio falhava sem motivo
        val end = android.os.SystemClock.elapsedRealtime() + 15_000
        while (com.santiovox.quilproduction.RunnerActivity.isLive(appId) && android.os.SystemClock.elapsedRealtime() < end) kotlinx.coroutines.delay(50)
        if (com.santiovox.quilproduction.RunnerActivity.isLive(appId)) throw BridgeException("busy", "O app ainda está fechando. Tente de novo.")
        kotlinx.coroutines.delay(if (Isolation.strict(c, appId)) 1_000 else 150) // o processo selado não avisa quando terminou
    }

    /** Monta o pacote. Chame [quiesce] antes. */
    suspend fun pack(c: Context, app: AppEntity): Packed = withContext(Dispatchers.IO) {
        settle(c, app.id)
        val repo = c.container.repository
        val dir = File(c.cacheDir, "continuidade").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 60 * 60_000L }?.forEach { it.wipe() }
        val web = File(dir, "web-${UUID.randomUUID()}")
        val out = File(dir, "${UUID.randomUUID()}.$EXTENSION")
        try {
            val copy = WebData.export(c, app.id, web)
            val own = items(repo, app.id)
            val total = own.sumOf { it.file.length() } + web.files().sumOf { it.length() }
            if (dir.freeBytes < total + MARGIN) throw BridgeException("no_space", "Faltam ${(total + MARGIN - dir.freeBytes) / 1_048_576 + 1} MB livres para montar o pacote")
            val list = own + if (copy.sum.isEmpty() && copy.skipped.isEmpty() && copy.count.optInt("cookies") == 0) emptyList() else web.files().map { Item("web", it.relativeTo(web).invariantSeparatorsPath, it, sha(it)) }.sortedBy { it.path }.toList()
            if (list.size > MAX_FILES) throw BridgeException("too_large", "O app tem arquivos demais para um pacote de continuidade")
            val rec = record(c, app.id)
            val session = rec.optJSONObject("session")
            val rev = revision(marks(own), copy.sum, rec)
            val before = history(rec)
            val head = JSONObject().put("format", FORMAT).put("project", rec.optString("project").ifEmpty { UUID.randomUUID().toString() }).put("revision", rev).put("history", JSONArray((before - rev).takeLast(HISTORY)))
                .put("app", JSONObject().put("name", app.name).put("version", app.version).put("manifestId", app.manifestId)).put("from", device(c)).put("at", System.currentTimeMillis())
                .put("session", session ?: JSONObject.NULL).put("people", rec.optJSONObject("people") ?: JSONObject()).put("web", copy.sum)
                .put("files", JSONArray(list.mapIndexed { i, f -> JSONObject().put("zip", "f/$i").put("root", f.root).put("path", f.path).put("size", f.file.length()).put("sha", f.sha) }))
            ZipOutputStream(out.outputStream().buffered()).use { z ->
                z.putNextEntry(ZipEntry(MANIFEST)); z.write(head.toString().toByteArray()); z.closeEntry()
                val buf = ByteArray(256 * 1024)
                list.forEachIndexed { i, f ->
                    z.putNextEntry(ZipEntry("f/$i"))
                    val md = MessageDigest.getInstance("SHA-256")
                    f.file.inputStream().use { s -> while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n); z.write(buf, 0, n) } }
                    // um arquivo que mudou entre a conferência e a cópia faria o outro lado recusar tudo: melhor avisar aqui
                    if (md.digest().joinToString("") { "%02x".format(it) } != f.sha) throw BridgeException("busy", "Um arquivo do app mudou durante a cópia (${f.path.take(60)}). Tente de novo.")
                    z.closeEntry()
                }
            }
            // a marca fica guardada: quando este projeto voltar de lá, o Quil sabe que saiu daqui
            edit(c, app.id) { it.put("project", head.getString("project")).put("history", JSONArray((before - rev + rev).takeLast(HISTORY))) }
            val people = rec.optJSONObject("people")
            Packed(out, list.size, total, rev, session != null || people?.keys()?.asSequence()?.any { people.getJSONObject(it).has("state") } == true, copy.skipped, rec.optJSONObject("problem")?.optString("message")?.takeIf { it.isNotEmpty() })
        } catch (e: Throwable) { out.delete(); throw e } finally { web.wipe() }
    }

    // ------------------------------------------------------------------ receber

    /** O que veio num `.quilcont`, já conferido e fora do pacote. [rest] tem `data/`, `db/` e `web/`. */
    class Incoming(val head: JSONObject, val rest: File, val relation: Relation, val local: AppEntity?, val missing: List<String>, val here: JSONObject) {
        val from: JSONObject get() = head.getJSONObject("from")
        val fromName: String get() = from.optString("name").filterNot { it.isISOControl() }.take(60).ifEmpty { "outro aparelho" }
        val at: Long get() = head.optLong("at")
        val hasSession get() = head.optJSONObject("session") != null || people.isNotEmpty()
        /** Quem tinha entrado no app lá. */
        val people: List<String> get() = head.optJSONObject("people")?.let { p -> p.keys().asSequence().map { p.getJSONObject(it).optString("name").filterNot { ch -> ch.isISOControl() }.take(40) }.filter { it.isNotEmpty() }.toList() }.orEmpty()
        /** O que o navegador de lá não deixou copiar. */
        val left: List<Pair<String, String>> by lazy { WebData.skipped(File(rest, "web")) }
        val weaker get() = LEVELS.indexOf(here.optString("tier")) < LEVELS.indexOf(from.optString("tier"))
    }
    private val LEVELS = listOf("basic", "medium", "high")

    fun isPackage(zip: File): Boolean = runCatching { ZipFile(zip).use { z -> z.entries().asSequence().firstOrNull()?.name == MANIFEST } }.getOrDefault(false)

    /** Confere tudo (nomes, tamanhos, SHA-256) e separa o app ([www]) dos dados ([rest]). Um arquivo faltando ou alterado recusa o pacote inteiro. */
    fun unpack(zip: File, www: File, rest: File): JSONObject = ZipFile(zip).use { z ->
        fun bad(why: String): Nothing = throw BridgeException("bad_package", "Pacote de continuidade inválido: $why")
        val entry = z.getEntry(MANIFEST) ?: bad("falta a descrição")
        if (entry.size > 64L * 1024 * 1024) bad("descrição grande demais")
        val head = runCatching { JSONObject(z.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)) }.getOrNull() ?: bad("descrição ilegível")
        val old = head.optString("format") == FORMAT_1
        if (!old && head.optString("format") != FORMAT) bad("formato ${head.optString("format").take(20)}; atualize o Quil")
        if (!Regex("[0-9a-f-]{36}").matches(head.optString("project")) || head.optJSONObject("from") == null) bad("descrição incompleta")
        val session = head.optJSONObject("session")
        if (session != null && session.toString().length > MAX_SESSION * 2) bad("sessão grande demais")
        head.optJSONObject("people")?.let { p ->
            if (p.length() > MAX_PEOPLE) bad("pessoas demais")
            for (id in p.keys()) { val o = p.optJSONObject(id) ?: bad("pessoa ilegível"); if (!PERSON.matches(id) || o.toString().length > MAX_SESSION * 2) bad("sessão de uma pessoa") }
        }
        val files = head.optJSONArray("files") ?: bad("sem lista de arquivos")
        if (files.length() > MAX_FILES) bad("arquivos demais")
        val total = (0 until files.length()).sumOf { files.getJSONObject(it).optLong("size", -1).also { n -> if (n < 0) bad("tamanho de arquivo") } }
        rest.mkdirs(); www.mkdirs()
        if (rest.freeBytes < total + MARGIN) throw BridgeException("no_space", "Faltam ${(total + MARGIN - rest.freeBytes) / 1_048_576 + 1} MB livres para receber")
        val marks = ArrayList<Triple<String, String, String>>()
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i)
            val root = f.optString("root"); val path = f.optString("path")
            val base = when (root) { "app" -> www; "data" -> File(rest, "data"); "db" -> File(rest, "db"); "web" -> if (old || !WebData.validPath(path)) bad("dados do navegador") else File(rest, "web"); else -> bad("pasta $root") }
            if (path.isEmpty() || path.length > 1000 || path.startsWith("/") || '\u0000' in path || path.split('/').any { it == ".." || it == "." || it.isEmpty() }) bad("nome de arquivo")
            if (root == "app") BundleExtractor.safeName(path)
            val out = File(base, path)
            if (!out.canonicalPath.startsWith(base.canonicalPath + File.separator)) bad("nome de arquivo")
            val e = z.getEntry(f.optString("zip")) ?: bad("falta $path")
            out.parentFile!!.mkdirs()
            val md = MessageDigest.getInstance("SHA-256"); var n = 0L; val size = f.getLong("size"); val buf = ByteArray(256 * 1024)
            z.getInputStream(e).use { input -> out.outputStream().use { o -> while (true) { val r = input.read(buf); if (r < 0) break; n += r; if (n > size) bad("$path maior que o declarado"); md.update(buf, 0, r); o.write(buf, 0, r) } } }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (n != size || sha != f.optString("sha")) bad("$path chegou alterado")
            if (root != "web") marks += Triple(root, path, sha)
        }
        val web = WebData.sum(File(rest, "web"))
        if ((if (old) oldRevision(marks, head) else revision(marks, web, head)) != head.optString("revision")) bad("a marca do conteúdo não confere")
        head
    }

    private fun installed(c: Context, project: String): List<String> = File(c.filesDir, "continuidade").listFiles()?.filter { it.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") }?.filter { record(c, it).optString("project") == project }.orEmpty()

    /** Compara com as cópias do mesmo projeto que já estão aqui e escolhe a mais próxima. */
    suspend fun incoming(c: Context, head: JSONObject, rest: File, declared: Collection<String>): Incoming = withContext(Dispatchers.IO) {
        val repo = c.container.repository
        val best = installed(c, head.getString("project")).mapNotNull { repo.get(it) }.map { app ->
            settle(c, app.id)
            val rec = record(c, app.id); val files = marks(items(repo, app.id)); val before = history(rec); val theirs = history(head); val rev = head.getString("revision")
            var r = if (head.optString("format") == FORMAT) relate(revision(files, WebData.sumOf(c, app.id), rec), before, rev, theirs) else Relation.CONFLICT
            if (r == Relation.CONFLICT) r = relate(oldRevision(files, rec), before, rev, theirs)
            app to r
        }.minByOrNull { listOf(Relation.SAME, Relation.FORWARD, Relation.BEHIND, Relation.CONFLICT).indexOf(it.second) }
        val here = device(c)
        Incoming(head, rest, best?.second ?: Relation.NEW, best?.first, missing(declared, head.getJSONObject("from"), here), here)
    }

    /** Atualizar por cima de um trabalho que o pacote NÃO contém só é permitido se a versão daqui couber inteira em Versões. */
    fun replaceable(c: Context, app: AppEntity, inc: Incoming): Boolean {
        if (inc.relation == Relation.FORWARD || inc.relation == Relation.SAME) return true
        val repo = c.container.repository
        val data = listOf(repo.dataDir(app.id), repo.dbDir(app.id)).sumOf { d -> if (d.isDirectory) d.files().sumOf { it.length() } else 0L }
        return data <= com.santiovox.quilproduction.data.VersionStore.MAX_DATA_BYTES && repo.dataDir(app.id).parentFile!!.freeBytes > data + 256L * 1024 * 1024
    }

    /**
     * A chegada: uma pasta ao lado de `data` e `db`, trocada junto com elas pelo mesmo diário ([SafeRestore]). Tem o registro novo e os dados do
     * navegador. Uma queda em qualquer ponto deixa tudo de antes ou tudo de depois; [settle] leva cada parte ao seu lugar.
     */
    fun arrivalDir(repo: com.santiovox.quilproduction.data.AppRepository, appId: String) = File(repo.appDir(appId), "chegada")
    private const val RECORD = "registro.json"

    /** Prepara em [dir] uma chegada: [change] diz o que muda no registro; [web] é consumida (null: os dados do navegador ficam como estão). */
    fun prepareArrival(dir: File, change: JSONObject, web: File?, merge: Boolean = false) {
        dir.wipe(); dir.mkdirs()
        if (web != null) { SafeRestore.move(web, File(dir, "web")); if (merge) File(dir, "junta").writeText("") }
        File(dir, RECORD).writeText(change.toString())
    }

    /** Termina o que uma chegada, uma volta de versão ou uma queda deixou pendente. Chame antes de abrir ou copiar o app, com ele fechado. */
    suspend fun settle(c: Context, appId: String) = withContext(Dispatchers.IO) {
        val repo = c.container.repository
        SafeRestore.recover(repo.dataDir(appId)); SafeRestore.recover(repo.dbDir(appId))
        val dir = arrivalDir(repo, appId)
        if (File(dir, RECORD).isFile) {
            val change = JSONObject(File(dir, RECORD).readText())
            edit(c, appId) { o -> for (k in change.keys()) if (change.isNull(k)) o.remove(k) else o.put(k, change.get(k)) }
            File(dir, "web").takeIf { it.isDirectory }?.let { WebData.queue(c, appId, it, File(dir, "junta").exists()) }
            dir.wipe()
        }
        if (WebData.pending(c, appId)) WebData.settle(c, appId)
    }

    /** Há algo a terminar antes de o app abrir? Barato: só olha se os arquivos existem. */
    fun unsettled(c: Context, appId: String): Boolean = c.container.repository.let { r ->
        // o diário conta: morto logo depois dele, a chegada ainda está ao lado do lugar dela e o app abriria sem os dados do navegador
        arrivalDir(r, appId).exists() || WebData.pending(c, appId) || SafeRestore.interrupted(r.dataDir(appId)) || SafeRestore.interrupted(r.dbDir(appId))
    }

    /** As sessões acompanham as versões guardadas (ver VersionStore). */
    fun sessionsOf(c: Context, appId: String): JSONObject = record(c, appId).let { r -> JSONObject().put("session", r.optJSONObject("session") ?: JSONObject.NULL).put("people", r.optJSONObject("people") ?: JSONObject.NULL) }

    /** Depois de instalar (sem nenhuma permissão nova): põe os dados no lugar e deixa a sessão esperando o app abrir. */
    suspend fun apply(c: Context, app: AppEntity, inc: Incoming) = withContext(Dispatchers.IO) {
        val repo = c.container.repository
        val rev = inc.head.getString("revision")
        val change = JSONObject().put("project", inc.head.getString("project")).put("history", JSONArray((history(inc.head) - rev + rev).takeLast(HISTORY)))
            .put("session", inc.head.optJSONObject("session") ?: JSONObject.NULL).put("people", inc.head.optJSONObject("people") ?: JSONObject.NULL).put("problem", JSONObject.NULL)
            .put("arrived", JSONObject().put("from", inc.from).put("here", inc.here).put("missing", JSONArray(inc.missing)).put("at", System.currentTimeMillis()))
        val old = inc.head.optString("format") == FORMAT_1
        val web = File(inc.rest, "web").apply { mkdirs() }
        // a 4.12 levava só uma cópia do localStorage, dentro da sessão: ela é somada ao que houver
        val local = if (old) inc.head.optJSONObject("session")?.optJSONObject("state")?.optJSONObject("local") else null
        if (old) File(web, WebData.LINES).writeText(local?.let { l -> l.keys().asSequence().joinToString("") { JSONObject().put("k", "ls").put("n", it).put("v", l.optString(it)).toString() + "\n" } }.orEmpty())
        val arrival = File(inc.rest, "chegada")
        prepareArrival(arrival, change, web.takeIf { !old || local != null }, merge = old)
        val pairs = listOf("data" to repo.dataDir(app.id), "db" to repo.dbDir(app.id)).map { (n, target) -> File(inc.rest, n).apply { mkdirs() } to target } + (arrival to arrivalDir(repo, app.id))
        SafeRestore.apply(pairs, replace = true, copy = SafeRestore::move)
        inc.rest.wipe()
        settle(c, app.id)
    }

    /** Alguém entrou no app: o trabalho dele fica separado do dos outros, e vai com o nome para o outro aparelho. */
    fun person(c: Context, appId: String, id: String, name: String) {
        if (record(c, appId).optJSONObject("people")?.optJSONObject(id)?.optString("name") == name) return
        edit(c, appId) { o -> val p = o.optJSONObject("people") ?: JSONObject().also { o.put("people", it) }; if (p.has(id) || p.length() < MAX_PEOPLE) p.put(id, (p.optJSONObject(id) ?: JSONObject()).put("name", name)) }
    }

    /** Quem entrou neste app, aqui ou no aparelho de onde ele veio: id -> nome. */
    fun people(c: Context, appId: String): Map<String, String> = record(c, appId).optJSONObject("people")?.let { p -> p.keys().asSequence().associateWith { p.getJSONObject(it).optString("name") } }.orEmpty()

    /** O perfil foi apagado: a sessão dele sai de todos os apps. */
    fun forgetPerson(c: Context, idFor: (String) -> String) {
        File(c.filesDir, "continuidade").listFiles()?.filter { it.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") }?.forEach { app ->
            val id = idFor(app)
            if (record(c, app).optJSONObject("people")?.has(id) == true) edit(c, app) { it.getJSONObject("people").remove(id) }
        }
    }

    /** Duas versões do mesmo projeto precisam de nomes diferentes na tela. */
    fun renamed(r: InstallRequest, inc: Incoming): InstallRequest = r.withName((r.name.take(24) + " (de " + inc.fromName.take(20) + ")").take(48))

    // ------------------------------------------------------------------ ponte: a sessão que o app escolhe guardar

    private const val MAX_PEOPLE = 200
    private val PERSON = Regex("[A-Za-z0-9_-]{8,64}")

    /** Onde fica a sessão de quem está usando o app agora: a da pessoa que entrou ou a de quando ninguém entrou. */
    private fun slot(o: JSONObject, person: String?, make: Boolean): JSONObject? {
        if (person == null) return if (make) o.optJSONObject("session") ?: JSONObject().also { o.put("session", it) } else o.optJSONObject("session")
        val p = o.optJSONObject("people") ?: if (make) JSONObject().also { o.put("people", it) } else return null
        return p.optJSONObject(person) ?: if (make) JSONObject().also { p.put(person, it) } else null
    }

    private fun save(c: Context, appId: String, person: String?, state: Any?) = edit(c, appId) { o ->
        if (state == null || state == JSONObject.NULL) { if (person == null) o.remove("session") else slot(o, person, false)?.apply { remove("state"); remove("at") } }
        else slot(o, person, true)!!.put("at", System.currentTimeMillis()).put("state", state).also { if (person == null) it.put("v", 2) }
        o.remove("problem")
    }

    private fun problem(c: Context, appId: String, code: String, message: String) = runCatching { edit(c, appId) { it.put("problem", JSONObject().put("code", code.take(40)).put("message", message.take(300)).put("at", System.currentTimeMillis())) } }

    fun register(m: MutableMap<String, BridgeMethod>) {
        fun who(ctx: BridgeContext) = com.santiovox.quilproduction.accounts.QuilProfiles.currentId(ctx)

        m["session.save"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context; val state = p.opt("state")
            withContext(Dispatchers.IO) {
                // a sessão de quem saiu não pode cair na de quem entrou: a página diz de quem é o estado que está guardando
                val person = who(ctx)
                if (p.has("person") && p.optString("person").ifEmpty { null } != person) throw BridgeException("changed", "Outra pessoa entrou no app enquanto a sessão era guardada")
                if (state != null && state.toString().length > MAX_SESSION) throw BridgeException("too_large", "A sessão passa de 2 MB: guarde o que é grande em Quil.fs").also { problem(c, ctx.app.id, it.code, it.message!!) }
                try { save(c, ctx.app.id, person, state) } catch (e: BridgeException) { problem(c, ctx.app.id, e.code, e.message.orEmpty()); throw e }
            }
            JSONObject()
        }

        /** A sessão de quem está usando. `arrived` continua vindo até o app confirmar que a recebeu ([session.arrived]). */
        m["session.load"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            withContext(Dispatchers.IO) {
                val person = who(ctx)
                var o = record(c, ctx.app.id)
                // a 4.12 guardava uma sessão só, mesmo com alguém conectado: ela é de quem estava usando
                val old = o.optJSONObject("session")
                if (person != null && old != null && !old.has("v") && slot(o, person, false)?.has("state") != true) {
                    edit(c, ctx.app.id) { r -> slot(r, person, true)!!.put("state", old.opt("state")).put("at", old.optLong("at")); r.remove("session") }
                    o = record(c, ctx.app.id)
                }
                val s = slot(o, person, false)?.takeIf { it.has("state") }
                JSONObject().put("state", s?.opt("state") ?: JSONObject.NULL).put("at", s?.optLong("at") ?: 0).put("arrived", o.optJSONObject("arrived") ?: JSONObject.NULL).put("person", person.orEmpty())
            }
        }

        /** O app recebeu a sessão que veio de outro aparelho e não deu erro. */
        m["session.arrived"] = BridgeMethod { ctx, p ->
            withContext(Dispatchers.IO) { edit(ctx.services.context, ctx.app.id) { o -> if (o.optJSONObject("arrived")?.optLong("at") == p.optLong("at")) o.remove("arrived") } }
            JSONObject()
        }

        /** O app não conseguiu montar a sessão (erro no onSave, algo que não vira JSON): quem for enviar precisa saber. */
        m["session.problem"] = BridgeMethod { ctx, p ->
            withContext(Dispatchers.IO) { problem(ctx.services.context, ctx.app.id, p.optString("code", "error"), p.optString("message")) }
            JSONObject()
        }

        m["session.send"] = BridgeMethod { ctx, _ ->
            withContext(Dispatchers.Main) {
                val from = ctx.services.host.hostActivity ?: throw BridgeException("unsupported", "Precisa da tela do app")
                from.startActivity(android.content.Intent(from, com.santiovox.quilproduction.MainActivity::class.java).putExtra(com.santiovox.quilproduction.MainActivity.EXTRA_ROUTE, "continuar/${ctx.app.id}").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            JSONObject()
        }
    }
}
