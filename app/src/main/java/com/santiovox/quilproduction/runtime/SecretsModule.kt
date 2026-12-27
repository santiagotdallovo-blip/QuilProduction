package com.santiovox.quilproduction.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.GeneralSecurityException

/** `Quil.secrets`: ver [SecretVault]. */
object SecretsModule {
    private fun name(p: JSONObject): String {
        val n = p.optString("key", "")
        if (n.isEmpty() || n.length > 128 || n.any { it.code < 32 }) throw BridgeException("bad_args", "key: 1 a 128 caracteres")
        return n
    }

    private suspend fun <T> vault(ctx: BridgeContext, block: (SecretVault) -> T): T = withContext(Dispatchers.IO) {
        try {
            block(SecretVault.of(ctx))
        } catch (e: GeneralSecurityException) {
            throw BridgeException("crypto_error", e.message?.take(160) ?: e.javaClass.simpleName)
        }
    }

    /**
     * Cabeçalhos de um pedido de rede com `{{secret:nome}}` trocados pelo valor, conferindo o destino. Os cabeçalhos
     * trocados são devolvidos em [HttpRequestSpec.secretHeaders] para não seguirem redirecionamento a outra origem.
     */
    suspend fun inject(ctx: BridgeContext, spec: HttpRequestSpec): HttpRequestSpec {
        val used = SecretInjector.namesIn(spec.headers)
        if (used.isEmpty()) return spec
        val url = spec.url.toHttpUrlOrNull() ?: throw BridgeException("bad_url", "URL inválida")
        val headers = vault(ctx) { v -> SecretInjector.expand(spec.headers, url.host, url.isHttps) { n, h -> v.useFor(n, h) } }
        ctx.audit("secrets", "usado em ${url.host} (${used.size} cabeçalho(s))")
        return spec.withHeaders(headers, used)
    }

    /** O mesmo para um mapa de cabeçalhos (WebSocket). */
    suspend fun injectHeaders(ctx: BridgeContext, headers: Map<String, String>, host: String, secure: Boolean): Map<String, String> {
        if (SecretInjector.namesIn(headers).isEmpty()) return headers
        val out = vault(ctx) { v -> SecretInjector.expand(headers, host, secure) { n, h -> v.useFor(n, h) } }
        ctx.audit("secrets", "usado em $host")
        return out
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["secrets.set"] = BridgeMethod { ctx, p ->
            val n = name(p)
            val value = p.optString("value", "")
            if (value.length > SecretVault.MAX_VALUE_CHARS) throw BridgeException("too_large", "Segredo maior que 64 KB")
            val policy = SecretPolicy.parse(p, System.currentTimeMillis())
            vault(ctx) { it.set(n, value, policy) }
            if (!policy.isDefault) ctx.audit("secrets", "gravado com regras (destinos=${policy.hosts.size}, exportável=${policy.exportable}, auth=${policy.auth})")
            JSONObject()
        }
        m["secrets.info"] = BridgeMethod { ctx, p ->
            val n = name(p)
            val info = vault(ctx) { it.info(n) }
            JSONObject().put("info", info ?: JSONObject.NULL)
        }
        m["secrets.get"] = BridgeMethod { ctx, p ->
            val n = name(p)
            val v = vault(ctx) { it.get(n) }
            JSONObject().put("value", v ?: JSONObject.NULL)
        }
        m["secrets.delete"] = BridgeMethod { ctx, p ->
            val n = name(p)
            JSONObject().put("deleted", vault(ctx) { it.delete(n) })
        }
        m["secrets.keys"] = BridgeMethod { ctx, _ -> JSONObject().put("keys", JSONArray(vault(ctx) { it.keys() })) }
        m["secrets.clear"] = BridgeMethod { ctx, _ ->
            vault(ctx) { it.clear() }
            ctx.audit("secrets", "clear")
            JSONObject()
        }
        m["secrets.rotate"] = BridgeMethod { ctx, _ ->
            val n = vault(ctx) { it.rotate() }
            ctx.audit("secrets", "rotate ($n)")
            JSONObject().put("count", n)
        }
    }
}
