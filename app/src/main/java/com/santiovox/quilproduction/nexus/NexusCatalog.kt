package com.santiovox.quilproduction.nexus

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import org.json.JSONArray
import org.json.JSONObject

enum class ToolStatus(val id: String) {
    /** Pode ser chamada agora. */
    ACTIVE("active"),

    /** O usuário desligou o app ou a ferramenta. */
    DISABLED("disabled"),

    /** O app não tem em Permitir uma permissão de que a ferramenta precisa (ou a execução do runtime não existe). */
    BLOCKED("blocked"),

    /** O contrato promete algo que o pacote não tem (arquivo, handler...). */
    INVALID("invalid"),
}

class AppRef(val id: String, val manifestId: String, val name: String, val version: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("manifestId", manifestId).put("name", name).put("version", version)
}

class ToolEntry(val app: AppRef, val contract: ToolContract, val status: ToolStatus, val reason: String?) {
    val key: String get() = "${app.id}/${contract.id}"
    val active: Boolean get() = status == ToolStatus.ACTIVE

    fun toJson(withSchemas: Boolean = false): JSONObject = contract.toJson(withSchemas)
        .put("ref", "${app.id}:${contract.id}")
        .put("app", app.toJson())
        .put("status", status.id)
        .put("ready", active)
        .put("reason", reason ?: JSONObject.NULL)
}

class ProviderEntry(
    val app: AppRef,
    /** Quem lê os arquivos: o app declara ferramentas? */
    val declares: Boolean,
    val appEnabled: Boolean,
    val tools: List<ToolEntry>,
    val problems: List<String>,
    val sourceSha: String,
    val packageSha: String,
)

class CatalogChange(val kind: String, val appId: String, val appName: String, val tool: String?, val detail: String) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("appId", appId).put("app", appName).put("tool", tool ?: JSONObject.NULL).put("detail", detail)
}

/** Foto do que os apps instalados oferecem agora. Imutável; o [NexusCatalog] publica uma nova a cada mudança. */
class CatalogSnapshot(val generatedAt: Long, val providers: List<ProviderEntry>) {
    val tools: List<ToolEntry> by lazy { providers.flatMap { it.tools } }

    /** Impressão digital do CONTEÚDO (sem a hora): igual enquanto nada mudou. */
    val hash: String by lazy {
        val arr = JSONArray()
        for (p in providers.sortedBy { it.app.id }) {
            val o = JSONObject().put("app", p.app.id).put("version", p.app.version).put("pkg", p.packageSha).put("enabled", p.appEnabled).put("src", p.sourceSha)
            val ts = JSONArray()
            for (t in p.tools.sortedBy { it.contract.id }) {
                ts.put(JSONObject().put("id", t.contract.id).put("version", t.contract.version).put("contract", t.contract.hash).put("status", t.status.id).put("reason", t.reason ?: ""))
            }
            arr.put(o.put("tools", ts))
        }
        Canonical.sha256(arr)
    }

    /** Os 12 primeiros dígitos do [hash]: o que a skill e a tela mostram como "revisão" do catálogo. */
    val revision: String get() = hash.take(12)

    fun entry(appId: String, toolId: String): ToolEntry? = tools.firstOrNull { it.app.id == appId && it.contract.id == toolId }
    fun providersOf(toolId: String): List<ToolEntry> = tools.filter { it.contract.id == toolId }
    fun activeOf(toolId: String): List<ToolEntry> = providersOf(toolId).filter { it.active }
    fun provider(appId: String): ProviderEntry? = providers.firstOrNull { it.app.id == appId }

    fun toJson(withSchemas: Boolean = false): JSONObject = JSONObject()
        .put("revision", revision).put("hash", hash).put("generatedAt", generatedAt)
        .put("tools", JSONArray(tools.map { it.toJson(withSchemas) }))

    companion object {
        val EMPTY = CatalogSnapshot(0, emptyList())
    }
}

object NexusCatalogBuilder {
    private val NETWORK_PERMS = mapOf("internet" to "network.internet", "lan" to "network.local")

    fun ref(app: AppEntity) = AppRef(app.id, app.manifestId, app.name, app.version)

    /** Permissões que a ferramenta exige do PROVEDOR, em Permitir (inclui a de rede que o destino pede). */
    fun requiredPermissions(t: ToolContract): List<String> {
        val all = LinkedHashSet(t.permissions)
        if (t.network) NETWORK_PERMS[t.locality]?.let { p -> if (all.none { it.startsWith("network.") }) all += p }
        return all.toList()
    }

