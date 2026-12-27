package com.santiovox.quilproduction.runtime

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Base64
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

private class UsbSession(val device: UsbDevice, val connection: UsbDeviceConnection) : Closeable {
    val claimed = ConcurrentHashMap<Int, UsbInterface>()

    @Volatile
    var closed = false

    override fun close() {
        if (closed) return
        closed = true
        claimed.values.forEach { runCatching { connection.releaseInterface(it) } }
        runCatching { connection.close() }
    }
}

private class SerialPort(
    val session: UsbSession,
    val kind: UsbSerialDrivers.Kind,
    val control: Int,
    val input: UsbEndpoint,
    val output: UsbEndpoint,
) : Closeable {
    override fun close() = session.close()
}

private class UsbEvents(private val stop: () -> Unit) : Closeable {
    override fun close() {
        runCatching(stop)
    }
}

/** `Quil.usb` (host/OTG: controle, bulk e interrupção) e `Quil.serial` (adaptadores seriais USB). */
object UsbModule {
    private const val ACTION_PERMISSION = "com.santiovox.quilproduction.USB_PERMISSION"
    private const val MAX_TRANSFER = 256 * 1024

    private fun manager(ctx: BridgeContext) = ctx.services.context.getSystemService(Context.USB_SERVICE) as? UsbManager
        ?: throw BridgeException("unsupported", "Este aparelho não tem USB host")

    private fun device(ctx: BridgeContext, name: String): UsbDevice =
        manager(ctx).deviceList[name] ?: throw BridgeException("not_found", "Aparelho USB não encontrado (reconecte e liste de novo)")

