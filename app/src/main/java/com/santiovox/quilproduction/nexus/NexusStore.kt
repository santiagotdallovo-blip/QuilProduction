package com.santiovox.quilproduction.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** A escolha do usuário: o app [consumer] usa a ferramenta [tool] do app [provider]. */
class Binding(
    val consumer: String,
    val consumerName: String,
    val tool: String,
    val provider: String,
    val providerName: String,
    /** Hash do contrato aceito: se a ferramenta mudar o que promete (esquemas, efeitos, rede...), a escolha deixa de valer. */
    val contract: String,
    val version: String,
    /** O usuário aceitou que os dados saiam do aparelho pelo provedor, sabendo que o chamador não tem rede própria. */
    val networkAccepted: Boolean,
    val at: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("consumer", consumer).put("consumerName", consumerName).put("tool", tool).put("provider", provider)
        .put("providerName", providerName).put("contract", contract).put("version", version).put("networkAccepted", networkAccepted).put("at", at)

    companion object {
        fun fromJson(o: JSONObject) = Binding(
            o.getString("consumer"), o.optString("consumerName"), o.getString("tool"), o.getString("provider"), o.optString("providerName"),
            o.optString("contract"), o.optString("version"), o.optBoolean("networkAccepted"), o.optLong("at"),
        )
    }
}

/** Estado persistente e imutável (as telas e o broker leem uma foto; quem altera usa [NexusStore.update]). */
class NexusState(
    val disabledApps: Set<String>,
    val disabledTools: Map<String, Set<String>>,
    val bindings: List<Binding>,
    /** Opt-in: incluir o catálogo de ferramentas na .skill exportada para uma IA fora do Quil. */
    val externalCatalog: Boolean,
) {
    fun binding(consumer: String, tool: String): Binding? = bindings.firstOrNull { it.consumer == consumer && it.tool == tool }

    companion object {
        val EMPTY = NexusState(emptySet(), emptyMap(), emptyList(), false)
    }
}

class MutableNexusState(s: NexusState) {
    val disabledApps = s.disabledApps.toMutableSet()
    val disabledTools = s.disabledTools.mapValues { it.value.toMutableSet() }.toMutableMap()
    val bindings = s.bindings.toMutableList()
    var externalCatalog = s.externalCatalog

    fun setBinding(b: Binding) {
        bindings.removeAll { it.consumer == b.consumer && it.tool == b.tool }
        bindings += b
    }

    fun removeBinding(consumer: String, tool: String): Boolean = bindings.removeAll { it.consumer == consumer && it.tool == tool }

    fun setAppEnabled(appId: String, enabled: Boolean) {
        if (enabled) disabledApps -= appId else disabledApps += appId
    }

    fun setToolEnabled(appId: String, tool: String, enabled: Boolean) {
        val set = disabledTools.getOrPut(appId) { HashSet() }
        if (enabled) set -= tool else set += tool
        if (set.isEmpty()) disabledTools.remove(appId)
    }

    fun forget(appId: String) {
        disabledApps -= appId
        disabledTools.remove(appId)
        bindings.removeAll { it.consumer == appId || it.provider == appId }
    }

    fun freeze() = NexusState(disabledApps.toSet(), disabledTools.mapValues { it.value.toSet() }, bindings.toList(), externalCatalog)
}

/** Uma chamada que aconteceu (ou falhou): o histórico sobrevive à atualização do provedor, porque o id interno do app não muda. */
class HistoryEntry(
    val id: String,
    val at: Long,
    val consumer: String,
    val consumerName: String,
    val provider: String,
    val providerName: String,
    val tool: String,
    val version: String,
    val ok: Boolean,
    val code: String,
    val ms: Long,
    val inBytes: Long,
    val outBytes: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("at", at).put("consumer", consumer).put("consumerName", consumerName).put("provider", provider)
        .put("providerName", providerName).put("tool", tool).put("version", version).put("ok", ok).put("code", code).put("ms", ms).put("inBytes", inBytes).put("outBytes", outBytes)

    companion object {
        fun fromJson(o: JSONObject) = HistoryEntry(
            o.optString("id"), o.optLong("at"), o.optString("consumer"), o.optString("consumerName"), o.optString("provider"), o.optString("providerName"),
            o.optString("tool"), o.optString("version"), o.optBoolean("ok"), o.optString("code"), o.optLong("ms"), o.optLong("inBytes"), o.optLong("outBytes"),
        )
    }
}

