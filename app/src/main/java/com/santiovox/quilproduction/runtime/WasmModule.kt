package com.santiovox.quilproduction.runtime

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * `Quil.wasm`: WebAssembly (com WASI) e JavaScript num processo isolado, com limites de tempo e memória. O programa só
 * recebe os arquivos que o app passar e devolve os que escrever; não há rede.
 */
object WasmModule {
    private const val MAX_FILES = 256
    private const val MAX_INPUT_BYTES = 128L * 1024 * 1024

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["wasm.status"] = BridgeMethod { ctx, _ -> IsolateRunner.engine(ctx.services.context).let { JSONObject().put("supported", it != null).put("engine", it ?: JSONObject.NULL) } }

        m["wasm.run"] = BridgeMethod { ctx, p ->
            var total = 0L
            fun count(n: Int) {
                total += n
                if (total > MAX_INPUT_BYTES) throw BridgeException("too_large", "Entrada maior que 128 MB")
            }
            // Cada entrada é {b64} (dados da página) ou {path} (arquivo privado ou do armazenamento, com a permissão).
            suspend fun bytes(o: JSONObject): ByteArray {
                val data = if (o.has("path")) {
                    val f = FsModule.resolve(ctx, o)
                    withContext(Dispatchers.IO) {
                        if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado: ${o.optString("path").take(100)}")
                        if (f.length() > MAX_INPUT_BYTES) throw BridgeException("too_large", "Arquivo grande demais")
                        f.readBytes()
                    }
                } else Base64.decode(o.optString("b64", ""), Base64.DEFAULT)
                count(data.size)
                return data
            }
            val module = bytes(p.optJSONObject("module") ?: throw BridgeException("bad_args", "Informe module"))
            val files = LinkedHashMap<String, ByteArray>()
            p.optJSONObject("files")?.let { all ->
                if (all.length() > MAX_FILES) throw BridgeException("too_large", "Arquivos demais")
                for (name in all.keys()) {
                    if (name.isEmpty() || name.length > 512 || name.startsWith("/") || name.split('/').any { it == ".." || it.isEmpty() }) {
                        throw BridgeException("bad_path", "Nome de arquivo virtual inválido: ${name.take(100)}")
                    }
                    files[name] = bytes(all.getJSONObject(name))
                }
            }
            val args = p.optJSONArray("args")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val env = LinkedHashMap<String, String>()
            p.optJSONObject("env")?.let { e -> e.keys().forEach { env[it] = e.optString(it) } }
            val stdin = p.optJSONObject("stdin")?.let { bytes(it) }
            IsolateRunner.run(
                ctx.services.context,
                IsolateRequest(
                    wasm = module, args = args, env = env, files = files, stdin = stdin,
                    fn = p.optString("fn", "").takeIf { it.isNotEmpty() }, fnArgs = p.optJSONArray("fnArgs"),
                    timeoutMs = p.optLong("timeout", 30_000), memoryMb = p.optInt("memoryMb", 128),
                ),
            )
        }

        m["wasm.script"] = BridgeMethod { ctx, p ->
            val code = p.optString("code", "")
            if (code.isBlank()) throw BridgeException("bad_args", "Informe o código")
            IsolateRunner.run(
                ctx.services.context,
                IsolateRequest(
                    script = code, input = p.opt("input"),
                    timeoutMs = p.optLong("timeout", 30_000), memoryMb = p.optInt("memoryMb", 128),
                ),
            )
        }
    }
}
