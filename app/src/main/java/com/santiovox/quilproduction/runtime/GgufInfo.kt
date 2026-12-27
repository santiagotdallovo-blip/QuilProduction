package com.santiovox.quilproduction.runtime

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** O que o cabeçalho de um GGUF diz do modelo, sem carregar os pesos. O arquivo não é confiável: tudo tem limite. */
class GgufInfo(val values: Map<String, Any>, val tensors: Long) {
    val architecture = values["general.architecture"] as? String ?: ""
    private fun number(key: String) = (values["$architecture.$key"] as? Number)?.toLong()?.takeIf { it in 1..1_000_000 }
    val layers = number("block_count") ?: 0
    val embedding = number("embedding_length") ?: 0
    val trainedContext = number("context_length") ?: 0
    private val heads = number("attention.head_count") ?: 1
    private val kvHeads = number("attention.head_count_kv") ?: heads
    private val keySize = number("attention.key_length") ?: (embedding / heads)
    private val valueSize = number("attention.value_length") ?: (embedding / heads)

    /** Memória do cache de conversa: 16 bits por número, chaves e valores de cada camada. */
    fun cacheBytes(context: Int): Long = context * layers * kvHeads * (keySize + valueSize) * 2

    fun advise(fileBytes: Long, context: Int, available: Long, total: Long, limit: Long): JSONObject {
        val overhead = 160_000_000L + embedding * 512 * 4 * 8
        fun need(c: Int) = fileBytes + cacheBytes(c) + overhead
        val fits = { c: Int -> need(c) <= available }
        val verdict = when {
            fileBytes > limit || need(512) > total / 10 * 9 -> "no"
            fits(context) -> "good"
            else -> "tight"
        }
        val sizes = listOf(65_536, 32_768, 16_384, 8_192, 4_096, 2_048, 1_024, 512).filter { trainedContext == 0L || it <= trainedContext }
        val best = sizes.firstOrNull(fits) ?: 512
        val mb = { b: Long -> b / 1_000_000 }
        return JSONObject().put("verdict", verdict).put("ok", verdict != "no")
            .put("message", when (verdict) {
                "good" -> "Cabe com folga: precisa de cerca de ${mb(need(context))} MB e há ${mb(available)} MB livres."
                "tight" -> "Vai no limite: precisa de cerca de ${mb(need(context))} MB e há ${mb(available)} MB livres. Feche outros apps${if (best < context) ", use contextSize $best" else ""} ou escolha uma versão menor."
                else -> "Não cabe neste aparelho: precisa de cerca de ${mb(need(512))} MB de ${mb(total)} MB no total. Escolha uma versão menor ou mais comprimida (Q4_K_M)."
            })
            .put("needBytes", need(context)).put("availableBytes", available).put("cacheBytes", cacheBytes(context)).put("fileBytes", fileBytes)
            .put("contextSize", minOf(best, maxOf(context, 512))).put("maxContextSize", best).put("trainedContext", trainedContext)
            .put("name", (values["general.name"] as? String ?: "").take(120)).put("architecture", architecture.take(40)).put("quantization", TYPES[(values["general.file_type"] as? Number)?.toInt()] ?: JSONObject.NULL)
            .put("layers", layers).put("hasChatTemplate", values.containsKey("tokenizer.chat_template"))
            .put("embeddings", architecture in setOf("bert", "nomic-bert", "jina-bert-v2", "modern-bert", "gemma-embedding") || (values["$architecture.pooling_type"] as? Number)?.toInt() in 1..4)
    }

    companion object {
        private const val MAX_KV = 10_000L
        private const val MAX_ARRAY = 5_000_000L
        private val TYPES = mapOf(0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 7 to "Q8_0", 8 to "Q5_0", 9 to "Q5_1", 10 to "Q2_K", 11 to "Q3_K_S", 12 to "Q3_K_M", 13 to "Q3_K_L", 14 to "Q4_K_S", 15 to "Q4_K_M", 16 to "Q5_K_S", 17 to "Q5_K_M", 18 to "Q6_K", 19 to "IQ2_XXS", 24 to "IQ1_S", 25 to "IQ4_NL", 26 to "IQ3_S", 27 to "IQ3_M", 30 to "IQ4_XS", 32 to "BF16")

        fun read(file: File): GgufInfo = DataInputStream(BufferedInputStream(FileInputStream(file), 256 * 1024)).use { d ->
            fun u32() = Integer.reverseBytes(d.readInt()).toLong() and 0xffffffffL
            fun u64() = java.lang.Long.reverseBytes(d.readLong()).also { if (it < 0) throw IOException("número fora do limite") }
            fun skip(n: Long) { var left = n; while (left > 0) { val s = d.skip(left); if (s > 0) left -= s else { if (d.read() < 0) throw EOFException(); left-- } } }
            fun text(keep: Boolean): String {
                val n = u64()
                if (n > 16_000_000) throw IOException("texto longo demais")
                if (!keep || n > 65_536) { skip(n); return "" }
                return String(ByteArray(n.toInt()).also { d.readFully(it) }, Charsets.UTF_8)
            }
            fun size(type: Long) = when (type) { 0L, 1L, 7L -> 1L; 2L, 3L -> 2L; 4L, 5L, 6L -> 4L; 10L, 11L, 12L -> 8L; else -> throw IOException("tipo desconhecido") }
            fun value(type: Long): Any = when (type) {
                0L, 7L -> d.readUnsignedByte(); 1L -> d.readByte().toInt()
                2L -> java.lang.Short.reverseBytes(d.readShort()).toInt() and 0xffff; 3L -> java.lang.Short.reverseBytes(d.readShort()).toInt()
                4L -> u32(); 5L -> Integer.reverseBytes(d.readInt()); 6L -> java.lang.Float.intBitsToFloat(Integer.reverseBytes(d.readInt()))
                8L -> text(true); 10L, 11L -> java.lang.Long.reverseBytes(d.readLong()); 12L -> java.lang.Double.longBitsToDouble(java.lang.Long.reverseBytes(d.readLong()))
                else -> throw IOException("tipo desconhecido")
            }
            if (ByteArray(4).also { d.readFully(it) }.decodeToString() != "GGUF") throw IOException("não é GGUF")
            if (u32() !in 2L..3L) throw IOException("versão de GGUF não suportada")
            val tensors = u64()
            val count = u64()
            if (count > MAX_KV) throw IOException("cabeçalho grande demais")
            val out = HashMap<String, Any>()
            repeat(count.toInt()) {
                val key = text(true)
                val type = u32()
                if (type == 9L) {
                    val item = u32(); val n = u64()
                    if (n > MAX_ARRAY) throw IOException("lista grande demais")
                    // de uma lista por camada (atenção variável) fica o maior valor; o resto só é pulado
                    if (item == 8L) repeat(n.toInt()) { text(false) }
                    else if (item in 4L..5L && n <= 4096) { var max = 0L; repeat(n.toInt()) { max = maxOf(max, (value(item) as Number).toLong()) }; out[key] = max }
                    else skip(n * size(item))
                } else out[key] = value(type)
            }
            GgufInfo(out, tensors)
        }
    }
}
