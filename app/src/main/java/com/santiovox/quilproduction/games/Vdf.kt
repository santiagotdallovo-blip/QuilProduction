package com.santiovox.quilproduction.games

/** Lê o formato de texto da Valve (`appmanifest_*.acf`, `libraryfolders.vdf`): chaves e textos entre aspas, blocos entre chaves. */
object Vdf {
    class Node(val text: String?, val children: Map<String, Node>) {
        operator fun get(key: String): Node? = children[key.lowercase()]
        fun string(key: String): String? = get(key)?.text
    }

    private const val MAX_DEPTH = 32

    fun parse(s: String): Node {
        var i = 0
        fun skip() { while (i < s.length) { if (s[i].isWhitespace()) i++ else if (s.startsWith("//", i)) { while (i < s.length && s[i] != '\n') i++ } else break } }
        fun token(): String {
            if (s[i] != '"') { val a = i; while (i < s.length && !s[i].isWhitespace() && s[i] !in "{}\"") i++; require(i > a) { "texto inválido na posição $a" }; return s.substring(a, i) }
            i++; val b = StringBuilder()
            while (i < s.length && s[i] != '"') { if (s[i] == '\\' && i + 1 < s.length) { i++; b.append(when (s[i]) { 'n' -> '\n'; 't' -> '\t'; else -> s[i] }) } else b.append(s[i]); i++ }
            require(i < s.length) { "arquivo cortado" }; i++
            return b.toString()
        }
        fun block(depth: Int): Node {
            require(depth < MAX_DEPTH) { "blocos demais" }
            val out = LinkedHashMap<String, Node>()
            while (true) {
                skip()
                if (i >= s.length) { require(depth == 0) { "arquivo cortado" }; break }
                if (s[i] == '}') { require(depth > 0) { "chave sobrando" }; i++; break }
                val key = token().lowercase(); skip()
                require(i < s.length) { "arquivo cortado" }
                out[key] = if (s[i] == '{') { i++; block(depth + 1) } else Node(token(), emptyMap())
            }
            return Node(null, out)
        }
        return block(0)
    }
}
