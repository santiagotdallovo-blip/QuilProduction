package com.santiovox.quilproduction.accounts

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

class OAuthException(val code: String, message: String) : Exception(message)

/** Partes puras (sem Android) do OAuth 2.0 / OIDC: PKCE, JWT/JWKS e as regras de validação. Testadas na JVM. */
object OAuthCore {
    private val random = SecureRandom()
    private val b64url = Base64.getUrlEncoder().withoutPadding()

    fun randomToken(bytes: Int = 32): String = ByteArray(bytes).also { random.nextBytes(it) }.let { b64url.encodeToString(it) }

    /** RFC 7636: verificador de 43–128 caracteres e desafio S256 = BASE64URL(SHA-256(verificador)). */
    fun pkceVerifier(): String = randomToken(48)

    fun pkceChallenge(verifier: String): String =
        b64url.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun decodeB64Url(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trimEnd('='))

    class Jwt(val header: JSONObject, val claims: JSONObject, val signingInput: ByteArray, val signature: ByteArray)

    fun parseJwt(token: String): Jwt {
        val parts = token.split('.')
        if (parts.size != 3) throw OAuthException("bad_id_token", "id_token não é um JWT assinado (3 partes)")
        return try {
            Jwt(JSONObject(String(decodeB64Url(parts[0]))), JSONObject(String(decodeB64Url(parts[1]))),
                "${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII), decodeB64Url(parts[2]))
        } catch (e: Exception) {
            throw OAuthException("bad_id_token", "id_token ilegível: ${e.message}")
        }
    }

    private fun unsigned(b: ByteArray) = BigInteger(1, b)

    /** Chave pública de um JWK (RSA ou EC P-256). */
    fun publicKey(jwk: JSONObject): PublicKey = when (jwk.optString("kty")) {
        "RSA" -> KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(unsigned(decodeB64Url(jwk.getString("n"))), unsigned(decodeB64Url(jwk.getString("e")))))
        "EC" -> {
            if (jwk.optString("crv") != "P-256") throw OAuthException("bad_jwks", "curva EC não suportada: ${jwk.optString("crv")}")
            val params = java.security.AlgorithmParameters.getInstance("EC").apply { init(java.security.spec.ECGenParameterSpec("secp256r1")) }
                .getParameterSpec(ECParameterSpec::class.java)
            KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(unsigned(decodeB64Url(jwk.getString("x"))), unsigned(decodeB64Url(jwk.getString("y")))), params))
        }
        else -> throw OAuthException("bad_jwks", "tipo de chave não suportado: ${jwk.optString("kty")}")
    }

    /** ES256 no JWT é r||s (64 bytes); o Java quer DER. */
    private fun joseToDer(sig: ByteArray): ByteArray {
        if (sig.size != 64) throw OAuthException("bad_signature", "assinatura ES256 com tamanho inválido")
        fun int(b: ByteArray): ByteArray {
            var v = b.dropWhile { it == 0.toByte() }.toByteArray()
            if (v.isEmpty()) v = byteArrayOf(0)
            if (v[0].toInt() and 0x80 != 0) v = byteArrayOf(0) + v
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val body = int(sig.copyOfRange(0, 32)) + int(sig.copyOfRange(32, 64))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    /** Confere a assinatura com a chave do JWKS indicada por "kid". Só RS256 e ES256 (nunca "none" nem HMAC). */
    fun verifySignature(jwt: Jwt, jwks: JSONObject) {
        val alg = jwt.header.optString("alg")
        if (alg != "RS256" && alg != "ES256") throw OAuthException("bad_signature", "algoritmo recusado: \"$alg\" (aceitos: RS256, ES256)")
        val keys = jwks.optJSONArray("keys") ?: JSONArray()
        val kid = jwt.header.optString("kid", "")
        val candidates = (0 until keys.length()).map { keys.getJSONObject(it) }
            .filter { (kid.isEmpty() || it.optString("kid") == kid) && it.optString("use", "sig") == "sig" }
            .filter { k -> keyMatches(k, alg) }
        if (candidates.isEmpty()) throw OAuthException("bad_signature", "nenhuma chave do emissor corresponde ao kid \"$kid\"")
        val ok = candidates.any { k ->
            runCatching {
                val s = Signature.getInstance(if (alg == "RS256") "SHA256withRSA" else "SHA256withECDSA")
                s.initVerify(publicKey(k))
                s.update(jwt.signingInput)
                s.verify(if (alg == "ES256") joseToDer(jwt.signature) else jwt.signature)
            }.getOrDefault(false)
        }
        if (!ok) throw OAuthException("bad_signature", "assinatura do id_token inválida")
    }

    private fun keyMatches(k: JSONObject, alg: String) = when (alg) {
        "RS256" -> k.optString("kty") == "RSA" && k.optString("alg", "RS256") == "RS256"
        else -> k.optString("kty") == "EC" && k.optString("alg", "ES256") == "ES256"
    }

    /** OIDC Core §3.1.3.7: emissor, audiência (e azp), validade, emissão e nonce. [now] em segundos. */
    fun checkClaims(claims: JSONObject, issuer: String, clientId: String, nonce: String, now: Long, skew: Long = 120) {
        if (claims.optString("iss") != issuer) throw OAuthException("bad_issuer", "emissor \"${claims.optString("iss")}\" diferente do esperado \"$issuer\"")
        val aud = claims.opt("aud")
        val audiences = when (aud) {
            is String -> listOf(aud)
            is JSONArray -> (0 until aud.length()).map { aud.optString(it) }
            else -> emptyList()
        }
        if (clientId !in audiences) throw OAuthException("bad_audience", "o id_token não foi emitido para este cliente")
        if (audiences.size > 1 && claims.optString("azp") != clientId) throw OAuthException("bad_audience", "várias audiências sem azp deste cliente")
        // azp presente tem de ser este cliente mesmo com uma audiência só
        if (claims.has("azp") && claims.optString("azp") != clientId) throw OAuthException("bad_audience", "azp de outro cliente")
        val exp = claims.optLong("exp", 0)
        if (exp == 0L || now > exp + skew) throw OAuthException("expired", "id_token expirado")
        val iat = claims.optLong("iat", 0)
        if (iat > now + skew) throw OAuthException("bad_iat", "id_token emitido no futuro")
        if (iat != 0L && iat < now - 86_400) throw OAuthException("bad_iat", "id_token antigo demais")
        val nbf = claims.optLong("nbf", 0)
        if (nbf != 0L && nbf > now + skew) throw OAuthException("bad_iat", "id_token ainda não é válido (nbf)")
        if (claims.optString("nonce") != nonce) throw OAuthException("bad_nonce", "nonce do id_token não confere")
    }

    /** O redirecionamento recebido precisa ser exatamente o URI de retorno registrado (esquema, autoridade e caminho). */
    fun sameRedirect(received: java.net.URI, expected: java.net.URI): Boolean =
        received.scheme.equals(expected.scheme, ignoreCase = true) &&
            (received.rawAuthority ?: "") == (expected.rawAuthority ?: "") &&
            (received.rawPath ?: "") == (expected.rawPath ?: "")

    /** Host de API permitido: igual ou subdomínio de uma entrada começando com ponto (".googleapis.com"). */
    fun hostAllowed(host: String, allowed: List<String>): Boolean {
        val h = host.lowercase().trimEnd('.')
        return allowed.any { a ->
            val e = a.lowercase()
            if (e.startsWith(".")) h.endsWith(e) || h == e.removePrefix(".") else h == e
        }
    }

    /** Escopos pedidos por um app precisam estar dentro do que a conta concedeu. */
    fun scopesWithin(requested: Collection<String>, granted: Collection<String>) = granted.toSet().containsAll(requested)
}
