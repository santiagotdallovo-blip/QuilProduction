package com.santiovox.quilproduction

import com.santiovox.quilproduction.accounts.OAuthCore
import com.santiovox.quilproduction.accounts.OAuthException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.URI
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class OAuthCoreTest {
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private fun u(b: ByteArray) = b64.encodeToString(b)
    private fun mag(x: BigInteger) = x.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()

    @Test
    fun pkceMatchesRfc7636AppendixB() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", OAuthCore.pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val v = OAuthCore.pkceVerifier()
        assertTrue(v.length in 43..128 && v.matches(Regex("[A-Za-z0-9_-]+")))
        assertFalse(OAuthCore.randomToken() == OAuthCore.randomToken())
    }

    private val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val rsaJwk = (rsa.public as RSAPublicKey).let { JSONObject().put("kty", "RSA").put("kid", "k1").put("alg", "RS256").put("n", u(mag(it.modulus))).put("e", u(mag(it.publicExponent))) }

    private fun rs256(claims: JSONObject, header: JSONObject = JSONObject().put("alg", "RS256").put("kid", "k1"), key: java.security.PrivateKey = rsa.private): String {
        val input = "${u(header.toString().toByteArray())}.${u(claims.toString().toByteArray())}"
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(input.toByteArray()) }.sign()
        return "$input.${u(sig)}"
    }

    private fun claims(now: Long) = JSONObject().put("iss", "https://emissor.test").put("aud", "cliente").put("sub", "s1")
        .put("exp", now + 600).put("iat", now).put("nonce", "n1")

    private fun code(block: () -> Unit) = try { block(); "ok" } catch (e: OAuthException) { e.code }

    @Test
    fun idTokenSignatureIsCheckedAgainstTheJwks() {
        val now = System.currentTimeMillis() / 1000
        val jwks = JSONObject().put("keys", JSONArray().put(rsaJwk))
        assertEquals("ok", code { OAuthCore.verifySignature(OAuthCore.parseJwt(rs256(claims(now))), jwks) })
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertEquals("bad_signature", code { OAuthCore.verifySignature(OAuthCore.parseJwt(rs256(claims(now), key = other.private)), jwks) })
        // "alg": "none" e HMAC são recusados (ataques clássicos)
        val none = "${u("{\"alg\":\"none\"}".toByteArray())}.${u(claims(now).toString().toByteArray())}."
        assertEquals("bad_signature", code { OAuthCore.verifySignature(OAuthCore.parseJwt(none), jwks) })
        assertEquals("bad_signature", code { OAuthCore.verifySignature(OAuthCore.parseJwt(rs256(claims(now), JSONObject().put("alg", "HS256").put("kid", "k1"))), jwks) })
        // kid que o emissor não publica
        assertEquals("bad_signature", code { OAuthCore.verifySignature(OAuthCore.parseJwt(rs256(claims(now), JSONObject().put("alg", "RS256").put("kid", "k9"))), jwks) })
        // conteúdo trocado depois de assinado
        val good = rs256(claims(now)).split('.')
        val tampered = "${good[0]}.${u(claims(now).put("sub", "outro").toString().toByteArray())}.${good[2]}"
        assertEquals("bad_signature", code { OAuthCore.verifySignature(OAuthCore.parseJwt(tampered), jwks) })
        assertEquals("bad_id_token", code { OAuthCore.parseJwt("só.duas") })
    }

    @Test
    fun es256SignaturesAreAccepted() {
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(java.security.spec.ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pub = ec.public as ECPublicKey
        fun fixed(x: BigInteger) = mag(x).let { ByteArray(32 - it.size) + it }
        val jwk = JSONObject().put("kty", "EC").put("crv", "P-256").put("kid", "e1").put("x", u(fixed(pub.w.affineX))).put("y", u(fixed(pub.w.affineY)))
        val input = "${u("{\"alg\":\"ES256\",\"kid\":\"e1\"}".toByteArray())}.${u("{\"sub\":\"x\"}".toByteArray())}"
        val der = Signature.getInstance("SHA256withECDSA").apply { initSign(ec.private); update(input.toByteArray()) }.sign()
        // DER -> r||s de 32 bytes cada (formato JOSE)
        var i = 2
        if (der[1].toInt() and 0x80 != 0) i++
        val rLen = der[i + 1].toInt(); val r = der.copyOfRange(i + 2, i + 2 + rLen); i += 2 + rLen
        val sLen = der[i + 1].toInt(); val s = der.copyOfRange(i + 2, i + 2 + sLen)
        val jose = fixed(BigInteger(1, r)) + fixed(BigInteger(1, s))
        assertEquals("ok", code { OAuthCore.verifySignature(OAuthCore.parseJwt("$input.${u(jose)}"), JSONObject().put("keys", JSONArray().put(jwk))) })
    }

    @Test
    fun claimsFollowOidcCore() {
        val now = 1_800_000_000L
        val ok = claims(now)
        assertEquals("ok", code { OAuthCore.checkClaims(ok, "https://emissor.test", "cliente", "n1", now) })
        assertEquals("bad_issuer", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("iss", "https://outro"), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("bad_audience", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("aud", "x"), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("bad_audience", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("aud", JSONArray(listOf("cliente", "x"))), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("ok", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("aud", JSONArray(listOf("cliente", "x"))).put("azp", "cliente"), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("expired", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("exp", now - 3600), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("bad_iat", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("iat", now + 3600), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("bad_nonce", code { OAuthCore.checkClaims(ok, "https://emissor.test", "cliente", "n2", now) })
        assertEquals("bad_audience", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("azp", "outro"), "https://emissor.test", "cliente", "n1", now) })
        assertEquals("bad_iat", code { OAuthCore.checkClaims(JSONObject(ok.toString()).put("nbf", now + 3600), "https://emissor.test", "cliente", "n1", now) })
    }

    @Test
    fun redirectsHostsAndScopes() {
        assertTrue(OAuthCore.sameRedirect(URI("com.app:/oauth2redirect?code=1&state=2"), URI("com.app:/oauth2redirect")))
        assertFalse(OAuthCore.sameRedirect(URI("com.app:/outro?code=1"), URI("com.app:/oauth2redirect")))
        assertFalse(OAuthCore.sameRedirect(URI("com.evil:/oauth2redirect"), URI("com.app:/oauth2redirect")))
        assertTrue(OAuthCore.hostAllowed("www.googleapis.com", listOf(".googleapis.com")))
        assertTrue(OAuthCore.hostAllowed("googleapis.com", listOf(".googleapis.com")))
        assertFalse(OAuthCore.hostAllowed("googleapis.com.evil.net", listOf(".googleapis.com")))
        assertFalse(OAuthCore.hostAllowed("evilgoogleapis.com", listOf(".googleapis.com")))
        assertFalse(OAuthCore.hostAllowed("api.example.com", listOf("example.com")))
        assertTrue(OAuthCore.scopesWithin(listOf("a"), listOf("a", "b")))
        assertFalse(OAuthCore.scopesWithin(listOf("a", "c"), listOf("a", "b")))
    }

    @Test
    fun apiHostsMustBeSpecific() {
        val g = com.santiovox.quilproduction.accounts.OAuthGateway
        assertTrue(g.validApiHost("api.github.com", false))
        assertTrue(g.validApiHost(".googleapis.com", false))
        assertTrue(g.validApiHost(".example.com", false))
        for (bad in listOf("", ".", ".com", ".co.uk", "com", "a_b.evil.tld", "-x.com", "1.2.3.4", "localhost", "api.github.com.")) assertFalse("aceitou \"$bad\"", g.validApiHost(bad, false))
        assertTrue(g.validApiHost("10.0.2.2", true))
        assertFalse("loopback nunca", g.validApiHost("127.0.0.1", true))
        assertFalse(g.validApiHost(".10.0.2.2", true))
        assertEquals("ab", g.clean("a\nb\u2028"))
    }
}