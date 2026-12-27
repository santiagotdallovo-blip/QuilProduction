package com.santiovox.quilproduction.agent

import android.content.Context
import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.PatchMaker
import com.santiovox.quilproduction.importer.QuilPatchFormat
import com.santiovox.quilproduction.runtime.HardwareProfile
import com.santiovox.quilproduction.runtime.Isolation
import com.santiovox.quilproduction.runtime.ModuleCatalog
import com.santiovox.quilproduction.runtime.PageText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.files

/**
 * Ferramentas REAIS do agente (V5 §42). Cada uma tem descrição, esquema de entrada, nível de risco e limite de saída;
 * toda chamada é registrada ([AgentAudit]). O agente NÃO tem: cofre/segredos, Linux nativo, modo de código confiável,
 * arquivos dos apps (só leitura do código-fonte, com confirmação), rede livre.
 *
 * Níveis: READ (consulta, sem pergunta), WORKSPACE (só dentro de files/agent/projetos), CONFIRM (o usuário confirma
 * cada vez na conversa: instalar, atualizar, ler código de um app), MCP (ferramenta de um servidor MCP: o usuário
 * confirma a primeira chamada de cada ferramenta na sessão).
 */
class AgentTools(private val c: Context, /** Quem pede, como aparece na pergunta. */ private val who: String = "O agente", private val confirm: suspend (String, String) -> Boolean) {
    enum class Level { READ, WORKSPACE, CONFIRM, MCP }

    class Tool(val name: String, val description: String, val schema: JSONObject, val level: Level, val run: suspend (JSONObject) -> Any)

    private val container get() = (c.applicationContext as QuilApp).container
    private val projects = File(c.filesDir, "agent/projetos")
    private val mcpAllowed = mutableSetOf<String>()
    private val mcpClients = mutableMapOf<String, McpClient>()
    private val nexus = NexusTools(c, com.santiovox.quilproduction.nexus.AppRef("quil:agente", "quil:agente", "Agente do Quil", "1"), this)

