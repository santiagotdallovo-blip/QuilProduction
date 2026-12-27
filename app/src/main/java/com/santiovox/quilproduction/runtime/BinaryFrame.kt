package com.santiovox.quilproduction.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * V5: quadro binário da ponte (ArrayBuffer pelo WebMessageListener), para dados grandes não passarem por base64
 * (que custa +33% de tamanho, CPU para codificar dos dois lados e esbarrava no limite de 4 MB de texto por mensagem).
 *
 * Formato (igual nos dois sentidos): "QB" 0x01 0x00 | u32 LE tamanho do cabeçalho | cabeçalho JSON (UTF-8) | blocos.
 * O cabeçalho é a mensagem de sempre ({id, m, p} na ida; {id, ok, result|error} na volta) mais "bin": [tamanho de cada
 * bloco]. Onde haveria bytes, o JSON traz {"$bin": índice}.
 */
object BinaryFrame {
    const val REF = "\$bin"
    const val MAX_HEADER_BYTES = 4_000_000
    /** Maior quadro aceito vindo da página (buffers de computação vão até 128 MB). */
    const val MAX_FRAME_BYTES = 160 * 1024 * 1024
    const val MAX_BLOCKS = 64
    private val MAGIC = byteArrayOf(0x51, 0x42, 0x01, 0x00)

    class Frame(val header: JSONObject, val blocks: List<ByteArray>)

    fun decode(data: ByteArray): Frame {
        require(data.size in 8..MAX_FRAME_BYTES) { "quadro binário com tamanho inválido" }
        for (i in 0 until 4) require(data[i] == MAGIC[i]) { "quadro binário sem a assinatura do Quil" }
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val headerLen = bb.getInt(4)
        require(headerLen in 2..MAX_HEADER_BYTES && 8L + headerLen <= data.size) { "cabeçalho do quadro inválido" }
        val text = String(data, 8, headerLen, Charsets.UTF_8)
        require(JsonDepth.ok(text)) { "cabeçalho aninhado demais" }
        val header = JSONObject(text)
        val sizes = header.optJSONArray("bin") ?: JSONArray()
        require(sizes.length() <= MAX_BLOCKS) { "blocos demais no quadro" }
        var offset = 8L + headerLen
        val blocks = ArrayList<ByteArray>(sizes.length())
        for (i in 0 until sizes.length()) {
            val n = sizes.optLong(i, -1)
            require(n >= 0 && n <= data.size - offset) { "bloco $i fora do quadro" }
            blocks.add(data.copyOfRange(offset.toInt(), (offset + n).toInt()))
            offset += n
        }
        require(offset == data.size.toLong()) { "sobram bytes no fim do quadro" }
        header.remove("bin")
        return Frame(header, blocks)
    }

    /** Só o id da chamada (para responder "grande demais" sem interpretar o quadro inteiro); -1 se ilegível. */
    fun peekId(data: ByteArray): Long = try {
        val n = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        if (data.size < 8 || (0 until 4).any { data[it] != MAGIC[it] } || n !in 2..MAX_HEADER_BYTES || 8L + n > data.size) -1L
        else String(data, 8, n, Charsets.UTF_8).takeIf { JsonDepth.ok(it) }?.let { JSONObject(it).optLong("id", -1L) } ?: -1L
    } catch (_: Throwable) {
        -1L
    }

    fun encode(header: JSONObject, blocks: List<ByteArray>): ByteArray {
        val h = JSONObject(header.toString()).put("bin", JSONArray(blocks.map { it.size })).toString().toByteArray(Charsets.UTF_8)
        val total = 8L + h.size + blocks.sumOf { it.size.toLong() }
        require(total <= Int.MAX_VALUE - 8) { "resposta binária grande demais" }
        val out = ByteBuffer.allocate(total.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        out.put(MAGIC).putInt(h.size).put(h)
        blocks.forEach { out.put(it) }
        return out.array()
    }

    /** Bytes de um valor de parâmetro: texto em base64 ou referência {"$bin": i} a um bloco do quadro. */
    fun resolve(value: Any?, blocks: List<ByteArray>): ByteArray = when (value) {
        is String -> try {
            java.util.Base64.getMimeDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            throw BridgeException("bad_args", "base64 inválido")
        }
        is JSONObject -> {
            val i = value.optInt(REF, -1)
            if (!value.has(REF) || i !in blocks.indices) throw BridgeException("bad_args", "referência binária inválida")
            blocks[i]
        }
        else -> throw BridgeException("bad_args", "esperava bytes (base64 ou bloco binário)")
    }
}

/** O org.json é recursivo: um JSON com milhões de "[" estoura a pilha. Confere a profundidade antes de interpretar. */
object JsonDepth {
    const val MAX = 64

    fun ok(text: String, max: Int = MAX): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> if (++depth > max) return false
                '}', ']' -> depth--
            }
        }
        return true
    }
}