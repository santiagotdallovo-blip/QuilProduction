package com.santiovox.quilproduction.runtime

import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * `Quil.crypto`: o que a página não consegue com WebCrypto — chaves no Android Keystore (não exportáveis, opcionalmente
 * exigindo biometria/senha do aparelho) e hash de arquivos grandes. SHA, HMAC, AES, RSA e ECDSA em memória continuam
 * disponíveis pela `crypto.subtle` padrão do navegador.
 */
object CryptoModule {
    private const val MAX_DATA = 700 * 1024
    private val HASHES = mapOf("SHA-256" to "SHA-256", "SHA-1" to "SHA-1", "SHA-512" to "SHA-512", "SHA-384" to "SHA-384", "MD5" to "MD5")

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun data(p: JSONObject, key: String, required: Boolean = true): ByteArray? {
        if (!p.has(key) || p.isNull(key)) {
            if (required) throw BridgeException("bad_args", "Falta o campo $key")
            return null
        }
        val s = p.optString(key)
        if (s.length > MAX_DATA * 4 / 3 + 8) throw BridgeException("too_large", "Dados grandes demais para uma operação (máx. ${MAX_DATA / 1024} KB)")
        return try { Base64.decode(s, Base64.DEFAULT) } catch (_: IllegalArgumentException) { throw BridgeException("bad_args", "$key não é base64") }
    }

    private fun alias(ctx: BridgeContext, p: JSONObject) = AppKeys.userAlias(ctx.app.id, p.optString("alias", ""))

