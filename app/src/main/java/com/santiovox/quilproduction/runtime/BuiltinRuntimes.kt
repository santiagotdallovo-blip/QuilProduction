package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.data.AppEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runtimes que vão DENTRO do Quil e rodam na própria página (mesmas permissões dela, sem rede e sem Termux). Um app só
 * recebe os que declarar em `runtimes` no manifesto; são servidos em `/_quil/runtime/<nome>/…`.
 */
object BuiltinRuntimes {
    class Info(val name: String, val version: String, val folder: String, val license: String, val entry: String)

    val all: Map<String, Info> = listOf(
        Info("pyodide", "314.0.8", "runtimes/pyodide", "MPL-2.0", "pyodide.js"),
        Info("typescript", "6.0.3", "runtimes/typescript", "Apache-2.0", "typescript.js"),
        // Flash (.swf) em WebAssembly; troca sozinho <object>/<embed> de páginas antigas
        Info("ruffle", "0.8.0", "runtimes/ruffle", "MIT OR Apache-2.0", "ruffle.js"),
        // window.React e window.ReactDOM; tailwind.js na mesma pasta
        Info("react", "18.3.1", "runtimes/react", "MIT", "react.js"),
        // Motor 3D (WebGL e WebGPU) com os complementos oficiais em jsm/; também é o que desenha Quil.ar.show
        Info("three", "0.188.0", "runtimes/three", "MIT", "three.module.js"),
        // Abridor universal: MS-DOS (FreeDOS), .bat, visualizadores e leitores. Módulos ES: import de /_quil/runtime/abridor/
        // Programas do Windows de 16 e 32 bits: Boxedwine em WebAssembly com o Wine 11. import { abrir } de windows.js
        Info("windows", "26.1.1", "runtimes/windows", "GPL-2.0-or-later; Wine: LGPL-2.1-or-later", "windows.js"),
        // Programas do MS-DOS: DOSBox e DOSBox-X em WebAssembly. import { abrir } de dos.js, mesma sessão do windows
        Info("dos", "8.5.4", "runtimes/dos", "GPL-2.0", "dos.js"),
        Info("abridor", "1.1.0", "runtimes/abridor", "Quil; FreeDOS: GPL-2.0-or-later", "abridor.js"),
    ).associateBy { it.name }

    const val PREFIX = "/_quil/runtime/"

    /** "pyodide" ou "pyodide@314" → nome e versão pedida (vazia = qualquer). */
    fun parse(declared: String): Pair<String, String> {
        val i = declared.indexOf('@')
        return if (i < 0) declared to "" else declared.substring(0, i) to declared.substring(i + 1)
    }

    fun satisfies(info: Info, wanted: String): Boolean = wanted.isEmpty() || info.version == wanted || info.version.startsWith("$wanted.")

    /** Os que o manifesto pede; quem usa o Linux também alcança o compilador do TypeScript (Quil.languages o usa). */
    fun declaredBy(app: AppEntity): Set<String> =
        (app.runtimes.map { parse(it).first }.filter { it in all } + if (app.declaredPermissions.any { it == "linux" || it == "termux" }) listOf("typescript") else emptyList()).toSet()

    /** Caminho do asset para um pedido do app, ou null se não pode ser servido. */
    fun assetFor(app: AppEntity, path: String): Pair<Info, String>? {
        if (!path.startsWith(PREFIX)) return null
        val rest = path.removePrefix(PREFIX)
        val name = rest.substringBefore('/')
        val file = rest.substringAfter('/', "")
        val info = all[name] ?: return null
        if (name !in declaredBy(app)) return null
        if (!Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}(/[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}){0,8}").matches(file)) return null
        return info to "${info.folder}/$file"
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["runtimes.list"] = BridgeMethod { ctx, _ ->
            val declared = declaredBy(ctx.app)
            val arr = JSONArray()
            all.values.forEach {
                arr.put(
                    JSONObject().put("name", it.name).put("version", it.version).put("license", it.license)
                        .put("declared", it.name in declared).put("url", PREFIX + it.name + "/").put("entry", it.entry),
                )
            }
            JSONObject().put("runtimes", arr)
        }
    }
}
