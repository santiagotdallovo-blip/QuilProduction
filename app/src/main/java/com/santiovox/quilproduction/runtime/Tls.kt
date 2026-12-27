package com.santiovox.quilproduction.runtime

import java.net.Socket
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** TLS para os sockets do app: cliente com verificação de nome (ou certificado fixado) e servidor com a chave do app. */
object Tls {
    fun sha256(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    private fun normalizePin(pin: String): String = pin.replace(":", "").trim().lowercase()

    /** Aceita SOMENTE o certificado cuja impressão SHA-256 é [pin] (equipamentos locais com certificado próprio). */
    private class PinnedTrust(private val pin: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("não é servidor")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("sem certificado")
            if (normalizePin(sha256(leaf)) != pin) throw CertificateException("certificado diferente do fixado")
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** Soquetes que só aceitam o certificado [pin] (o autoteste do servidor do app fala com o próprio certificado dele). */
    fun pinnedFactory(pin: String): javax.net.ssl.SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(PinnedTrust(normalizePin(pin))), null) }.socketFactory

    /**
     * Envolve [socket] (já conectado) em TLS. Sem [pin]: cadeia confiável pelo Android E nome do host conferido.
     * Com [pin]: só aquele certificado.
     */
    fun client(socket: Socket, host: String, port: Int, pin: String?, timeoutMs: Int): SSLSocket {
        val ctx = SSLContext.getInstance("TLS")
        val normalized = pin?.let { normalizePin(it) }
        if (normalized != null && !Regex("[0-9a-f]{64}").matches(normalized)) throw BridgeException("bad_args", "pinnedSha256: 64 hex")
        ctx.init(null, normalized?.let { arrayOf(PinnedTrust(it)) }, null)
        val ssl = ctx.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        if (normalized == null) ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        ssl.soTimeout = timeoutMs
        ssl.startHandshake()
        if (normalized == null && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
            ssl.close()
            throw javax.net.ssl.SSLPeerUnverifiedException("o certificado não é de $host")
        }
        ssl.soTimeout = 0
        return ssl
    }

    /** Fábrica de servidor TLS que usa só a chave [alias] do Android Keystore. */
    fun serverFactory(alias: String): SSLServerSocketFactory {
        val km = object : X509ExtendedKeyManager() {
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
                if (keyType == null || keyType.startsWith("EC")) alias else null
            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? =
                chooseServerAlias(keyType, issuers, null)
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(alias)
            override fun getCertificateChain(a: String?): Array<X509Certificate>? =
                if (a == alias) arrayOf(AppKeys.store().getCertificate(alias) as X509Certificate) else null
            override fun getPrivateKey(a: String?): PrivateKey? = if (a == alias) AppKeys.store().getKey(alias, null) as PrivateKey else null
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(arrayOf(km), null, null)
        return ctx.serverSocketFactory
    }
}