    private fun schema(vararg props: Pair<String, String>, required: List<String> = emptyList()): JSONObject {
        val p = JSONObject()
        for ((name, desc) in props) {
            val type = when {
                desc.startsWith("int:") -> "integer"
                desc.startsWith("bool:") -> "boolean"
                else -> "string"
            }
            p.put(name, JSONObject().put("type", type).put("description", desc.substringAfter(':')))
        }
        return JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(required))
    }

    // ------------------------------------------------------------------ skill embutida (recuperação seletiva)

    private fun skillZip(): ZipFile {
        // o cache sobrevive à atualização do app: o nome leva a data da instalação, senão o agente continuaria lendo a skill da versão anterior
        val stamp = c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime; val f = File(c.cacheDir, "agent-skill-$stamp.zip")
        if (!f.isFile) {
            c.cacheDir.listFiles { x -> x.name.startsWith("agent-skill") }?.forEach { it.delete() }
            val part = File(c.cacheDir, "agent-skill.part"); c.assets.open("skill/quil-app-builder.zip").use { i -> part.outputStream().use { i.copyTo(it) } }; if (!part.renameTo(f)) throw java.io.IOException("não deu para preparar a skill")
        }
        return ZipFile(f)
    }

    private fun skillIndex(): JSONArray = skillZip().use { z ->
        JSONArray(z.entries().asSequence().filter { !it.isDirectory }.map { e -> JSONObject().put("path", e.name).put("bytes", e.size) }.toList())
    }

    private fun skillRead(path: String, offset: Int, max: Int): JSONObject = skillZip().use { z ->
        val e = z.getEntry(path) ?: z.entries().asSequence().firstOrNull { it.name.endsWith("/$path") || it.name == path.trimStart('/') }
            ?: throw AgentException("not_found", "não existe na skill: $path (use quil_skill_index)")
        val text = z.getInputStream(e).bufferedReader().readText()
        val from = offset.coerceIn(0, text.length)
        val to = (from + max.coerceIn(500, 20_000)).coerceAtMost(text.length)
        JSONObject().put("path", e.name).put("offset", from).put("total", text.length).put("text", text.substring(from, to)).put("more", to < text.length)
    }

    private fun skillSearch(query: String, limit: Int): JSONArray {
        val q = query.trim().lowercase()
        if (q.length < 2) throw AgentException("bad_args", "consulta curta demais")
        val hits = JSONArray()
        skillZip().use { z ->
            for (e in z.entries().asSequence().filter { !it.isDirectory && (it.name.endsWith(".md") || it.name.endsWith(".ts")) }) {
                val lines = z.getInputStream(e).bufferedReader().readLines()
                for ((i, l) in lines.withIndex()) {
                    if (q in l.lowercase()) {
                        hits.put(JSONObject().put("path", e.name).put("line", i + 1)
                            .put("text", lines.subList((i - 1).coerceAtLeast(0), (i + 2).coerceAtMost(lines.size)).joinToString("\n").take(600)))
                        if (hits.length() >= limit) return hits
                    }
                }
            }
        }
        return hits
    }

    private fun sdkMethods(prefix: String): JSONArray = skillZip().use { z ->
        val e = z.entries().asSequence().firstOrNull { it.name.endsWith("scripts/api.json") } ?: return JSONArray()
        val api = JSONObject(z.getInputStream(e).bufferedReader().readText())
        val funcs = api.optJSONArray("functions") ?: JSONArray()
        val p = prefix.removePrefix("Quil.").removePrefix("window.Quil.")
        val out = JSONArray()
        for (i in 0 until funcs.length()) funcs.optString(i).takeIf { it.isNotEmpty() && (p.isEmpty() || it.startsWith(p)) }?.let { out.put(it) }
        out
    }

    /** A mesma skill como recursos do servidor MCP. */
    fun docs(): McpEndpoint.Docs = object : McpEndpoint.Docs {
        override fun list() = skillIndex().let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("path") to o.getLong("bytes") } } }
        override fun read(path: String) = skillZip().use { z -> z.getEntry(path)?.takeIf { !it.isDirectory && it.size < 4_000_000 }?.let { e -> z.getInputStream(e).bufferedReader().readText() } }
    }

    // ------------------------------------------------------------------ workspace de projetos do agente

    private fun projectDir(name: String): File {
        val n = name.trim()
        if (!Regex("[A-Za-z0-9._-]{1,48}").matches(n) || n.startsWith(".")) throw AgentException("bad_args", "nome de projeto: letras, números, . _ - (até 48)")
        return File(projects, n)
    }

    private fun projectFile(project: String, path: String): File {
        val dir = projectDir(project)
        val clean = path.trim().trimStart('/')
        if (clean.isEmpty() || clean.split('/').any { it == ".." || it.isEmpty() }) throw AgentException("bad_args", "caminho inválido: $path")
        val f = File(dir, clean).canonicalFile
        if (!f.path.startsWith(dir.canonicalPath + File.separator)) throw AgentException("bad_args", "fora do projeto: $path")
        return f
    }

    private fun snapshot(dir: File) {
        val hist = File(dir, ".historico/${System.currentTimeMillis()}")
        dir.listFiles()?.filter { it.isFile }?.forEach { f -> hist.mkdirs(); f.copyTo(File(hist, f.name), overwrite = true) }
        // até 30 versões por projeto
        File(dir, ".historico").listFiles()?.sortedBy { it.name }?.dropLast(30)?.forEach { it.wipe() }
    }

    private suspend fun validate(project: String): JSONObject {
        val entry = projectFile(project, "index.html")
        if (!entry.isFile) throw AgentException("not_found", "o projeto precisa de index.html (app de arquivo único)")
        val html = entry.readText()
        val staged = container.stager.stageText(html, pageOnly = true)
        val known = sdkMethods("").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        val used = Regex("Quil\\.([A-Za-z]+(?:\\.[A-Za-z]+)+)\\s*\\(").findAll(html).map { it.groupValues[1] }.toSet()
        val unknown = if (known.isEmpty()) emptyList() else used.filter { it !in known && known.none { k -> k.startsWith("$it.") } }
        runCatching { staged.request.stagedFile.delete() }
        return JSONObject()
            .put("ok", staged.blockers.isEmpty() && unknown.isEmpty())
            .put("name", staged.request.name).put("version", staged.request.version)
            .put("permissions", JSONArray(staged.request.declaredPermissions.sorted()))
            .put("blockers", JSONArray(staged.blockers)).put("warnings", JSONArray(staged.warnings))
            .put("sdkCallsUsed", JSONArray(used.sorted())).put("unknownSdkCalls", JSONArray(unknown.sorted()))
    }

    private suspend fun install(project: String): JSONObject {
        val v = validate(project)
        if (!v.getBoolean("ok")) throw AgentException("invalid", "corrija antes de instalar: $v")
        val html = projectFile(project, "index.html").readText()
        val marker = File(projectDir(project), ".app-id")
        val existing = marker.takeIf { it.isFile }?.readText()?.trim()?.takeIf { container.repository.get(it) != null }
        val perms = v.getJSONArray("permissions").let { a -> (0 until a.length()).map { a.getString(it) } }
        val ok = confirm(
            if (existing != null) "Atualizar um app" else "Instalar um app",
            "$who quer ${if (existing != null) "atualizar" else "instalar"} «${v.optString("name")}» ${v.optString("version")} do projeto $project.\n\n" +
                "Permissões declaradas: ${perms.ifEmpty { listOf("nenhuma") }.joinToString(", ")}.\n" +
                "Nenhuma permissão é concedida agora: o app pergunta quando precisar.",
        )
        if (!ok) throw AgentException("cancelled", "o usuário não autorizou")
        val staged = container.stager.stageText(html, pageOnly = true)
        val entity = container.repository.install(staged.request, if (existing != null) InstallMode.Update(existing) else InstallMode.New, emptySet())
        runCatching { staged.request.stagedFile.delete() }
        if (existing == null && Isolation.defaultForNewApp(entity)) Isolation.setStrict(c, entity.id, true)
        marker.writeText(entity.id)
        return JSONObject().put("appId", entity.id).put("updated", existing != null).put("strictOffline", Isolation.strict(c, entity.id))
    }

    // ------------------------------------------------------------------ corrigir, testar e desfazer

    private suspend fun app(id: String) = container.repository.get(id) ?: throw AgentException("not_found", "app não existe: $id")
    private val patches by lazy { com.santiovox.quilproduction.importer.PatchInstaller(c, container.repository, container.stager) }

    private suspend fun patch(a: JSONObject): JSONObject {
        val app = app(a.getString("appId")); val to = a.getString("toVersion").trim()
        val f = File.createTempFile("agente", ".quilpatch", c.cacheDir)
        try {
            val plan = try {
                PatchMaker.make(container.repository.wwwDir(app.id), app.manifestId, app.version, to, a.optString("description"), PatchMaker.edits(a.getJSONArray("edits")), f)
                patches.preview(app.id, f)
            } catch (e: QuilPatchFormat.PatchException) { throw AgentException(e.code, e.message.orEmpty()) }
            if (!plan.ok) throw AgentException("base_mismatch", plan.problems.joinToString("; "))
            val lines = plan.changes.flatMap { ch -> listOf("${ch.path}: ${ch.kind}, +${ch.added} −${ch.removed}") + ch.preview.filter { !it.startsWith("@@") }.take(8).map { it.take(90) } }.take(24)
            if (!confirm("Corrigir um app", "$who quer corrigir «${app.name}», da versão ${app.version} para a $to." + a.optString("description").take(200).let { if (it.isEmpty()) "" else "\n\n$it" } + "\n\n" + lines.joinToString("\n") + "\n\nA versão de agora fica guardada: dá para desfazer nos detalhes do app.")) throw AgentException("cancelled", "o usuário não autorizou")
            val r = try { patches.apply(app.id, f) } catch (e: QuilPatchFormat.PatchException) { throw AgentException(e.code, e.message.orEmpty()) }
            return JSONObject().put("appId", app.id).put("version", r.app.version).put("canUndo", r.undoVersion != null).put("newPermissions", JSONArray(r.newPermissions.sorted()))
                .put("changes", JSONArray(r.changes.map { JSONObject().put("path", it.path).put("kind", it.kind).put("added", it.added).put("removed", it.removed) }))
        } finally { f.delete() }
    }

    private suspend fun undo(id: String): JSONObject {
        val app = app(id); val u = patches.pendingUndo(id) ?: throw AgentException("nothing_to_undo", "«${app.name}» não tem correção para desfazer.")
        if (!confirm("Desfazer a última correção", "$who quer voltar «${app.name}» para como estava antes da versão ${u.patchedVersion}." + if (u.hasData) "\n\nOs dados do app também voltam ao que eram." else "\n\nOs dados do app continuam como estão.")) throw AgentException("cancelled", "o usuário não autorizou")
        patches.undo(id, u.undoVersion, u.hasData)
        return JSONObject().put("appId", id).put("version", app(id).version)
    }

    /** Abre o app na tela, espera e devolve o que apareceu: o texto da página e os erros registrados desde a abertura. */
    private suspend fun tryOut(id: String, seconds: Int): JSONObject {
        val app = app(id)
        if (!confirm("Abrir um app para testar", "$who quer abrir «${app.name}» e ler o texto da tela e os erros que aparecerem em $seconds segundos.")) throw AgentException("cancelled", "o usuário não autorizou")
        val from = System.currentTimeMillis()
        withContext(Dispatchers.Main) { c.startActivity(RunnerActivity.intent(c, id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        var text: String? = null
        withTimeoutOrNull(20_000) { while (text == null) { delay(300); text = PageText.of(c, id) } }
        delay(seconds * 1_000L)
        PageText.of(c, id)?.let { text = it }
        val seen = container.diagnostics.query(appId = id, limit = 50).filter { it.lastSeen >= from && !it.isFeedback }
        return JSONObject().put("opened", text != null).put("ok", text != null && seen.none { it.severity == "ERROR" || it.severity == "CRITICAL" })
            .put("text", text?.take(6_000) ?: JSONObject.NULL).put("errors", JSONArray(seen.map { it.toJson() }))
    }

    // ------------------------------------------------------------------ catálogo

    fun builtin(): List<Tool> = listOf(
        Tool("nexus_catalog", "Lista as ferramentas que os apps instalados oferecem uns aos outros (Nexus), com estado, custo, rede, permissões e qual o Quil recomenda (recommended e why). Só leitura: quem escolhe o provedor é o usuário.",
            schema("tool" to "id da ferramenta (ex.: imagem.ocr); vazio lista todas", "schemas" to "bool:inclui os esquemas de entrada e saída"), Level.READ) { a -> nexus.catalog(a.optString("tool", "").trim(), a.optBoolean("schemas", false)) },
        Tool(NexusTools.CALL, NexusTools.CALL_HELP, NexusTools.callSchema(), Level.CONFIRM) { a -> nexus.call(a) },
        Tool("quil_skill_index", "Lista os arquivos da skill profissional do Quil embutida (referências, exemplos, contratos). Leia só o que precisar.",
            schema(), Level.READ) { skillIndex() },
        Tool("quil_skill_read", "Lê um trecho de um arquivo da skill (por caminho, com offset e tamanho máximo).",
            schema("path" to "caminho dentro da skill (ex.: SKILL.md, references/api/quil.d.ts)", "offset" to "int:início em caracteres", "maxChars" to "int:até 20000",
                required = listOf("path")), Level.READ) { a -> skillRead(a.getString("path"), a.optInt("offset", 0), a.optInt("maxChars", 8000)) },
        Tool("quil_skill_search", "Procura um termo na skill e devolve as linhas com contexto.",
            schema("query" to "termo", "limit" to "int:máximo de resultados (até 40)", required = listOf("query")), Level.READ) { a -> skillSearch(a.getString("query"), a.optInt("limit", 20).coerceIn(1, 40)) },
        Tool("quil_sdk_methods", "Lista as funções do SDK Quil (do catálogo api.json da skill), opcionalmente por prefixo (ex.: 'Quil.fs').",
            schema("prefix" to "prefixo opcional"), Level.READ) { a -> sdkMethods(a.optString("prefix", "")) },
        Tool("quil_capabilities", "Estado real de cada módulo do Quil neste aparelho (testado, parcial, não verificado) e o que não existe.",
            schema(), Level.READ) {
            JSONObject()
                .put("modules", JSONArray(ModuleCatalog.modules.map { m ->
                    JSONObject().put("namespace", m.namespace).put("status", m.status.id).put("permissions", JSONArray(m.permissions)).put("note", m.note)
                }))
                .put("unsupported", JSONArray(ModuleCatalog.unsupported.map { (k, v) -> JSONObject().put("what", k).put("instead", v) }))
        },
        Tool("quil_hardware_profile", "Perfil de hardware do aparelho (Android, ABI, CPU, memória, GPU, sensores, recursos), sem identificadores pessoais.",
            schema(), Level.READ) { HardwareProfile.profile(c) },
        Tool("quil_apps_list", "Apps instalados no Quil (id, nome, versão, permissões declaradas, modo offline estrito).",
            schema(), Level.READ) {
            JSONArray(container.repository.observeAll().first().map { a ->
                JSONObject().put("id", a.id).put("name", a.name).put("version", a.version)
                    .put("permissions", JSONArray(a.declaredPermissions.sorted())).put("strictOffline", Isolation.strict(c, a.id))
            })
        },
        Tool("quil_app_errors", "Erros, falhas e feedbacks registrados de um app (Central Feedback e Erros).",
            schema("appId" to "id do app", "limit" to "int:até 50", required = listOf("appId")), Level.READ) { a ->
            JSONArray(container.diagnostics.query(appId = a.getString("appId"), limit = a.optInt("limit", 20).coerceIn(1, 50)).map { it.toJson() })
        },
        Tool("quil_app_source", "Lê o HTML de um app instalado (para corrigir ou atualizar). O usuário confirma.",
            schema("appId" to "id do app", required = listOf("appId")), Level.CONFIRM) { a ->
            val id = a.getString("appId")
            val app = container.repository.get(id) ?: throw AgentException("not_found", "app não existe: $id")
            if (!confirm("Ler o código de um app", "$who quer ler o código de «${app.name}» para trabalhar nele.")) throw AgentException("cancelled", "o usuário não autorizou")
            val f = File(container.repository.wwwDir(id), app.entry)
            JSONObject().put("appId", id).put("entry", app.entry).put("html", f.takeIf { it.isFile }?.readText()?.take(200_000) ?: "")
        },
        Tool("project_create", "Cria um projeto no workspace do agente (pasta própria, com histórico).",
            schema("name" to "nome do projeto", required = listOf("name")), Level.WORKSPACE) { a ->
            val d = projectDir(a.getString("name")); d.mkdirs(); JSONObject().put("project", d.name)
        },
        Tool("project_list", "Lista os projetos do workspace.", schema(), Level.WORKSPACE) {
            JSONArray(projects.listFiles()?.filter { it.isDirectory }?.map { it.name }?.sorted().orEmpty())
        },
        Tool("project_files", "Lista os arquivos de um projeto.", schema("project" to "nome", required = listOf("project")), Level.WORKSPACE) { a ->
            val d = projectDir(a.getString("project"))
            JSONArray(d.files().filter { ".historico" !in it.path }.map { JSONObject().put("path", it.relativeTo(d).path.replace('\\', '/')).put("bytes", it.length()) }.toList())
        },
        Tool("project_read", "Lê um arquivo de um projeto.", schema("project" to "nome", "path" to "caminho", required = listOf("project", "path")), Level.WORKSPACE) { a ->
            val f = projectFile(a.getString("project"), a.getString("path"))
            if (!f.isFile) throw AgentException("not_found", "não existe: ${a.getString("path")}")
            JSONObject().put("text", f.readText().take(200_000))
        },
        Tool("project_write", "Grava (cria ou substitui) um arquivo de um projeto. Guarda a versão anterior no histórico.",
            schema("project" to "nome", "path" to "caminho (ex.: index.html)", "content" to "conteúdo completo", required = listOf("project", "path", "content")), Level.WORKSPACE) { a ->
            val f = projectFile(a.getString("project"), a.getString("path"))
            val content = a.getString("content")
            if (content.length > 2_000_000) throw AgentException("too_large", "arquivo grande demais")
            f.parentFile?.mkdirs()
            if (f.isFile) snapshot(projectDir(a.getString("project")))
            f.writeText(content)
            JSONObject().put("written", f.length())
        },
        Tool("project_validate", "Valida o app do projeto (manifesto, requisitos do aparelho e chamadas ao SDK que não existem).",
            schema("project" to "nome", required = listOf("project")), Level.WORKSPACE) { a -> validate(a.getString("project")) },
        Tool("project_install", "Instala (ou atualiza) o app do projeto no Quil. O usuário confirma; nenhuma permissão é concedida.",
            schema("project" to "nome", required = listOf("project")), Level.CONFIRM) { a -> install(a.getString("project")) },
        Tool("quil_app_test", "Abre um app instalado na tela do aparelho e devolve o texto da página e os erros registrados desde a abertura. O usuário confirma.",
            schema("appId" to "id do app", "seconds" to "int:quanto observar depois de abrir (1 a 30; padrão 4)", required = listOf("appId")), Level.CONFIRM) { a -> tryOut(a.getString("appId"), a.optInt("seconds", 4).coerceIn(1, 30)) },
        Tool("quil_app_patch", "Corrige um app instalado trocando só o que mudou (.quilpatch), sem reimportar: os dados ficam e a versão anterior é guardada. Cada item de edits é {path, find, replace} (o trecho find precisa aparecer uma única vez), {path, content} ou {path, delete:true}. A versão do manifesto sobe sozinha. O usuário vê as linhas e confirma.",
            JSONObject("""{"type":"object","properties":{"appId":{"type":"string"},"toVersion":{"type":"string","description":"versão nova, ex.: 1.0.1"},"description":{"type":"string","description":"o que a correção faz, em uma frase"},"edits":{"type":"array","items":{"type":"object","properties":{"path":{"type":"string","description":"arquivo do app; padrão index.html"},"find":{"type":"string"},"replace":{"type":"string"},"content":{"type":"string"},"delete":{"type":"boolean"}}}}},"required":["appId","toVersion","edits"]}"""), Level.CONFIRM) { a -> patch(a) },
        Tool("quil_app_undo", "Desfaz a última correção (.quilpatch) de um app. O usuário confirma.",
            schema("appId" to "id do app", required = listOf("appId")), Level.CONFIRM) { a -> undo(a.getString("appId")) },
    )

    // ------------------------------------------------------------------ MCP

    /** Ferramentas dos servidores MCP ligados, com o nome `mcp__<servidor>__<ferramenta>`. Falhas viram aviso, não erro. */
    fun mcp(onWarning: (String) -> Unit): List<Tool> {
        val out = mutableListOf<Tool>()
        for (s in AgentStore.mcpServers(c).filter { it.enabled }) {
            val client = try {
                McpClient(s, AgentStore.mcpToken(c, s)).also { it.initialize() }
            } catch (e: Exception) {
                onWarning("MCP ${s.name}: ${(e as? AgentException)?.explain() ?: e.message}"); continue
            }
            mcpClients[s.id] = client
            val tools = try { client.listTools() } catch (e: Exception) { onWarning("MCP ${s.name}: ${(e as? AgentException)?.explain() ?: e.message}"); continue }
            val prefix = "mcp__" + s.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(20) + "__"
            for (i in 0 until tools.length()) {
                val t = tools.getJSONObject(i)
                val name = t.optString("name"); if (name.isEmpty()) continue
                val full = (prefix + name.replace(Regex("[^A-Za-z0-9_-]"), "_")).take(64)
                out += Tool(full, "[MCP ${s.name}] " + t.optString("description").take(800),
                    t.optJSONObject("inputSchema") ?: schema(), Level.MCP) { a ->
                    if (full !in mcpAllowed) {
                        if (!confirm("Ferramenta MCP", "O agente quer usar «$name» do servidor MCP ${s.name} (${s.url}).\nArgumentos: ${a.toString().take(400)}")) {
                            throw AgentException("cancelled", "o usuário não autorizou")
                        }
                        mcpAllowed += full
                    }
                    client.callTool(name, a)
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------------ APIs descritas por OpenAPI

    private val apiAllowed = mutableSetOf<String>()

    /**
     * As APIs ligadas em Ajustes. Uma API pequena vira uma ferramenta por operação; uma grande vira duas (procurar e chamar), para não encher a conversa.
     * Ler pergunta uma vez por operação na sessão; o que escreve pergunta sempre, mostrando o pedido.
     */
    fun apis(onWarning: (String) -> Unit): List<Tool> = AgentStore.apis(c).filter { it.enabled }.flatMap { api ->
        val spec = try { AgentStore.apiSpec(c, api) } catch (e: AgentException) { onWarning("API ${api.name}: ${e.message}"); return@flatMap emptyList() }
        val link = ApiConnector(api.base, api.auth(), { AgentStore.apiKey(c, api) })
        val prefix = "api__" + api.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(14).ifEmpty { "x" } + "__"
        suspend fun run(op: OpenApi.Op, a: JSONObject): JSONObject {
            val p = OpenApi.prepare(op, api.base, a); val key = prefix + op.id
            if (!op.reads || key !in apiAllowed) {
                val text = "$who quer ${if (op.reads) "ler de" else "mandar para"} ${api.name}: ${op.title}\n\n${p.method} ${p.url.take(300)}" + (p.body?.let { "\n\n" + it.take(600) } ?: "")
                if (!confirm(if (op.reads) "Consultar uma API" else "Mudar algo numa API", text)) throw AgentException("cancelled", "o usuário não autorizou")
                if (op.reads) apiAllowed += key
            }
            return withContext(Dispatchers.IO) { link.call(op, a) }
        }
        if (spec.ops.size <= 24) spec.ops.map { op -> Tool((prefix + op.id).take(64), "[API ${api.name}] ${op.title}. ${op.description}".take(700), OpenApi.input(op), Level.MCP) { a -> run(op, a) } }
        else listOf(
            Tool(prefix + "procurar", "[API ${api.name}] Procura entre as ${spec.ops.size} operações da API e devolve nome, resumo e esquema de entrada.", schema("query" to "palavras do nome, do caminho ou do resumo", required = listOf("query")), Level.READ) { a ->
                val words = a.getString("query").lowercase().split(Regex("\\W+")).filter { it.length > 1 }
                JSONArray(spec.ops.map { op -> op to words.count { w -> w in "${op.id} ${op.path} ${op.title} ${op.description}".lowercase() } }.filter { it.second > 0 }.sortedByDescending { it.second }.take(8)
                    .map { (op, _) -> JSONObject().put("operation", op.id).put("method", op.method).put("path", op.path).put("summary", op.title).put("input", OpenApi.input(op)) })
            },
            Tool(prefix + "chamar", "[API ${api.name}] Chama uma operação encontrada com ${prefix}procurar.", JSONObject("""{"type":"object","properties":{"operation":{"type":"string"},"input":{"type":"object"}},"required":["operation"]}"""), Level.MCP) { a ->
                run(spec.ops.firstOrNull { it.id == a.getString("operation") } ?: throw AgentException("not_found", "operação que não existe: ${a.getString("operation").take(80)}"), a.optJSONObject("input") ?: JSONObject())
            },
        )
    }
}
