package com.santiovox.quilproduction.runtime

/**
 * Controle de adaptadores seriais USB: CDC-ACM (padrão USB: Arduino com USB nativo, ESP32-S2/S3, muitas placas),
 * FTDI, Silicon Labs CP210x e WCH CH34x. Parte pura: descreve os pedidos de controle; quem envia é [UsbModule].
 * Os protocolos seguem as especificações públicas e os drivers de referência de código aberto; NÃO foram validados em
 * hardware real nesta versão.
 */
object UsbSerialDrivers {
    enum class Kind { CDC, FTDI, CP210X, CH34X }

    /** Um pedido de controle USB (host -> aparelho, salvo [read] > 0). */
    class Control(val requestType: Int, val request: Int, val value: Int, val index: Int, val data: ByteArray? = null, val read: Int = 0)

    class Line(val baudRate: Int, val dataBits: Int, val stopBits: String, val parity: String, val dtr: Boolean, val rts: Boolean)

    private const val OUT_VENDOR_DEVICE = 0x40
    private const val IN_VENDOR_DEVICE = 0xC0
    private const val OUT_CLASS_INTERFACE = 0x21
    private const val OUT_VENDOR_INTERFACE = 0x41

    fun detect(vendorId: Int, productId: Int, interfaceClasses: List<Int>): Kind? = when {
        vendorId == 0x0403 -> Kind.FTDI
        vendorId == 0x10C4 && productId in setOf(0xEA60, 0xEA70, 0xEA71, 0xEA63, 0xEA80) -> Kind.CP210X
        vendorId == 0x1A86 && productId in setOf(0x7523, 0x5523, 0x7522) -> Kind.CH34X
        interfaceClasses.any { it == 2 } || (interfaceClasses.any { it == 10 }) -> Kind.CDC
        else -> null
    }

    fun check(l: Line) {
        if (l.baudRate !in 50..3_000_000) throw BridgeException("bad_args", "baudRate entre 50 e 3000000")
        if (l.dataBits !in 5..8) throw BridgeException("bad_args", "dataBits: 5 a 8")
        if (l.stopBits !in setOf("1", "1.5", "2")) throw BridgeException("bad_args", "stopBits: 1, 1.5 ou 2")
        if (l.parity !in setOf("none", "odd", "even", "mark", "space")) throw BridgeException("bad_args", "parity: none, odd, even, mark ou space")
    }

    private fun stopIndex(s: String) = when (s) { "1" -> 0; "1.5" -> 1; else -> 2 }
    private fun parityIndex(p: String) = when (p) { "odd" -> 1; "even" -> 2; "mark" -> 3; "space" -> 4; else -> 0 }

    /** Sequência para abrir e configurar a porta. [iface] é a interface de controle (CDC) ou a porta (outros). */
    fun configure(kind: Kind, iface: Int, l: Line): List<Control> {
        check(l)
        return when (kind) {
            Kind.CDC -> {
                val b = l.baudRate
                val coding = byteArrayOf(
                    b.toByte(), (b shr 8).toByte(), (b shr 16).toByte(), (b shr 24).toByte(),
                    stopIndex(l.stopBits).toByte(), parityIndex(l.parity).toByte(), l.dataBits.toByte(),
                )
                listOf(Control(OUT_CLASS_INTERFACE, 0x20, 0, iface, coding)) + lines(kind, iface, l.dtr, l.rts)
            }
            Kind.CP210X -> {
                val b = l.baudRate
                val baud = byteArrayOf(b.toByte(), (b shr 8).toByte(), (b shr 16).toByte(), (b shr 24).toByte())
                val lcr = (l.dataBits shl 8) or (parityIndex(l.parity) shl 4) or stopIndex(l.stopBits)
                listOf(
                    Control(OUT_VENDOR_INTERFACE, 0x00, 0x0001, iface),
                    Control(OUT_VENDOR_INTERFACE, 0x1E, 0, iface, baud),
                    Control(OUT_VENDOR_INTERFACE, 0x03, lcr, iface),
                ) + lines(kind, iface, l.dtr, l.rts)
            }
            Kind.FTDI -> {
                val port = iface + 1
                val (value, index) = ftdiDivisor(l.baudRate)
                val data = l.dataBits or (parityIndex(l.parity) shl 8) or (stopIndex(l.stopBits) shl 11)
                listOf(
                    Control(OUT_VENDOR_DEVICE, 0x00, 0, port),
                    Control(OUT_VENDOR_DEVICE, 0x03, value, (index shl 8) or port),
                    Control(OUT_VENDOR_DEVICE, 0x04, data, port),
                    Control(OUT_VENDOR_DEVICE, 0x02, 0, port),
                ) + lines(kind, iface, l.dtr, l.rts)
            }
            Kind.CH34X -> {
                if (l.dataBits != 8) throw BridgeException("unsupported", "CH34x: nesta versão, só 8 bits de dados")
                var lcr = 0x80 or 0x40 or 0x03 // RX, TX, 8 bits
                if (l.parity != "none") {
                    lcr = lcr or 0x08
                    if (l.parity == "even") lcr = lcr or 0x10
                    if (l.parity == "mark") lcr = lcr or 0x20
                    if (l.parity == "space") lcr = lcr or 0x30
                }
                if (l.stopBits == "2") lcr = lcr or 0x04
                listOf(
                    Control(IN_VENDOR_DEVICE, 0x5F, 0, 0, read = 2),
                    Control(OUT_VENDOR_DEVICE, 0xA1, 0, 0),
                ) + ch34xBaud(l.baudRate) + listOf(
                    Control(IN_VENDOR_DEVICE, 0x95, 0x2518, 0, read = 2),
                    Control(OUT_VENDOR_DEVICE, 0x9A, 0x2518, lcr),
                    Control(IN_VENDOR_DEVICE, 0x95, 0x0706, 0, read = 2),
                    Control(OUT_VENDOR_DEVICE, 0xA1, 0x501F, 0xD90A),
                ) + ch34xBaud(l.baudRate) + lines(kind, iface, l.dtr, l.rts)
            }
        }
    }

