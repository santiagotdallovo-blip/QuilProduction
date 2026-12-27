package com.santiovox.quilproduction.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.freeBytes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * "Compartilhar com" um app do Quil. O usuário escolhe o app; o Quil copia o que veio (a autorização de leitura do Android acaba quando a
 * tela de origem fecha) para uma caixa do app e o abre. O app lê com `Quil.app.shared()`: cada item sai uma vez e a cópia é apagada ao ler.
 * Não exige permissão do app: quem mandou foi o usuário, item por item. Fora da pasta do app, para não entrar em backup nem no .quil limpo.
 */
object ShareInbox {
    private const val MAX_ITEMS = 20
    private const val MAX_FILES = 50
    private const val KEEP_FREE = 200L * 1024 * 1024

    private fun root(c: Context, appId: String) = File(c.filesDir, "compartilhado/$appId")
    private fun index(c: Context, appId: String) = Notifier.LockedJson(File(root(c, appId), "itens.json"))

    /** Copia tudo e registra. Um arquivo que falha não impede os outros; se nenhum serviu, a causa volta. */
    fun receive(c: Context, app: AppEntity, title: String, text: String, uris: List<Uri>): Int {
        val dir = File(root(c, app.id), UUID.randomUUID().toString()).apply { mkdirs() }
        val files = JSONArray()
        var problem: Exception? = null
        for ((i, u) in uris.take(MAX_FILES).withIndex()) {
            try {
                var name = "arquivo"
                c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { q -> if (q.moveToFirst()) q.getString(0)?.let { name = SafeNames.fileName(it) } }
                val out = File(dir, "$i")
                val input = c.contentResolver.openInputStream(u) ?: throw IOException("o app de origem não entregou o arquivo")
                input.use { s -> out.outputStream().use { o ->
                    val buf = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        val n = s.read(buf); if (n < 0) break
                        o.write(buf, 0, n); total += n
                        if (total and 0xffffff < buf.size && dir.freeBytes < KEEP_FREE) throw IOException("falta espaço no aparelho")
                    }
                } }
                files.put(JSONObject().put("file", "${dir.name}/$i").put("name", name).put("mime", c.contentResolver.getType(u) ?: "application/octet-stream"))
            } catch (e: Exception) { File(dir, "$i").delete(); problem = e }
        }
        if (files.length() == 0) dir.wipe()
        if (files.length() == 0 && text.isBlank()) throw problem ?: IOException("nada para enviar")
        index(c, app.id).update { o ->
            val a = o.optJSONArray("items") ?: JSONArray().also { o.put("items", it) }
            a.put(JSONObject().put("at", System.currentTimeMillis()).put("title", title.take(300)).put("text", text.take(500_000)).put("files", files).put("failed", uris.size - files.length()))
            while (a.length() > MAX_ITEMS) (a.remove(0) as? JSONObject)?.optJSONArray("files")?.let { f -> for (i in 0 until f.length()) File(root(c, app.id), f.getJSONObject(i).getString("file")).delete() }
            Unit
        }
        return files.length()
    }

    fun take(c: Context, appId: String): List<JSONObject> {
        if (!root(c, appId).isDirectory) return emptyList()
        return index(c, appId).update { o -> (o.remove("items") as? JSONArray)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty() }
    }

    fun file(c: Context, appId: String, rel: String) = File(root(c, appId), rel)

    fun forget(c: Context, appId: String) { root(c, appId).wipe() }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["app.shared"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val out = JSONArray()
            for (item in take(c, ctx.app.id)) {
                val files = item.getJSONArray("files")
                val list = JSONArray()
                for (i in 0 until files.length()) {
                    val f = files.getJSONObject(i)
                    val src = file(c, ctx.app.id, f.getString("file"))
                    if (!src.isFile) continue
                    val info = ctx.files.openReadFile(src, f.getString("mime"), deleteOnClose = true)
                    list.put(JSONObject().put("handle", info.handle).put("name", f.getString("name")).put("size", info.size).put("mime", info.mime))
                }
                out.put(JSONObject().put("at", item.getLong("at")).put("title", item.getString("title")).put("text", item.getString("text")).put("failed", item.optInt("failed")).put("files", list))
            }
            JSONObject().put("items", out)
        }
    }
}