    /** Executa fora da thread principal e traduz os erros do Keystore. */
    private suspend fun <T> keystore(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: UserNotAuthenticatedException) {
            throw BridgeException("auth_required", "Esta chave exige autenticação recente: chame Quil.auth.confirm() e tente de novo")
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            throw BridgeException("key_invalidated", "A chave foi invalidada (a biometria ou o bloqueio do aparelho mudou)")
        } catch (e: GeneralSecurityException) {
            if (e.cause is UserNotAuthenticatedException) throw BridgeException("auth_required", "Esta chave exige autenticação recente: chame Quil.auth.confirm()")
            throw BridgeException("crypto_error", e.message?.take(160) ?: e.javaClass.simpleName)
        }
    }

    private fun oaep() = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    private fun pss() = PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1)

    private fun publicOf(s: KeyStore, alias: String): PublicKey =
        s.getCertificate(alias)?.publicKey ?: throw BridgeException("no_public_key", "Chaves simétricas (aes, hmac) não têm parte pública")

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["crypto.createKey"] = BridgeMethod { ctx, p ->
            val a = alias(ctx, p)
            val type = p.optString("type", "aes")
            val auth = p.optBoolean("auth", false)
            keystore {
                if (AppKeys.exists(a) && !p.optBoolean("overwrite", false)) throw BridgeException("exists", "Já existe uma chave com este alias")
                if (AppKeys.aliasesOf(ctx.app.id).size >= 100 && !AppKeys.exists(a)) throw BridgeException("limit_reached", "Máximo de 100 chaves por app")
                try {
                    AppKeys.create(a, type, auth)
                } catch (e: java.security.ProviderException) {
                    throw BridgeException("crypto_error", "O Keystore deste aparelho recusou a chave: ${e.message?.take(120)}")
                } catch (e: IllegalStateException) {
                    throw BridgeException("auth_unavailable", "Chave com autenticação exige bloqueio de tela configurado no aparelho")
                }
            }
            ctx.audit("crypto", "createKey ${p.optString("alias")} ($type${if (auth) ", auth" else ""})")
            JSONObject().put("alias", p.optString("alias")).put("type", type).put("auth", auth)
        }

        m["crypto.listKeys"] = BridgeMethod { ctx, _ ->
            val list = keystore {
                val s = AppKeys.store()
                AppKeys.aliasesOf(ctx.app.id).map { short ->
                    val full = AppKeys.userAlias(ctx.app.id, short)
                    JSONObject().put("alias", short).put("type", AppKeys.typeOf(s, full)).put("auth", AppKeys.requiresAuth(s, full))
                }
            }
            JSONObject().put("keys", JSONArray(list))
        }

        m["crypto.deleteKey"] = BridgeMethod { ctx, p ->
            val a = alias(ctx, p)
            val existed = keystore { AppKeys.exists(a).also { AppKeys.delete(a) } }
            ctx.audit("crypto", "deleteKey ${p.optString("alias")}")
            JSONObject().put("deleted", existed)
        }

        m["crypto.publicKey"] = BridgeMethod { ctx, p ->
            val a = alias(ctx, p)
            val key = keystore { publicOf(AppKeys.store(), a) }
            val spki = b64(key.encoded)
            val pem = "-----BEGIN PUBLIC KEY-----\n" + spki.chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"
            JSONObject().put("spki", spki).put("pem", pem).put("algorithm", key.algorithm)
        }

        m["crypto.encrypt"] = BridgeMethod { ctx, p ->
            val a = alias(ctx, p)
            val plain = data(p, "data")!!
            val aad = data(p, "aad", required = false)
            keystore {
                val s = AppKeys.store()
                when (val type = AppKeys.typeOf(s, a)) {
                    "aes" -> {
                        val c = Cipher.getInstance("AES/GCM/NoPadding")
                        c.init(Cipher.ENCRYPT_MODE, s.getKey(a, null) as SecretKey)
                        aad?.let { c.updateAAD(it) }
                        val out = c.whole(plain)
                        JSONObject().put("algorithm", "AES-GCM").put("iv", b64(c.iv)).put("data", b64(out))
                    }
                    "rsa" -> {
                        val c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
                        c.init(Cipher.ENCRYPT_MODE, publicOf(s, a), oaep())
                        if (plain.size > 190) throw BridgeException("too_large", "RSA-OAEP cifra no máximo 190 bytes; use AES para dados maiores")
                        JSONObject().put("algorithm", "RSA-OAEP").put("data", b64(c.doFinal(plain)))
                    }
                    else -> throw BridgeException("bad_key_type", "Chave $type não cifra")
                }
            }
        }

        m["crypto.decrypt"] = BridgeMethod { ctx, p ->
            val a = alias(ctx, p)
            val input = data(p, "data")!!
            val iv = data(p, "iv", required = false)
            val aad = data(p, "aad", required = false)
            val out = keystore {
                val s = AppKeys.store()
                when (val type = AppKeys.typeOf(s, a)) {
                    "aes" -> {
                        if (iv == null) throw BridgeException("bad_args", "AES-GCM precisa do iv devolvido por encrypt")
                        val c = Cipher.getInstance("AES/GCM/NoPadding")
                        c.init(Cipher.DECRYPT_MODE, s.getKey(a, null) as SecretKey, GCMParameterSpec(128, iv))
                        aad?.let { c.updateAAD(it) }
                        try { c.whole(input) } catch (_: javax.crypto.AEADBadTagException) { throw BridgeException("bad_data", "Dados alterados, chave, iv ou aad errados") }
                    }
                    "rsa" -> {
                        val c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
                        c.init(Cipher.DECRYPT_MODE, s.getKey(a, null) as PrivateKey, oaep())
                        c.doFinal(input)
                    }
                    else -> throw BridgeException("bad_key_type", "Chave $type não decifra")
                }
            }
            JSONObject().put("data", b64(out))
        }

        m["crypto.sign"] = BridgeMethod { ctx, p ->
            val a = alias(ctx, p)
            val input = data(p, "data")!!
            keystore {
                val s = AppKeys.store()
                when (val type = AppKeys.typeOf(s, a)) {
                    "hmac" -> {
                        val mac = Mac.getInstance("HmacSHA256").apply { init(s.getKey(a, null)) }
                        JSONObject().put("algorithm", "HMAC-SHA256").put("signature", b64(mac.whole(input)))
                    }
                    "ec" -> {
                        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(s.getKey(a, null) as PrivateKey); feed(input) }
                        JSONObject().put("algorithm", "ECDSA-SHA256 (DER)").put("signature", b64(sig.sign()))
                    }
                    "rsa" -> {
                        val sig = Signature.getInstance("SHA256withRSA/PSS").apply { setParameter(pss()); initSign(s.getKey(a, null) as PrivateKey); feed(input) }
                        JSONObject().put("algorithm", "RSA-PSS-SHA256").put("signature", b64(sig.sign()))
                    }
                    else -> throw BridgeException("bad_key_type", "Chave $type não assina")
                }
            }
        }

        // Verifica com uma chave do app (alias) ou com uma chave pública externa (spki base64 + type ec|rsa).
        m["crypto.verify"] = BridgeMethod { ctx, p ->
            val input = data(p, "data")!!
            val signature = data(p, "signature")!!
            val external = data(p, "publicKey", required = false)
            val valid = keystore {
                if (external != null) {
                    val type = p.optString("type", "ec")
                    val key = try {
                        KeyFactory.getInstance(if (type == "rsa") "RSA" else "EC").generatePublic(X509EncodedKeySpec(external))
                    } catch (e: java.security.spec.InvalidKeySpecException) {
                        throw BridgeException("bad_args", "publicKey não é uma chave pública SPKI válida")
                    }
                    verifySignature(if (type == "rsa") "rsa" else "ec", key, input, signature)
                } else {
                    val a = alias(ctx, p)
                    val s = AppKeys.store()
                    val type = AppKeys.typeOf(s, a)
                    if (type == "hmac") {
                        val mac = Mac.getInstance("HmacSHA256").apply { init(s.getKey(a, null)) }
                        MessageDigest.isEqual(mac.whole(input), signature)
                    } else {
                        verifySignature(type, publicOf(s, a), input, signature)
                    }
                }
            }
            JSONObject().put("valid", valid)
        }

        m["crypto.hashFile"] = BridgeMethod { ctx, p ->
            val algorithm = HASHES[p.optString("algorithm", "SHA-256").uppercase()] ?: throw BridgeException("bad_args", "Algoritmo: SHA-256, SHA-1, SHA-384, SHA-512 ou MD5")
            val file = FsModule.resolve(ctx, p)
            withContext(Dispatchers.IO) {
                if (!file.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                JSONObject().put("algorithm", algorithm).put("hex", hashFile(file, algorithm)).put("size", file.length())
            }
        }
    }

    private fun verifySignature(type: String, key: PublicKey, input: ByteArray, signature: ByteArray): Boolean {
        val sig = Signature.getInstance(if (type == "rsa") "SHA256withRSA/PSS" else "SHA256withECDSA")
        if (type == "rsa") sig.setParameter(pss())
        sig.initVerify(key)
        sig.update(input)
        return try { sig.verify(signature) } catch (_: java.security.SignatureException) { false }
    }

    fun hashFile(file: File, algorithm: String): String {
        val d = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}