    fun lines(kind: Kind, iface: Int, dtr: Boolean, rts: Boolean): List<Control> = when (kind) {
        Kind.CDC -> listOf(Control(OUT_CLASS_INTERFACE, 0x22, (if (dtr) 1 else 0) or (if (rts) 2 else 0), iface))
        Kind.CP210X -> listOf(Control(OUT_VENDOR_INTERFACE, 0x07, 0x0300 or (if (dtr) 1 else 0) or (if (rts) 2 else 0), iface))
        Kind.FTDI -> listOf(
            Control(OUT_VENDOR_DEVICE, 0x01, if (dtr) 0x0101 else 0x0100, iface + 1),
            Control(OUT_VENDOR_DEVICE, 0x01, if (rts) 0x0202 else 0x0200, iface + 1),
        )
        Kind.CH34X -> {
            val v = ((if (dtr) 0x20 else 0) or (if (rts) 0x40 else 0)).inv() and 0xFF
            listOf(Control(OUT_VENDOR_DEVICE, 0xA4, 0xFF00 or v, 0))
        }
    }

    /** Divisor do FT232 (clock de 3 MHz com fração em oitavos) -> (wValue, parte alta do wIndex). */
    fun ftdiDivisor(baud: Int): Pair<Int, Int> {
        var divisor = (24_000_000 + baud / 2) / baud // em oitavos
        if (divisor < 8) divisor = 8
        var integer = divisor shr 3
        val fraction = intArrayOf(0, 3, 2, 4, 1, 5, 6, 7)[divisor and 7]
        if (integer == 1 && fraction == 0) integer = 0 // 3 000 000
        var encoded = integer or (fraction shl 14)
        if (encoded == 0x4001) encoded = 1 // 2 000 000 (caso especial do FTDI)
        return (encoded and 0xFFFF) to (encoded shr 16)
    }

    private fun ch34xBaud(baud: Int): List<Control> {
        var factor = 1_532_620_800L / baud
        var divisor = 3
        while (factor > 0xFFF0 && divisor > 0) { factor = factor shr 3; divisor-- }
        if (factor > 0xFFF0) throw BridgeException("bad_args", "baudRate não suportado pelo CH34x")
        factor = 0x10000 - factor
        val val1 = ((factor and 0xFF00).toInt()) or (divisor or 0x80)
        val val2 = (factor and 0xFF).toInt()
        return listOf(Control(OUT_VENDOR_DEVICE, 0x9A, 0x1312, val1), Control(OUT_VENDOR_DEVICE, 0x9A, 0x0F2C, val2))
    }

    /** O FTDI começa cada pacote com 2 bytes de estado: remove-os. */
    fun stripFtdiStatus(data: ByteArray, length: Int, packetSize: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(length)
        var off = 0
        while (off < length) {
            val end = minOf(off + packetSize, length)
            if (end - off > 2) out.write(data, off + 2, end - off - 2)
            off = end
        }
        return out.toByteArray()
    }
}
