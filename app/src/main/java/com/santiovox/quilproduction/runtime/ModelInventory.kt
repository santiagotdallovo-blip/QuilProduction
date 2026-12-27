package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.Context
import com.santiovox.quilproduction.data.AppEntity
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** M-08: os modelos de IA guardados pelos apps, com o que o próprio arquivo diz (nome, licença, formato) e se cabem na memória. */
object ModelInventory {
    val EXTENSIONS = setOf("gguf", "onnx", "ort", "tflite", "task", "safetensors")
    private const val MAX_FILES = 40_000

    class Model(val appId: String, val app: String, val file: File, val path: String, val bundled: Boolean, val bytes: Long, val name: String, val license: String, val author: String, val advice: JSONObject?, val problem: String?)

    /** Modelos de um conjunto de apps, do maior para o menor. Não segue links: um link para fora da pasta do app não é um modelo dele. */
    fun scan(c: Context, apps: List<AppEntity>, dirs: (AppEntity) -> Pair<File, File>): List<Model> {
        val mem = ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return apps.flatMap { a ->
            val (data, www) = dirs(a)
            files(data).map { describe(a, it, data, false, mem) } + files(www).map { describe(a, it, www, true, mem) }
        }.sortedByDescending { it.bytes }
    }

    private fun files(root: File): List<File> {
        var seen = 0
        return root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) && seen < MAX_FILES }.filter { seen++; it.extension.lowercase() in EXTENSIONS && it.isFile && !Files.isSymbolicLink(it.toPath()) && it.length() > 1024 }.toList()
    }

    private fun describe(a: AppEntity, f: File, root: File, bundled: Boolean, mem: ActivityManager.MemoryInfo): Model {
        val path = f.relativeTo(root).invariantSeparatorsPath
        if (f.extension.lowercase() != "gguf") return Model(a.id, a.name, f, path, bundled, f.length(), f.nameWithoutExtension, "", "", null, null)
        return try {
            val i = GgufInfo.read(f)
            fun text(k: String) = (i.values[k] as? String).orEmpty().filterNot { it.isISOControl() }.trim().take(120)
            Model(a.id, a.name, f, path, bundled, f.length(), text("general.name").ifEmpty { f.nameWithoutExtension }, text("general.license"), text("general.organization").ifEmpty { text("general.author") }, i.advise(f.length(), 2048, mem.availMem, mem.totalMem, LlmModule.maxModelBytes(mem.totalMem)), null)
        } catch (e: Exception) { Model(a.id, a.name, f, path, bundled, f.length(), f.nameWithoutExtension, "", "", null, "arquivo incompleto ou estragado (${e.message ?: e.javaClass.simpleName})") }
    }
}
