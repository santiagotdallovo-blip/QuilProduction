package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.nexus.AppRef
import com.santiovox.quilproduction.nexus.CatalogSnapshot
import com.santiovox.quilproduction.nexus.ChoiceRequest
import com.santiovox.quilproduction.nexus.Choice
import com.santiovox.quilproduction.nexus.NexusContractParser
import com.santiovox.quilproduction.nexus.ProviderEntry
import com.santiovox.quilproduction.nexus.RunningCall
import com.santiovox.quilproduction.nexus.ToolChooser
import com.santiovox.quilproduction.nexus.ToolContract
import com.santiovox.quilproduction.nexus.ToolEntry
import com.santiovox.quilproduction.nexus.ToolRunner
import com.santiovox.quilproduction.nexus.ToolStatus
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** Peças de teste do Nexus: contratos, apps e fotos de catálogo sem disco nem Android. */
object NexusTestKit {
    fun toolJson(
        id: String = "imagem.ocr", version: String = "1.0.0", network: Boolean = false, effects: String = "\"read_granted_image\"", timeoutMs: Long = 5000,
        runtime: String = "node", extra: String = "", entry: String = "tools/ocr.mjs",
        input: String = """{"type":"object","required":["imageHandle"],"properties":{"imageHandle":{"type":"string"}},"additionalProperties":false}""",
        output: String = """{"type":"object","required":["text"],"properties":{"text":{"type":"string"}},"additionalProperties":false}""",
    ) = """{"id":"$id","version":"$version","description":"Extrai texto de uma imagem.","entry":"$entry","handler":"extract","runtime":"$runtime",
        "inputSchema":$input,"outputSchema":$output,"effects":[$effects],"network":$network,"timeoutMs":$timeoutMs$extra}"""

    fun contract(vararg kw: Pair<String, Any>, json: String? = null): ToolContract {
        val m = kw.toMap()
        val text = json ?: toolJson(
            id = m["id"] as? String ?: "imagem.ocr", version = m["version"] as? String ?: "1.0.0", network = m["network"] as? Boolean ?: false,
            effects = m["effects"] as? String ?: "\"read_granted_image\"", timeoutMs = (m["timeoutMs"] as? Number)?.toLong() ?: 5000,
            extra = m["extra"] as? String ?: "", runtime = m["runtime"] as? String ?: "node",
            input = m["input"] as? String ?: """{"type":"object","required":["imageHandle"],"properties":{"imageHandle":{"type":"string"}},"additionalProperties":false}""",
        )
        val parsed = NexusContractParser.parse("""{"schemaVersion":1,"tools":[$text]}""")
        check(parsed.problems.isEmpty() && parsed.fileProblems.isEmpty()) { "contrato de teste inválido: ${parsed.problems.map { it.message }} ${parsed.fileProblems}" }
        return parsed.tools.single()
    }

    fun ref(id: String, name: String = id, version: String = "1.0.0") = AppRef(id, "com.teste.$id", name, version)

    fun provider(appId: String, contract: ToolContract, name: String = appId, status: ToolStatus = ToolStatus.ACTIVE, reason: String? = null, appVersion: String = contract.version): ProviderEntry {
        val app = ref(appId, name, appVersion)
        return ProviderEntry(app, true, true, listOf(ToolEntry(app, contract, status, reason)), emptyList(), "src", "pkg-$appVersion")
    }

    fun snapshot(vararg p: ProviderEntry) = CatalogSnapshot(1000, p.toList())

    fun app(
        id: String, name: String = id, version: String = "1.0.0", sha: String = "sha-$id-$version", bundle: Boolean = true, entry: String = "index.html",
        granted: Set<String> = emptySet(), denied: Set<String> = emptySet(), updatedAt: Long = 1,
    ) = AppEntity(
        id = id, manifestId = "com.teste.$id", name = name, version = version, description = "", hasManifest = true, hasIcon = false,
        declaredPermissions = granted + denied, grantedPermissions = granted, sha256 = sha, sizeBytes = 1, utf8 = true,
        installedAt = 1, updatedAt = updatedAt, lastOpenedAt = null, deniedPermissions = denied, kind = if (bundle) 1 else 0, entry = entry,
    )
}

/** Usuário de mentira: responde ao que o Quil perguntar e guarda o que foi perguntado. */
class FakeChooser(var answer: (ChoiceRequest) -> Choice? = { Choice(it.candidates.first().app.id, remember = true, acceptNetwork = false) }) : ToolChooser {
    val asked = ArrayList<ChoiceRequest>()
    override suspend fun choose(req: ChoiceRequest): Choice? {
        asked += req
        return answer(req)
    }
}

class FakeRunner(val body: suspend (RunningCall, ToolEntry, JSONObject) -> Any?) : ToolRunner {
    val runs = AtomicInteger()
    val seenInputs = ArrayList<JSONObject>()
    override suspend fun run(call: RunningCall, tool: ToolEntry, input: JSONObject): Any? {
        runs.incrementAndGet()
        synchronized(seenInputs) { seenInputs += JSONObject(input.toString()) }
        return body(call, tool, input)
    }
}