/** Latência e taxa de sucesso medidas nas últimas chamadas de uma ferramenta (só o que de fato aconteceu). */
class Measured(val calls: Int, val ok: Int, val p50Ms: Long?, val p95Ms: Long?) {
    fun toJson(): JSONObject = JSONObject().put("calls", calls).put("ok", ok).put("p50Ms", p50Ms ?: JSONObject.NULL).put("p95Ms", p95Ms ?: JSONObject.NULL)
}

/**
 * Estado do Nexus em arquivos (`state.json` e `history.jsonl`) numa pasta do app. Dois processos do Quil (o principal e o
 * `:selado`) leem e gravam; a gravação é troca atômica sob trava de arquivo, e a leitura confere o carimbo do arquivo.
 */
class NexusStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val stateFile = File(dir, "state.json")
    private val historyFile = File(dir, "history.jsonl")
    private val lockFile = File(dir, ".lock")
    private var cached: NexusState = NexusState.EMPTY
    private var cachedStamp = ""

    private fun stamp(f: File) = if (f.isFile) "${f.lastModified()}:${f.length()}" else ""

    /** Muda quando QUALQUER processo grava o estado ou o histórico. */
    fun stamp(): String = stamp(stateFile) + "|" + stamp(historyFile)

    /** Só o estado (escolhas, desligados, opt-in): é o que obriga o catálogo e as chamadas em andamento a serem reavaliados. */
    fun stateStamp(): String = stamp(stateFile)

    @Synchronized
    fun state(): NexusState {
        val s = stamp(stateFile)
        if (s == cachedStamp) return cached
        cached = read()
        cachedStamp = s
        return cached
    }

    private fun read(): NexusState {
        if (!stateFile.isFile) return NexusState.EMPTY
        return try {
            val o = JSONObject(stateFile.readText(Charsets.UTF_8))
            val dt = HashMap<String, Set<String>>()
            o.optJSONObject("disabledTools")?.let { j -> for (k in j.keys()) dt[k] = strings(j.optJSONArray(k)) }
            val bindings = ArrayList<Binding>()
            o.optJSONArray("bindings")?.let { a -> for (i in 0 until a.length()) runCatching { bindings += Binding.fromJson(a.getJSONObject(i)) } }
            NexusState(strings(o.optJSONArray("disabledApps")), dt, bindings, o.optBoolean("externalCatalog"))
        } catch (e: Exception) {
            NexusState.EMPTY // arquivo corrompido: recomeça sem escolhas (nada é concedido por engano)
        }
    }

    private fun strings(a: JSONArray?): Set<String> = if (a == null) emptySet() else (0 until a.length()).map { a.optString(it) }.toSet()

    private fun write(s: NexusState) {
        val o = JSONObject().put("v", 1).put("disabledApps", JSONArray(s.disabledApps.sorted()))
            .put("disabledTools", JSONObject().also { j -> s.disabledTools.forEach { (k, v) -> j.put(k, JSONArray(v.sorted())) } })
            .put("bindings", JSONArray(s.bindings.map { it.toJson() })).put("externalCatalog", s.externalCatalog)
        val tmp = File(dir, "state.json.tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        try {
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun <T> locked(block: () -> T): T {
        dir.mkdirs()
        return FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { ch ->
            ch.lock().use { block() }
        }
    }

    /** Lê o estado MAIS RECENTE do disco, deixa [block] alterá-lo e grava. Devolve a nova foto. */
    @Synchronized
    fun update(block: (MutableNexusState) -> Unit): NexusState = locked {
        val m = MutableNexusState(read())
        block(m)
        val s = m.freeze()
        write(s)
        cached = s
        cachedStamp = stamp(stateFile)
        s
    }

    // ------------------------------------------------------------------ histórico

    @Synchronized
    fun addHistory(e: HistoryEntry) {
        try {
            locked {
                historyFile.appendText(e.toJson().toString() + "\n", Charsets.UTF_8)
                if (historyFile.length() > MAX_HISTORY_BYTES) trimHistory()
            }
        } catch (_: IOException) {
            // o histórico é auxiliar: nunca derruba a chamada
        }
    }

    /** Fica com as chamadas mais novas: no máximo [KEEP_HISTORY] linhas e 60% do teto de bytes (para não aparar a cada gravação). */
    private fun trimHistory() {
        val lines = historyFile.readLines(Charsets.UTF_8)
        var bytes = 0L
        var keep = 0
        for (line in lines.asReversed()) {
            bytes += line.length + 1
            if (keep >= KEEP_HISTORY || bytes > MAX_HISTORY_BYTES * 6 / 10) break
            keep++
        }
        historyFile.writeText(lines.takeLast(keep).joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    @Synchronized
    fun history(consumer: String? = null, provider: String? = null, tool: String? = null, limit: Int = 100): List<HistoryEntry> {
        if (!historyFile.isFile) return emptyList()
        val out = ArrayList<HistoryEntry>()
        for (line in historyFile.readLines(Charsets.UTF_8).asReversed()) {
            val e = runCatching { HistoryEntry.fromJson(JSONObject(line)) }.getOrNull() ?: continue
            if ((consumer == null || e.consumer == consumer) && (provider == null || e.provider == provider) && (tool == null || e.tool == tool)) out += e
            if (out.size >= limit) break
        }
        return out
    }

    /** Latência (p50, p95) e sucesso das últimas [window] chamadas de [provider] para [tool]. */
    fun measured(provider: String, tool: String, window: Int = 50): Measured {
        val h = history(provider = provider, tool = tool, limit = window)
        val okMs = h.filter { it.ok }.map { it.ms }.sorted()
        fun pct(p: Double) = if (okMs.isEmpty()) null else okMs[minOf(okMs.size - 1, Math.ceil(p * okMs.size).toInt() - 1).coerceAtLeast(0)]
        return Measured(h.size, h.count { it.ok }, pct(0.5), pct(0.95))
    }

    /** O app foi removido: some o que dependia dele (escolhas; o histórico do app como CHAMADOR). O dele como provedor fica, sem poder ser reaberto. */
    @Synchronized
    fun forgetApp(appId: String) {
        update { it.forget(appId) }
        if (!historyFile.isFile) return
        try {
            locked {
                val keep = historyFile.readLines(Charsets.UTF_8).filter { line -> runCatching { JSONObject(line).optString("consumer") != appId }.getOrDefault(true) }
                historyFile.writeText(if (keep.isEmpty()) "" else keep.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            }
        } catch (_: IOException) {
        }
    }

    companion object {
        private const val MAX_HISTORY_BYTES = 1_500_000L
        private const val KEEP_HISTORY = 2000
    }
}

/**
 * Restauração de backup (V5 §04 fluxo II): as escolhas de ferramenta e o histórico voltam, mas o que deixa dados SAÍREM do
 * aparelho não volta concedido sem o usuário rever, como os agendamentos (que voltam pausados): `networkAccepted` de cada
 * escolha e o opt-in do catálogo na .skill externa viram false. Um arquivo ilegível é removido (o Nexus recomeça sem escolhas,
 * nada é concedido por engano). Devolve quantas escolhas perderam a aceitação de rede e se o opt-in foi desligado.
 */
object NexusRestore {
    class Result(val networkReset: Int, val catalogReset: Boolean, val dropped: Boolean)

    fun sanitize(state: File): Result {
        if (!state.isFile) return Result(0, false, false)
        val o = try {
            JSONObject(state.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            state.delete()
            return Result(0, false, true)
        }
        var n = 0
        o.optJSONArray("bindings")?.let { a ->
            for (i in 0 until a.length()) {
                val b = a.optJSONObject(i) ?: continue
                if (b.optBoolean("networkAccepted")) { b.put("networkAccepted", false); n++ }
            }
        }
        val catalog = o.optBoolean("externalCatalog")
        if (catalog) o.put("externalCatalog", false)
        if (n > 0 || catalog) state.writeText(o.toString(), Charsets.UTF_8)
        return Result(n, catalog, false)
    }
}

