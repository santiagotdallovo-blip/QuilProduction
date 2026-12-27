package com.santiovox.quilproduction.runtime

/**
 * Monta o SDK injetado nas páginas: o núcleo (`assets/quil-sdk.js`) com os módulos de `assets/sdk/` inseridos no
 * marcador, na ordem dos nomes. Os módulos compartilham o escopo do núcleo (call, listen, bytes, Emitter...).
 */
object SdkAssembler {
    const val MARKER = "/*@modules*/"

    fun assemble(core: String, modules: List<String>): String {
        check(core.contains(MARKER)) { "SDK sem o marcador de módulos" }
        return core.replace(MARKER, modules.joinToString("\n"))
    }

    fun load(context: android.content.Context): String {
        fun read(path: String) = context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val names = context.assets.list("sdk").orEmpty().filter { it.endsWith(".js") }.sorted()
        return assemble(read("quil-sdk.js"), names.map { read("sdk/$it") })
    }
}
