package com.santiovox.quilproduction.runtime

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Onde um endereço está do ponto de vista de um app do Quil. */
enum class NetClass {
    /** Internet pública: exige `network.internet`. */
    PUBLIC,

    /** Rede local (RFC 1918, link-local, ULA IPv6, CGNAT/Tailscale): exige `network.local`. */
    LAN,

    /** Nunca permitido: o próprio aparelho (loopback), multicast, "este host", faixas reservadas. */
    NEVER,
}

/** Quais classes de destino um app pode alcançar com a rede nativa. */
class NetPolicy(
    val allowPublic: Boolean,
    val allowLan: Boolean,
    /** O próprio aparelho: só quando o app escreveu um endereço de loopback e tem network.loopback (e em testes). */
    val allowLoopback: Boolean = false,
) {
    fun allows(c: NetClass, cleartext: Boolean, loopback: Boolean = false): Boolean = when {
        loopback -> allowLoopback
        c == NetClass.PUBLIC -> allowPublic && !cleartext // http puro só dentro da rede local
        c == NetClass.LAN -> allowLan
        else -> false
    }

    companion object {
        val INTERNET = NetPolicy(allowPublic = true, allowLan = false)
        val LAN_ONLY = NetPolicy(allowPublic = false, allowLan = true)
        val NONE = NetPolicy(allowPublic = false, allowLan = false)
    }
}

/**
 * Classifica endereços. Sem `network.local`, `Quil.http.fetch` não vira um SSRF para o roteador, o NAS e
 * serviços da casa; e mesmo COM `network.local`, o próprio aparelho (127.0.0.1, servidores de outros apps,
 * Termux) continua fora de alcance: é outra fronteira de confiança.
 */
object NetGuard {

    fun classify(a: InetAddress): NetClass {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isMulticastAddress) return NetClass.NEVER
        val b = a.address
        return when (a) {
            is Inet4Address -> {
                val o0 = b[0].toInt() and 0xFF
                val o1 = b[1].toInt() and 0xFF
                val o2 = b[2].toInt() and 0xFF
                when {
                    o0 == 0 || o0 >= 240 -> NetClass.NEVER                      // 0/8, reservado, broadcast
                    o0 == 192 && o1 == 0 && o2 == 0 -> NetClass.NEVER           // 192.0.0.0/24
                    o0 == 198 && o1 in 18..19 -> NetClass.NEVER                 // 198.18.0.0/15 (benchmark)
                    o0 == 100 && o1 in 64..127 -> NetClass.LAN                  // 100.64/10 (CGNAT, Tailscale)
                    a.isLinkLocalAddress || a.isSiteLocalAddress -> NetClass.LAN // 169.254/16, 10/8, 172.16/12, 192.168/16
                    else -> NetClass.PUBLIC
                }
            }
            is Inet6Address -> {
                val first = b[0].toInt() and 0xFF
                when {
                    a.isLinkLocalAddress || a.isSiteLocalAddress || (first and 0xFE) == 0xFC -> NetClass.LAN // fe80::/10, fec0::/10, fc00::/7
                    else -> NetClass.PUBLIC
                }
            }
            else -> NetClass.NEVER
        }
    }

    /** Qualquer coisa que não seja internet pública. */
    fun isNonPublic(a: InetAddress): Boolean = classify(a) != NetClass.PUBLIC

    /** Se [host] é um IP literal (inclusive formas como 2130706433), devolve-o SEM consultar DNS. */
    fun literalAddress(host: String): InetAddress? {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        val looksNumeric = h.isNotEmpty() && (h.all { it.isDigit() || it == '.' } || ':' in h)
        if (!looksNumeric) return null
        return try {
            InetAddress.getByName(h) // literal: não faz consulta de rede
        } catch (_: Exception) {
            null
        }
    }
}