    /** [runtimeCheck]: motivo pelo qual o runtime não roda NESTE aparelho (ex.: Node nativo só em 64 bits); null = roda. */
    fun build(apps: List<AppEntity>, loader: NexusLoader, state: NexusState, now: Long, runtimeCheck: (String) -> String? = { null }): CatalogSnapshot {
        val providers = ArrayList<ProviderEntry>()
        for (app in apps) {
            val loaded = loader.load(app)
            if (!loaded.declares && loaded.fileProblems.isEmpty()) continue
            val ref = ref(app)
            val appEnabled = app.id !in state.disabledApps
            val entries = loaded.tools.map { lt -> classify(app, ref, lt, appEnabled, state, runtimeCheck) }
            val problems = loaded.fileProblems + loaded.problems.map { it.message }
            providers += ProviderEntry(ref, loaded.declares, appEnabled, entries, problems, loaded.sha256, app.sha256)
        }
        return CatalogSnapshot(now, providers.sortedBy { it.app.name.lowercase() })
    }

    private fun classify(app: AppEntity, ref: AppRef, lt: LoadedTool, appEnabled: Boolean, state: NexusState, runtimeCheck: (String) -> String?): ToolEntry {
        val t = lt.contract
        if (!lt.ready) return ToolEntry(ref, t, ToolStatus.INVALID, lt.reason)
        runtimeCheck(t.runtime)?.let { return ToolEntry(ref, t, ToolStatus.BLOCKED, it) }
        if (!appEnabled) return ToolEntry(ref, t, ToolStatus.DISABLED, "o usuário desligou as ferramentas deste app")
        if (t.id in state.disabledTools[app.id].orEmpty()) return ToolEntry(ref, t, ToolStatus.DISABLED, "o usuário desligou esta ferramenta")
        val missing = requiredPermissions(t).filter { id -> QuilPermission.fromId(id)?.let { app.stateOf(it) != PermState.ALLOW } ?: true }
        if (missing.isNotEmpty()) {
            return ToolEntry(ref, t, ToolStatus.BLOCKED, "o app «${app.name}» não tem em Permitir: ${missing.joinToString(", ")} (o Quil não pergunta no meio da chamada)")
        }
        return ToolEntry(ref, t, ToolStatus.ACTIVE, null)
    }

    /** O que mudou de [old] para [new], em linguagem de catálogo (instalação, atualização, revogação, desativação, remoção). */
    fun diff(old: CatalogSnapshot?, new: CatalogSnapshot): List<CatalogChange> {
        if (old == null) return emptyList()
        val out = ArrayList<CatalogChange>()
        val before = old.providers.associateBy { it.app.id }
        val after = new.providers.associateBy { it.app.id }
        for ((id, p) in after) {
            val o = before[id]
            if (o == null) { if (p.tools.isNotEmpty()) out += CatalogChange("installed", id, p.app.name, null, "${p.tools.size} ferramenta(s): ${p.tools.joinToString { it.contract.id }}"); continue }
            if (o.app.version != p.app.version || o.packageSha != p.packageSha) {
                val a = p.tools.associateBy { it.contract.id }
                val b = o.tools.associateBy { it.contract.id }
                val parts = ArrayList<String>()
                for ((tid, t) in a) b[tid]?.let { if (it.contract.version != t.contract.version) parts += "$tid ${it.contract.version} → ${t.contract.version}" } ?: run { parts += "$tid (nova)" }
                for (tid in b.keys - a.keys) parts += "$tid (saiu)"
                out += CatalogChange("updated", id, p.app.name, null, "versão ${o.app.version} → ${p.app.version}" + if (parts.isNotEmpty()) "; " + parts.joinToString() else "")
            }
            val ob = o.tools.associateBy { it.contract.id }
            for (t in p.tools) {
                val prev = ob[t.contract.id] ?: continue
                if (prev.status == t.status) continue
                val kind = when {
                    t.status == ToolStatus.DISABLED -> "disabled"
                    prev.status == ToolStatus.DISABLED && t.status == ToolStatus.ACTIVE -> "enabled"
                    t.status == ToolStatus.BLOCKED -> "revoked"
                    prev.status == ToolStatus.BLOCKED && t.status == ToolStatus.ACTIVE -> "granted"
                    t.status == ToolStatus.INVALID -> "invalid"
                    else -> "changed"
                }
                out += CatalogChange(kind, id, p.app.name, t.contract.id, t.reason ?: t.status.id)
            }
        }
        for ((id, o) in before) if (id !in after && o.tools.isNotEmpty()) out += CatalogChange("removed", id, o.app.name, null, "${o.tools.size} ferramenta(s) saíram do catálogo")
        return out
    }
}
