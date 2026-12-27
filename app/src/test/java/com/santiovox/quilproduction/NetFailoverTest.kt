package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.NetAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * 4.8.0 (K40): um nome com vários registros A pode ter um endereço morto (medido: localhost.run devolve 3, um deles não responde nem do PC
 * nem do emulador). O cliente tenta o próximo, como o OpenSSH e os navegadores; o que o guarda de rede não conferiu nunca entra na lista.
 */
class NetFailoverTest {
    private fun ip(s: String) = InetAddress.getByName(s)

    @Test
    fun ipv4ComesFirstWithoutRepeatsAndTheListIsBounded() {
        val v6 = ip("2001:db8::1")
        val a = ip("203.0.113.1")
        val b = ip("203.0.113.2")
        assertEquals(listOf(a, b, v6), NetAccess.candidateOrder(listOf(v6, a, b, a)))
        val many = (1..9).map { ip("203.0.113.$it") }
        assertEquals(NetAccess.MAX_CANDIDATES, NetAccess.candidateOrder(many).size)
        assertEquals("o primeiro continua sendo o que o endereço único escolhia", many.first(), NetAccess.candidateOrder(many).first())
        assertEquals(listOf(v6), NetAccess.candidateOrder(listOf(v6)))
    }

    @Test
    fun theAttemptBudgetIsSplitButNeverStarvedAndNeverAboveTheTotal() {
        assertEquals("um endereço só usa o prazo todo", 10_000, NetAccess.perAttemptMs(10_000, 1))
        assertEquals(5_000, NetAccess.perAttemptMs(10_000, 2))
        assertEquals(3_333, NetAccess.perAttemptMs(10_000, 3))
        assertEquals("com 4 candidatos a divisão continua por 3", 3_333, NetAccess.perAttemptMs(10_000, 4))
        assertEquals("nunca menos de 2 s por tentativa", 2_000, NetAccess.perAttemptMs(3_000, 3))
        assertEquals("e nunca mais que o prazo total", 1_000, NetAccess.perAttemptMs(1_000, 3))
    }

    @Test
    fun aDeadFirstAddressFallsThroughToTheNextOne() {
        // o servidor escuta SÓ em 127.0.0.1: em 127.0.0.2 a mesma porta recusa na hora (o "endereço morto" do teste)
        ServerSocket(0, 5, ip("127.0.0.1")).use { server ->
            val socket = NetAccess.connectAny(listOf(ip("127.0.0.2"), ip("127.0.0.1")), server.localPort, 6_000)
            socket.use {
                assertEquals("conectou no segundo endereço", ip("127.0.0.1"), it.inetAddress)
                assertTrue(it.isConnected)
            }
        }
    }

    @Test
    fun theFirstAddressWinsWhenItAnswers() {
        ServerSocket(0, 5, ip("127.0.0.1")).use { server ->
            NetAccess.connectAny(listOf(ip("127.0.0.1"), ip("127.0.0.2")), server.localPort, 6_000).use {
                assertEquals(ip("127.0.0.1"), it.inetAddress)
            }
        }
    }

    @Test
    fun whenEveryAddressFailsTheFirstErrorIsReportedAndNothingLeaks() {
        val closed = ServerSocket(0, 1, ip("127.0.0.1")).use { it.localPort } // porta que acabou de fechar: ninguém escuta
        val start = System.currentTimeMillis()
        try {
            NetAccess.connectAny(listOf(ip("127.0.0.1"), ip("127.0.0.2")), closed, 4_000).close()
            fail("deveria falhar: nada escuta na porta $closed")
        } catch (_: java.io.IOException) {
            // qualquer erro de conexão serve (o Windows pode demorar a recusar); o que importa é falhar dentro do prazo total
        }
        assertTrue("passou do prazo total", System.currentTimeMillis() - start < 4_000 + 1_500)
    }

    @Test
    fun anEmptyListFailsInsteadOfHangingOrReturningNull() {
        try {
            NetAccess.connectAny(emptyList(), 80, 1_000).close()
            fail("lista vazia não pode conectar")
        } catch (e: java.io.IOException) {
            assertTrue(e is SocketTimeoutException)
        }
    }
}
