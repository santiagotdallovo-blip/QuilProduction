package com.santiovox.quilproduction.nexus

import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * O catálogo VIVO do Nexus (as ferramentas que os apps instalados neste aparelho oferecem AGORA) como documento para uma IA fora do
 * Quil: `references/nexus-catalogo-vivo.md` (para ler) e `.json` (para máquinas), acrescentados à skill exportada.
 *
 * Só sai do aparelho se o usuário ligar "Incluir o catálogo na skill exportada" em Ferramentas dos apps: a lista revela quais apps ele
 * tem instalados. Nunca leva código das ferramentas, escolhas do usuário nem histórico de chamadas. A `revision` (12 primeiros dígitos
 * do hash do conteúdo) muda quando o catálogo muda: a IA compara com a que viu antes para saber se o documento envelheceu.
 */
object NexusDocs {
    const val MD_PATH = "references/nexus-catalogo-vivo.md"
    const val JSON_PATH = "references/nexus-catalogo-vivo.json"
    const val FORMAT = "quil-nexus-catalogo/1"

    class Doc(val revision: String, val generatedAt: Long, val markdown: String, val json: String)

    fun build(snapshot: CatalogSnapshot): Doc {
        val json = JSONObject(snapshot.toJson(withSchemas = true).toString()).put("format", FORMAT).toString(2)
        return Doc(snapshot.revision, snapshot.generatedAt, markdown(snapshot), json)
    }

    private fun cell(s: String) = s.replace("|", "\\|").replace("\n", " ").trim()

    private fun markdown(s: CatalogSnapshot): String {
        val sb = StringBuilder()
        sb.append("# Ferramentas dos apps instalados neste aparelho (Nexus)\n\n")
        sb.append("Revisão do catálogo: `${s.revision}` · gerado em ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(s.generatedAt))}.\n\n")
        sb.append("Este documento é uma FOTO: o catálogo muda quando um app é instalado, atualizado, removido, desligado ou perde uma permissão. ")
        sb.append("Quem decide qual app atende uma ferramenta é o usuário, no Quil; um app que usa `Quil.nexus.invoke` nunca escolhe sozinho. ")
        sb.append("Veja `references/modules/nexus.md` para a API e `references/nexus-catalogo-vivo.json` para os esquemas completos de entrada e saída.\n\n")
        if (s.tools.isEmpty()) {
            sb.append("Nenhum app instalado oferece ferramentas agora.\n")
            return sb.toString()
        }
        for ((id, entries) in s.tools.groupBy { it.contract.id }.toSortedMap()) {
            sb.append("## `$id`\n\n")
            sb.append(cell(entries.first().contract.description)).append("\n\n")
            sb.append("| App | Versão da ferramenta | Estado | Custo | Rede | Permissões do provedor | Efeitos |\n|---|---|---|---|---|---|---|\n")
            for (e in entries.sortedBy { it.app.name.lowercase() }) {
                val c = e.contract
                val state = when (e.status) {
                    ToolStatus.ACTIVE -> "ativa"
                    ToolStatus.DISABLED -> "desligada"
                    ToolStatus.BLOCKED -> "bloqueada: ${e.reason ?: ""}"
                    ToolStatus.INVALID -> "inválida: ${e.reason ?: ""}"
                }
                val cost = listOfNotNull(c.cost.kind, c.cost.estimatedMs?.let { "~$it ms" }, c.cost.memoryMb?.let { "~$it MB" }).joinToString(", ")
                sb.append("| ${cell(e.app.name)} ${cell(e.app.version)} | ${cell(c.version)} | ${cell(state)} | ${cell(cost)} | ${if (c.network) "usa a rede (${c.locality})" else "não"} | ${cell(c.permissions.joinToString().ifEmpty { "—" })} | ${cell(c.effects.joinToString())} |\n")
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /**
     * Copia o pacote da skill acrescentando o catálogo vivo na pasta de topo dele. Entradas já existentes com os mesmos nomes
     * (de uma exportação anterior) são substituídas, não duplicadas.
     */
    fun merge(skillZip: InputStream, out: OutputStream, doc: Doc) {
        ZipInputStream(skillZip).use { zin ->
            ZipOutputStream(out).use { zout ->
                var prefix: String? = null
                var entry: ZipEntry? = zin.nextEntry
                val buffer = ByteArray(64 * 1024)
                while (entry != null) {
                    val name = entry.name
                    if (prefix == null) prefix = if ('/' in name) name.substringBefore('/') + "/" else ""
                    if (name != prefix + MD_PATH && name != prefix + JSON_PATH) {
                        zout.putNextEntry(ZipEntry(name).also { it.time = entry!!.time })
                        if (!entry.isDirectory) {
                            while (true) {
                                val n = zin.read(buffer)
                                if (n < 0) break
                                zout.write(buffer, 0, n)
                            }
                        }
                        zout.closeEntry()
                    }
                    entry = zin.nextEntry
                }
                val top = prefix ?: ""
                zout.putNextEntry(ZipEntry(top + MD_PATH))
                zout.write(doc.markdown.toByteArray(Charsets.UTF_8))
                zout.closeEntry()
                zout.putNextEntry(ZipEntry(top + JSON_PATH))
                zout.write(doc.json.toByteArray(Charsets.UTF_8))
                zout.closeEntry()
            }
        }
    }
}