    private fun describe(m: UsbManager, d: UsbDevice): JSONObject {
        val interfaces = JSONArray()
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            val eps = JSONArray()
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                eps.put(
                    JSONObject().put("address", ep.address).put("direction", if (ep.direction == UsbConstants.USB_DIR_IN) "in" else "out")
                        .put("type", when (ep.type) { UsbConstants.USB_ENDPOINT_XFER_BULK -> "bulk"; UsbConstants.USB_ENDPOINT_XFER_INT -> "interrupt"; UsbConstants.USB_ENDPOINT_XFER_ISOC -> "isochronous"; else -> "control" })
                        .put("maxPacketSize", ep.maxPacketSize),
                )
            }
            interfaces.put(JSONObject().put("index", i).put("id", itf.id).put("class", itf.interfaceClass).put("subclass", itf.interfaceSubclass).put("protocol", itf.interfaceProtocol).put("endpoints", eps))
        }
        val has = m.hasPermission(d)
        val driver = UsbSerialDrivers.detect(d.vendorId, d.productId, (0 until d.interfaceCount).map { d.getInterface(it).interfaceClass })
        return JSONObject().put("name", d.deviceName).put("vendorId", d.vendorId).put("productId", d.productId)
            .put("class", d.deviceClass).put("manufacturer", d.manufacturerName ?: JSONObject.NULL).put("product", d.productName ?: JSONObject.NULL)
            .put("serialNumber", if (has) runCatching { d.serialNumber }.getOrNull() ?: JSONObject.NULL else JSONObject.NULL)
            .put("hasPermission", has).put("interfaces", interfaces).put("serialDriver", driver?.name?.lowercase() ?: JSONObject.NULL)
    }

    private suspend fun permission(ctx: BridgeContext, d: UsbDevice): Boolean {
        val m = manager(ctx)
        if (m.hasPermission(d)) return true
        val c = ctx.services.context
        val action = "$ACTION_PERMISSION.${UUID.randomUUID()}"
        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                result.complete(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        withContext(Dispatchers.Main.immediate) {
            ContextCompat.registerReceiver(c, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            var flags = 0
            if (Build.VERSION.SDK_INT >= 31) flags = PendingIntent.FLAG_MUTABLE // o sistema acrescenta o aparelho e a resposta
            m.requestPermission(d, PendingIntent.getBroadcast(c, 0, Intent(action).setPackage(c.packageName), flags))
        }
        try {
            return withTimeoutOrNull(120_000) { result.await() } ?: false
        } finally {
            runCatching { c.unregisterReceiver(receiver) }
        }
    }

    private suspend fun open(ctx: BridgeContext, d: UsbDevice): UsbSession {
        if (!permission(ctx, d)) throw BridgeException("android_permission_denied", "Acesso ao aparelho USB negado")
        val conn = manager(ctx).openDevice(d) ?: throw BridgeException("usb_error", "Não foi possível abrir o aparelho")
        return UsbSession(d, conn)
    }

    private fun session(ctx: BridgeContext, p: JSONObject) =
        (ctx.streams.get(p.optString("sid", "")) as? UsbSession)?.takeIf { !it.closed } ?: throw BridgeException("bad_handle", "Aparelho fechado")

    private fun endpoint(s: UsbSession, address: Int): UsbEndpoint {
        for (itf in s.claimed.values) for (e in 0 until itf.endpointCount) {
            val ep = itf.getEndpoint(e)
            if (ep.address == address) return ep
        }
        throw BridgeException("not_found", "Endpoint $address não pertence a uma interface reivindicada (usb.claim)")
    }

    private fun control(conn: UsbDeviceConnection, c: UsbSerialDrivers.Control) {
        val buffer = if (c.read > 0) ByteArray(c.read) else c.data
        val n = conn.controlTransfer(c.requestType, c.request, c.value, c.index, buffer, buffer?.size ?: 0, 1000)
        if (n < 0) throw BridgeException("usb_error", "Pedido de controle 0x%02x falhou".format(c.request))
    }

    private fun serialPort(ctx: BridgeContext, s: UsbSession, kind: UsbSerialDrivers.Kind, port: Int): SerialPort {
        val d = s.device
        val interfaces = (0 until d.interfaceCount).map { d.getInterface(it) }
        val dataInterfaces = when (kind) {
            UsbSerialDrivers.Kind.CDC -> interfaces.filter { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }
            else -> interfaces.filter { itf -> (0 until itf.endpointCount).count { itf.getEndpoint(it).type == UsbConstants.USB_ENDPOINT_XFER_BULK } >= 2 }
        }
        val data = dataInterfaces.getOrNull(port) ?: throw BridgeException("not_found", "Porta serial $port não encontrada")
        val controlItf = if (kind == UsbSerialDrivers.Kind.CDC) {
            interfaces.filter { it.interfaceClass == UsbConstants.USB_CLASS_COMM }.getOrNull(port)
        } else null
        for (itf in listOfNotNull(controlItf, data)) {
            if (!s.connection.claimInterface(itf, true)) throw BridgeException("busy", "A interface USB está em uso")
            s.claimed[itf.id] = itf
        }
        var input: UsbEndpoint? = null
        var output: UsbEndpoint? = null
        for (e in 0 until data.endpointCount) {
            val ep = data.getEndpoint(e)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) input = ep else output = ep
        }
        val controlIndex = when (kind) { UsbSerialDrivers.Kind.CDC -> controlItf?.id ?: 0; UsbSerialDrivers.Kind.CH34X -> 0; else -> data.id }
        return SerialPort(s, kind, controlIndex, input ?: throw BridgeException("usb_error", "Sem endpoint de entrada"), output ?: throw BridgeException("usb_error", "Sem endpoint de saída"))
    }

    private fun line(p: JSONObject) = UsbSerialDrivers.Line(
        p.optInt("baudRate", 115200), p.optInt("dataBits", 8), p.optString("stopBits", "1"), p.optString("parity", "none"),
        p.optBoolean("dtr", true), p.optBoolean("rts", true),
    )

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["usb.list"] = BridgeMethod(QuilPermission.USB) { ctx, _ ->
            val mg = manager(ctx)
            JSONObject().put("devices", JSONArray(mg.deviceList.values.map { describe(mg, it) }))
        }

        m["usb.watch"] = BridgeMethod(QuilPermission.USB) { ctx, _ ->
            val c = ctx.services.context
            val mg = manager(ctx)
            val sid = ctx.streams.newId("usbw")
            val hub = ctx.streams
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    @Suppress("DEPRECATION")
                    val d = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                    val type = if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) "attached" else "detached"
                    hub.emit(sid, "usb.$type", if (type == "attached") describe(mg, d) else JSONObject().put("name", d.deviceName).put("vendorId", d.vendorId).put("productId", d.productId))
                }
            }
            withContext(Dispatchers.Main.immediate) {
                val f = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
                ContextCompat.registerReceiver(c, receiver, f, ContextCompat.RECEIVER_EXPORTED)
            }
            hub.registerOrClose(sid, UsbEvents { c.unregisterReceiver(receiver) }, QuilPermission.USB)
            JSONObject().put("sid", sid)
        }

        m["usb.requestPermission"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            JSONObject().put("granted", permission(ctx, device(ctx, p.optString("name"))))
        }

        m["usb.open"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val d = device(ctx, p.optString("name"))
            val s = open(ctx, d)
            val sid = ctx.streams.newId("usb")
            ctx.streams.registerOrClose(sid, s, QuilPermission.USB)
            ctx.audit("usb", "open %04x:%04x".format(d.vendorId, d.productId))
            JSONObject().put("sid", sid)
        }

        m["usb.claim"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val s = session(ctx, p)
            val index = p.optInt("interface", -1)
            if (index !in 0 until s.device.interfaceCount) throw BridgeException("bad_args", "interface: índice de 0 a ${s.device.interfaceCount - 1}")
            val itf = s.device.getInterface(index)
            if (!s.connection.claimInterface(itf, p.optBoolean("force", true))) throw BridgeException("busy", "Interface em uso")
            s.claimed[itf.id] = itf
            JSONObject()
        }

        m["usb.controlTransfer"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val s = session(ctx, p)
            val requestType = p.optInt("requestType")
            val isIn = requestType and UsbConstants.USB_DIR_IN != 0
            val data = if (isIn) ByteArray(p.optInt("length", 0).coerceIn(0, 4096)) else Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            val n = withContext(Dispatchers.IO) {
                s.connection.controlTransfer(requestType, p.optInt("request"), p.optInt("value"), p.optInt("index"), data, data.size, p.optInt("timeout", 1000).coerceIn(1, 30_000))
            }
            if (n < 0) throw BridgeException("usb_error", "A transferência de controle falhou")
            JSONObject().put("bytes", n).apply { if (isIn) put("b64", Base64.encodeToString(data, 0, n, Base64.NO_WRAP)) }
        }

        // bulk e interrupção (o Android usa a mesma chamada). Entrada: length; saída: b64.
        m["usb.transfer"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val s = session(ctx, p)
            val ep = endpoint(s, p.optInt("endpoint", -1))
            val timeout = p.optInt("timeout", 1000).coerceIn(1, 30_000)
            val isIn = ep.direction == UsbConstants.USB_DIR_IN
            val data = if (isIn) ByteArray(p.optInt("length", ep.maxPacketSize).coerceIn(1, MAX_TRANSFER)) else Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.size > MAX_TRANSFER) throw BridgeException("too_large", "Máximo de 256 KB por transferência")
            val n = withContext(Dispatchers.IO) { s.connection.bulkTransfer(ep, data, data.size, timeout) }
            if (n < 0) {
                if (isIn) return@BridgeMethod JSONObject().put("bytes", 0).put("b64", "").put("timedOut", true)
                throw BridgeException("usb_error", "O aparelho não aceitou os dados")
            }
            JSONObject().put("bytes", n).apply { if (isIn) put("b64", Base64.encodeToString(data, 0, n, Base64.NO_WRAP)) }
        }

        // ------------------------------------------------------------ serial
        m["serial.list"] = BridgeMethod(QuilPermission.USB) { ctx, _ ->
            val mg = manager(ctx)
            JSONObject().put(
                "ports",
                JSONArray(mg.deviceList.values.map { describe(mg, it) }.filter { !it.isNull("serialDriver") }),
            )
        }

        m["serial.open"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val d = device(ctx, p.optString("name"))
            val kind = p.optString("driver", "").takeIf { it.isNotEmpty() }?.let { n -> UsbSerialDrivers.Kind.entries.firstOrNull { it.name.equals(n, true) } ?: throw BridgeException("bad_args", "driver: cdc, ftdi, cp210x ou ch34x") }
                ?: UsbSerialDrivers.detect(d.vendorId, d.productId, (0 until d.interfaceCount).map { d.getInterface(it).interfaceClass })
                ?: throw BridgeException("unsupported", "Chip serial não reconhecido (informe driver ou use Quil.usb)")
            val line = line(p)
            UsbSerialDrivers.check(line)
            val s = open(ctx, d)
            val port = try {
                serialPort(ctx, s, kind, p.optInt("port", 0)).also { port ->
                    withContext(Dispatchers.IO) { UsbSerialDrivers.configure(kind, port.control, line).forEach { control(s.connection, it) } }
                }
            } catch (e: Throwable) {
                s.close()
                throw e
            }
            val sid = ctx.streams.newId("ser")
            val hub = ctx.streams
            hub.registerOrClose(sid, port, QuilPermission.USB)
            thread(isDaemon = true, name = "quil-serial") {
                val buf = ByteArray(maxOf(port.input.maxPacketSize * 64, 4096))
                var errors = 0
                while (!s.closed) {
                    val n = s.connection.bulkTransfer(port.input, buf, buf.size, 200)
                    if (n > 0) {
                        errors = 0
                        val bytes = if (kind == UsbSerialDrivers.Kind.FTDI) UsbSerialDrivers.stripFtdiStatus(buf, n, port.input.maxPacketSize) else buf.copyOf(n)
                        if (bytes.isNotEmpty()) hub.emitBytes(sid, "serial.data", JSONObject(), bytes)
                    } else if (n < 0) {
                        // -1 é também "nada chegou"; confirma se o aparelho sumiu antes de desistir.
                        if (++errors % 25 == 0 && manager(ctx).deviceList[d.deviceName] == null) break
                    }
                }
                if (!s.closed) { hub.emit(sid, "serial.closed"); hub.close(sid) }
            }
            ctx.audit("serial", "open %04x:%04x %s %d".format(d.vendorId, d.productId, kind.name, line.baudRate))
            JSONObject().put("sid", sid).put("driver", kind.name.lowercase())
        }

        m["serial.write"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val port = ctx.streams.get(p.optString("sid", "")) as? SerialPort ?: throw BridgeException("bad_handle", "Porta serial fechada")
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.size > MAX_TRANSFER) throw BridgeException("too_large", "Máximo de 256 KB por escrita")
            withContext(Dispatchers.IO) {
                var off = 0
                while (off < data.size) {
                    val n = port.session.connection.bulkTransfer(port.output, data.copyOfRange(off, data.size), data.size - off, p.optInt("timeout", 2000).coerceIn(1, 30_000))
                    if (n <= 0) throw BridgeException("usb_error", "A escrita parou em $off de ${data.size} bytes")
                    off += n
                }
            }
            JSONObject().put("bytes", data.size)
        }

        m["serial.setSignals"] = BridgeMethod(QuilPermission.USB) { ctx, p ->
            val port = ctx.streams.get(p.optString("sid", "")) as? SerialPort ?: throw BridgeException("bad_handle", "Porta serial fechada")
            withContext(Dispatchers.IO) {
                UsbSerialDrivers.lines(port.kind, port.control, p.optBoolean("dtr", true), p.optBoolean("rts", true)).forEach { control(port.session.connection, it) }
            }
            JSONObject()
        }
    }
}
