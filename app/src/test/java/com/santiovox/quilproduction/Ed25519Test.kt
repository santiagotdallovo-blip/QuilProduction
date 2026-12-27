package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.Ed25519
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vetores de teste da RFC 8032 (seção 7.1): a verificação Ed25519 usada para as chaves de servidor SSH. */
class Ed25519Test {
    private fun hex(s: String) = s.replace(Regex("\\s"), "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val vectors = listOf(
        // TEST 1: mensagem vazia
        Triple(
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", "",
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        ),
        // TEST 2: um byte
        Triple(
            "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c", "72",
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        ),
        // TEST 3: dois bytes
        Triple(
            "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025", "af82",
            "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a",
        ),
    )

    @Test
    fun acceptsTheRfcVectors() {
        for ((pk, msg, sig) in vectors) assertTrue("vetor $pk", Ed25519.verify(hex(pk), hex(msg), hex(sig)))
    }

    @Test
    fun rejectsAlteredMessagesSignaturesAndKeys() {
        val (pk, msg, sig) = vectors[2]
        assertFalse(Ed25519.verify(hex(pk), hex("af83"), hex(sig)))
        val badSig = hex(sig).also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse(Ed25519.verify(hex(pk), hex(msg), badSig))
        assertFalse(Ed25519.verify(hex(vectors[0].first), hex(msg), hex(sig)))
        // S >= L (assinatura maleável) é recusada
        val bigS = hex(sig).also { for (i in 32 until 64) it[i] = 0xff.toByte() }
        assertFalse(Ed25519.verify(hex(pk), hex(msg), bigS))
    }
}
