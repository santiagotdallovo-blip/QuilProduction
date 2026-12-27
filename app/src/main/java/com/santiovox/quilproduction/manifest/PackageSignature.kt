package com.santiovox.quilproduction.manifest

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import com.santiovox.quilproduction.runtime.files

sealed interface SignatureResult {
    data object Unsigned : SignatureResult
    /** [fingerprint] = SHA-256 da chave pública do desenvolvedor. */
    data class Valid(val fingerprint: String) : SignatureResult
    data class Invalid(val reason: String) : SignatureResult
}

/**
 * Assinatura opcional de pacotes `.quil` (arquivo `quil.sig.json`, ver skill/scripts/sign.mjs). Garante que todos os
 * arquivos são os que o dono da chave assinou. Não prova QUEM é o dono: o que importa é a chave ser a mesma entre
 * atualizações (o Quil avisa quando muda).
 *
 * Texto assinado (SHA256withECDSA, P-256): `quil-sig-v1\n<id>\n<version>\n` + para cada arquivo em ordem de caminho
 * (UTF-8, separador "/"): `<caminho>\n<sha256 hex>\n`.
 */
object PackageSignature {
    const val FILE = "quil.sig.json"

    fun payload(id: String, version: String, files: Map<String, String>): ByteArray {
        val sb = StringBuilder("quil-sig-v1\n").append(id).append('\n').append(version).append('\n')
        files.toSortedMap().forEach { (path, hash) -> sb.append(path).append('\n').append(hash).append('\n') }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    fun fingerprint(spki: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(spki).joinToString(":") { "%02X".format(it) }

    /** Confere a assinatura de um pacote JÁ EXTRAÍDO em [root], para o manifesto [id]/[version]. */
    fun verify(root: File, id: String, version: String): SignatureResult {
        val sigFile = File(root, FILE)
        if (!sigFile.isFile) return SignatureResult.Unsigned
        if (sigFile.length() > 4 * 1024 * 1024) return SignatureResult.Invalid("quil.sig.json grande demais")
        return try {
            val o = JSONObject(sigFile.readText(Charsets.UTF_8))
            if (o.optString("format") != "quil-sig-v1") return SignatureResult.Invalid("formato de assinatura desconhecido")
            val declared = o.getJSONObject("files")
            val expected = declared.keys().asSequence().associateWith { declared.getString(it).lowercase() }
            val actual = root.files().map { it.relativeTo(root).invariantSeparatorsPath }.filter { it != FILE }.toSortedSet()
            val missing = expected.keys - actual
            val extra = actual - expected.keys
            if (missing.isNotEmpty()) return SignatureResult.Invalid("arquivo assinado ausente: ${missing.first()}")
            if (extra.isNotEmpty()) return SignatureResult.Invalid("arquivo não assinado no pacote: ${extra.first()}")
            for ((path, hash) in expected) {
                if (sha256(File(root, path)) != hash) return SignatureResult.Invalid("conteúdo alterado: $path")
            }
            val spki = Base64.getDecoder().decode(o.getString("publicKey"))
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(payload(id, version, expected))
            if (!verifier.verify(Base64.getDecoder().decode(o.getString("signature")))) {
                return SignatureResult.Invalid("a assinatura não confere (id ou versão alterados?)")
            }
            SignatureResult.Valid(fingerprint(spki))
        } catch (e: JSONException) {
            SignatureResult.Invalid("quil.sig.json inválido")
        } catch (e: IllegalArgumentException) {
            SignatureResult.Invalid("quil.sig.json com dados inválidos")
        } catch (e: GeneralSecurityException) {
            SignatureResult.Invalid("chave ou assinatura inválida")
        }
    }
}
