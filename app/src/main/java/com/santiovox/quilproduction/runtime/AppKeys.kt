package com.santiovox.quilproduction.runtime

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.security.auth.x500.X500Principal

/**
 * No Android 9, o Keystore corta sem avisar o que passa de 128 KB numa chamada só: 200 mil bytes cifrados viravam 69 mil, e o resto sumia (medido em
 * 24/12/2026). Em pedaços o resultado é o mesmo, byte a byte, em todas as versões. Toda cifra, código ou assinatura com chave do Keystore passa por aqui.
 */
internal fun Cipher.whole(data: ByteArray): ByteArray {
    val out = java.io.ByteArrayOutputStream(data.size + 32)
    parts(data) { at, n -> update(data, at, n)?.let { out.write(it) } }
    doFinal()?.let { out.write(it) }
    return out.toByteArray()
}
internal fun Mac.whole(data: ByteArray): ByteArray { parts(data) { at, n -> update(data, at, n) }; return doFinal() }
internal fun Signature.feed(data: ByteArray) = parts(data) { at, n -> update(data, at, n) }
private inline fun parts(data: ByteArray, f: (Int, Int) -> Unit) { var at = 0; while (at < data.size) { val n = minOf(16_384, data.size - at); f(at, n); at += n } }

/**
 * Chaves do Android Keystore de cada app. Ficam no hardware/TEE quando o aparelho tem, não podem ser exportadas e
 * somem com o app. O nome no Keystore sempre começa com `quil.<appId>.`, e só o Kotlin monta esse prefixo: um app não
 * alcança as chaves de outro.
 */
object AppKeys {
    private const val STORE = "AndroidKeyStore"
    private val ALIAS = Regex("[A-Za-z0-9._-]{1,64}")

    fun prefix(appId: String) = "quil.$appId."
    fun userAlias(appId: String, alias: String): String {
        if (!ALIAS.matches(alias)) throw BridgeException("bad_alias", "alias: letras, números, ponto, _ e - (até 64)")
        return "${prefix(appId)}k.$alias"
    }
    fun secretsAlias(appId: String) = "${prefix(appId)}secrets"
    fun tlsAlias(appId: String) = "${prefix(appId)}tls"

    fun store(): KeyStore = KeyStore.getInstance(STORE).apply { load(null) }

    fun exists(alias: String) = store().containsAlias(alias)

    fun delete(alias: String) {
        val s = store()
        if (s.containsAlias(alias)) s.deleteEntry(alias)
    }

    fun deleteAll(appId: String) {
        val s = store()
        val p = prefix(appId)
        s.aliases().toList().filter { it.startsWith(p) }.forEach { s.deleteEntry(it) }
    }

    fun aliasesOf(appId: String): List<String> {
        val p = "${prefix(appId)}k."
        return store().aliases().toList().filter { it.startsWith(p) }.map { it.removePrefix(p) }.sorted()
    }

    private fun KeyGenParameterSpec.Builder.userAuth(required: Boolean): KeyGenParameterSpec.Builder {
        if (!required) return this
        setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) {
            setUserAuthenticationParameters(30, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            setUserAuthenticationValidityDurationSeconds(30)
        }
        return this
    }

    /** type: aes | hmac | ec | rsa. */
    fun create(alias: String, type: String, auth: Boolean) {
        when (type) {
            "aes" -> KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
                init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256).userAuth(auth).build(),
                )
            }.generateKey()
            "hmac" -> KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, STORE).apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY).userAuth(auth).build())
            }.generateKey()
            "ec" -> KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                initialize(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                        .userAuth(auth).build(),
                )
            }.generateKeyPair()
            "rsa" -> KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, STORE).apply {
                initialize(
                    KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                        .userAuth(auth).build(),
                )
            }.generateKeyPair()
            else -> throw BridgeException("bad_args", "type: aes, hmac, ec ou rsa")
        }
    }

    /** "aes" | "hmac" | "ec" | "rsa" */
    fun typeOf(s: KeyStore, alias: String): String {
        val key = s.getKey(alias, null) ?: throw BridgeException("not_found", "Chave não encontrada")
        return when {
            key is PrivateKey && key.algorithm.equals("EC", true) -> "ec"
            key is PrivateKey -> "rsa"
            key.algorithm.equals("AES", true) -> "aes"
            else -> "hmac"
        }
    }

    fun requiresAuth(s: KeyStore, alias: String): Boolean = try {
        val key = s.getKey(alias, null)
        val info = if (key is PrivateKey) {
            KeyFactory.getInstance(key.algorithm, STORE).getKeySpec(key, KeyInfo::class.java)
        } else {
            SecretKeyFactory.getInstance(key.algorithm, STORE).getKeySpec(key as SecretKey, KeyInfo::class.java) as KeyInfo
        }
        info.isUserAuthenticationRequired
    } catch (_: Exception) {
        false
    }

    /** Certificado autoassinado (EC P-256) para o servidor HTTPS do app; criado na primeira vez. */
    fun tlsCertificate(appId: String, appName: String): Pair<String, X509Certificate> {
        val alias = tlsAlias(appId)
        val s = store()
        if (!s.containsAlias(alias)) {
            val now = System.currentTimeMillis()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                initialize(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                        // TLS 1.3 assina o resumo já calculado: precisa de DIGEST_NONE.
                        .setDigests(
                            KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512,
                        )
                        .setCertificateSubject(X500Principal("CN=Quil ${appName.replace(Regex("[^A-Za-z0-9 ]"), "").take(40).ifBlank { "app" }}"))
                        .setCertificateSerialNumber(BigInteger.valueOf(now))
                        .setCertificateNotBefore(Date(now - 86_400_000L))
                        .setCertificateNotAfter(Date(now + 3650L * 86_400_000L))
                        .build(),
                )
            }.generateKeyPair()
        }
        return alias to (store().getCertificate(alias) as X509Certificate)
    }

    fun fingerprint(cert: X509Certificate): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
}
