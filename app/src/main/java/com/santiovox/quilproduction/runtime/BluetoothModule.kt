package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Base64
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

private class StopStream(private val stop: () -> Unit) : Closeable {
    override fun close() {
        runCatching(stop)
    }
}

/** Uma conexão GATT (BLE). As operações são feitas uma de cada vez, como o Android exige. */
@SuppressLint("MissingPermission")
private class GattConnection(private val hub: StreamHub, private val sid: String) : BluetoothGattCallback(), Closeable {
    @Volatile
    var gatt: BluetoothGatt? = null
    val ready = CompletableDeferred<Unit>()
    private val lock = Mutex()

    @Volatile
    private var pending: CompletableDeferred<Pair<Int, ByteArray>>? = null

    suspend fun operation(name: String, start: (BluetoothGatt) -> Boolean): ByteArray = lock.withLock {
        val g = gatt ?: throw BridgeException("disconnected", "Aparelho desconectado")
        val d = CompletableDeferred<Pair<Int, ByteArray>>()
        pending = d
        if (!start(g)) throw BridgeException("bluetooth_error", "O Android recusou a operação $name")
        val (status, value) = withTimeoutOrNull(15_000) { d.await() } ?: throw BridgeException("timeout", "Sem resposta do aparelho ($name)")
        pending = null
        if (status != BluetoothGatt.GATT_SUCCESS) throw BridgeException("bluetooth_error", "$name falhou (status $status)")
        value
    }

    private fun done(status: Int, value: ByteArray = ByteArray(0)) {
        pending?.complete(status to value)
    }

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            if (!g.discoverServices()) ready.completeExceptionally(BridgeException("bluetooth_error", "Não foi possível listar os serviços"))
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            ready.completeExceptionally(BridgeException("bluetooth_error", "Conexão falhou (status $status)"))
            pending?.complete(257 to ByteArray(0))
            hub.emit(sid, "bt.disconnected", JSONObject().put("status", status))
            hub.close(sid)
        }
    }

    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) ready.complete(Unit)
        else ready.completeExceptionally(BridgeException("bluetooth_error", "Falha ao listar serviços (status $status)"))
    }

    @Deprecated("Deprecated in Java")
    override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33) done(status, c.value ?: ByteArray(0))
    }

    override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = done(status, value)

    override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = done(status)
    override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = done(status)
    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = done(status, mtu.toString().toByteArray())
    override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) = done(status, rssi.toString().toByteArray())

    @Deprecated("Deprecated in Java")
    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 33) notify(c, c.value ?: ByteArray(0))
    }

    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = notify(c, value)

    private fun notify(c: BluetoothGattCharacteristic, value: ByteArray) =
        hub.emit(sid, "bt.notify", JSONObject().put("service", c.service.uuid.toString()).put("characteristic", c.uuid.toString()).put("b64", b64(value)))

    override fun close() {
        gatt?.let { g ->
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        gatt = null
        pending?.complete(257 to ByteArray(0))
    }
}

private class SerialSocket(val socket: BluetoothSocket) : Closeable {
    override fun close() {
        runCatching { socket.close() }
    }
}

/** `Quil.bluetooth`: BLE (busca, GATT, notificações) e Bluetooth clássico serial (SPP). Só como central. */
@SuppressLint("MissingPermission") // as permissões são pedidas em ready()
object BluetoothModule {
    private val SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    private fun adapter(ctx: BridgeContext): BluetoothAdapter =
        (ctx.services.context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: throw BridgeException("unsupported", "Este aparelho não tem Bluetooth")

    private suspend fun ready(ctx: BridgeContext): BluetoothAdapter {
        val a = adapter(ctx)
        val host = ctx.services.host
        if (!host.requestPermissions(QuilPermission.BLUETOOTH.androidPermissions, true)) {
            host.notifyBlocked("O Android negou o Bluetooth. Libere em Configurações.", offerSettings = true)
            throw BridgeException("android_permission_denied", "Permissão de Bluetooth negada no Android")
        }
        if (!a.isEnabled) throw BridgeException("bluetooth_off", "Ligue o Bluetooth (Quil.bluetooth.enable())")
        return a
    }

    fun uuid(text: String): UUID {
        val t = text.trim()
        return try {
            when (t.length) {
                4 -> UUID.fromString("0000$t-0000-1000-8000-00805f9b34fb")
                8 -> UUID.fromString("$t-0000-1000-8000-00805f9b34fb")
                else -> UUID.fromString(t)
            }
        } catch (_: IllegalArgumentException) {
            throw BridgeException("bad_args", "UUID inválido: $t")
        }
    }

    private fun device(a: BluetoothAdapter, address: String): BluetoothDevice {
        if (!BluetoothAdapter.checkBluetoothAddress(address)) throw BridgeException("bad_args", "Endereço no formato AA:BB:CC:DD:EE:FF")
        return a.getRemoteDevice(address)
    }

    private fun deviceJson(d: BluetoothDevice) = JSONObject().put("address", d.address).put("name", runCatching { d.name }.getOrNull() ?: JSONObject.NULL)
        .put("type", when (d.type) { BluetoothDevice.DEVICE_TYPE_CLASSIC -> "classic"; BluetoothDevice.DEVICE_TYPE_LE -> "le"; BluetoothDevice.DEVICE_TYPE_DUAL -> "dual"; else -> "unknown" })
        .put("bonded", d.bondState == BluetoothDevice.BOND_BONDED)

    private fun services(g: BluetoothGatt) = JSONArray(
        g.services.map { s ->
            JSONObject().put("uuid", s.uuid.toString()).put(
                "characteristics",
                JSONArray(s.characteristics.map { c ->
                    val props = JSONArray()
                    val p = c.properties
                    if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) props.put("read")
                    if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) props.put("write")
                    if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) props.put("writeWithoutResponse")
                    if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) props.put("notify")
                    if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) props.put("indicate")
                    JSONObject().put("uuid", c.uuid.toString()).put("properties", props)
                }),
            )
        },
    )

    private fun connection(ctx: BridgeContext, p: JSONObject) =
        ctx.streams.get(p.optString("sid", "")) as? GattConnection ?: throw BridgeException("bad_handle", "Conexão BLE não está aberta")

    private fun characteristic(g: BluetoothGatt, p: JSONObject): BluetoothGattCharacteristic =
        g.getService(uuid(p.optString("service")))?.getCharacteristic(uuid(p.optString("characteristic")))
            ?: throw BridgeException("not_found", "Serviço ou característica não encontrada")

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["bluetooth.status"] = BridgeMethod { ctx, _ ->
            val a = (ctx.services.context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            JSONObject().put("supported", a != null).put("enabled", a?.isEnabled == true)
                .put("le", ctx.services.context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_BLUETOOTH_LE))
        }

        m["bluetooth.enable"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, _ ->
            val a = adapter(ctx)
            if (a.isEnabled) return@BridgeMethod JSONObject().put("enabled", true)
            ctx.services.host.requestPermissions(QuilPermission.BLUETOOTH.androidPermissions, true)
            val r = ctx.services.host.startForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            JSONObject().put("enabled", r.resultCode == Activity.RESULT_OK)
        }

        m["bluetooth.paired"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, _ ->
            val a = ready(ctx)
            JSONObject().put("devices", JSONArray(a.bondedDevices.orEmpty().map { deviceJson(it) }))
        }

        m["bluetooth.scan"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val a = ready(ctx)
            val mode = p.optString("mode", "le")
            if (mode !in setOf("le", "classic", "both")) throw BridgeException("bad_args", "mode: le, classic ou both")
            val timeout = p.optLong("timeout", 12_000).coerceIn(1_000, 120_000)
            if (ctx.streams.countPrefix("btscan") >= 1) throw BridgeException("busy", "Já há uma busca em andamento")
            val sid = ctx.streams.newId("btscan")
            val hub = ctx.streams
            val c = ctx.services.context
            val stops = ArrayList<() -> Unit>()
            val main = Handler(Looper.getMainLooper())
            withContext(Dispatchers.Main.immediate) {
                if (mode != "classic") {
                    val scanner = a.bluetoothLeScanner ?: throw BridgeException("unsupported", "BLE indisponível")
                    val callback = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            val d = deviceJson(result.device).put("rssi", result.rssi).put("transport", "le")
                            val rec = result.scanRecord
                            rec?.deviceName?.let { d.put("name", it) }
                            d.put("services", JSONArray(rec?.serviceUuids?.map { it.uuid.toString() }.orEmpty()))
                            val md = rec?.manufacturerSpecificData
                            if (md != null && md.size() > 0) {
                                val o = JSONObject()
                                for (i in 0 until md.size()) o.put(md.keyAt(i).toString(), b64(md.valueAt(i)))
                                d.put("manufacturerData", o)
                            }
                            hub.emit(sid, "bt.device", d)
                        }
                        override fun onScanFailed(errorCode: Int) = hub.emit(sid, "bt.scanError", JSONObject().put("code", errorCode))
                    }
                    val filters = p.optString("service", "").takeIf { it.isNotEmpty() }?.let { listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(uuid(it))).build()) }
                    scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
                    stops += { scanner.stopScan(callback) }
                }
                if (mode != "le") {
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (intent.action != BluetoothDevice.ACTION_FOUND) return
                            @Suppress("DEPRECATION")
                            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                            hub.emit(sid, "bt.device", deviceJson(device).put("rssi", intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, 0).toInt()).put("transport", "classic"))
                        }
                    }
                    ContextCompat.registerReceiver(c, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
                    a.startDiscovery()
                    stops += { a.cancelDiscovery(); c.unregisterReceiver(receiver) }
                }
            }
            val stop = StopStream { stops.forEach { runCatching(it) } }
            hub.registerOrClose(sid, stop, QuilPermission.BLUETOOTH)
            main.postDelayed({ if (hub.has(sid)) { hub.emit(sid, "bt.scanEnd"); hub.close(sid) } }, timeout)
            ctx.audit("bluetooth", "scan $mode")
            JSONObject().put("sid", sid)
        }

        m["bluetooth.connect"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val a = ready(ctx)
            val dev = device(a, p.optString("address"))
            if (ctx.streams.countPrefix("ble") >= 4) throw BridgeException("limit_reached", "Máximo de 4 conexões BLE")
            val sid = ctx.streams.newId("ble")
            val conn = GattConnection(ctx.streams, sid)
            ctx.streams.registerOrClose(sid, conn, QuilPermission.BLUETOOTH)
            try {
                conn.gatt = withContext(Dispatchers.Main.immediate) {
                    dev.connectGatt(ctx.services.context, p.optBoolean("autoConnect", false), conn, BluetoothDevice.TRANSPORT_LE)
                } ?: throw BridgeException("bluetooth_error", "O Android não iniciou a conexão")
                withTimeoutOrNull(p.optLong("timeout", 20_000).coerceIn(2_000, 60_000)) { conn.ready.await() }
                    ?: throw BridgeException("timeout", "O aparelho não respondeu")
            } catch (e: Throwable) {
                ctx.streams.close(sid)
                throw e
            }
            ctx.audit("bluetooth", "connect ${dev.address}")
            JSONObject().put("sid", sid).put("services", services(conn.gatt!!)).put("device", deviceJson(dev))
        }

        m["bluetooth.read"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val conn = connection(ctx, p)
            val value = conn.operation("read") { g -> g.readCharacteristic(characteristic(g, p)) }
            JSONObject().put("b64", b64(value))
        }

        m["bluetooth.write"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val conn = connection(ctx, p)
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.size > 512) throw BridgeException("too_large", "Máximo de 512 bytes por escrita (divida em pedaços)")
            val response = p.optBoolean("withResponse", true)
            conn.operation("write") { g ->
                val ch = characteristic(g, p)
                val type = if (response) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(ch, data, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run { ch.writeType = type; ch.value = data; g.writeCharacteristic(ch) }
                }
            }
            JSONObject()
        }

        m["bluetooth.subscribe"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val conn = connection(ctx, p)
            val enable = p.optBoolean("enable", true)
            val g = conn.gatt ?: throw BridgeException("disconnected", "Aparelho desconectado")
            val ch = characteristic(g, p)
            if (!g.setCharacteristicNotification(ch, enable)) throw BridgeException("bluetooth_error", "Não foi possível ativar as notificações")
            val cccd = ch.getDescriptor(CCCD)
            if (cccd != null) {
                val value = when {
                    !enable -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    else -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                }
                conn.operation("subscribe") { gg ->
                    if (Build.VERSION.SDK_INT >= 33) gg.writeDescriptor(cccd, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
                    else {
                        @Suppress("DEPRECATION")
                        run { cccd.value = value; gg.writeDescriptor(cccd) }
                    }
                }
            }
            JSONObject()
        }

        m["bluetooth.mtu"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val conn = connection(ctx, p)
            val mtu = p.optInt("mtu", 247).coerceIn(23, 517)
            JSONObject().put("mtu", String(conn.operation("mtu") { it.requestMtu(mtu) }).toIntOrNull() ?: 23)
        }

        m["bluetooth.rssi"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val conn = connection(ctx, p)
            JSONObject().put("rssi", String(conn.operation("rssi") { it.readRemoteRssi() }).toIntOrNull() ?: 0)
        }

        // Serial Bluetooth clássico (SPP): impressoras térmicas, módulos HC-05, balanças, OBD-II.
        m["bluetooth.openSerial"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val a = ready(ctx)
            val dev = device(a, p.optString("address"))
            val service = p.optString("uuid", "").takeIf { it.isNotEmpty() }?.let { uuid(it) } ?: SPP
            val socket = withContext(Dispatchers.IO) {
                val s = if (p.optBoolean("insecure", false)) dev.createInsecureRfcommSocketToServiceRecord(service) else dev.createRfcommSocketToServiceRecord(service)
                try {
                    runCatching { a.cancelDiscovery() }
                    s.connect()
                    s
                } catch (e: IOException) {
                    runCatching { s.close() }
                    throw BridgeException("bluetooth_error", "Não foi possível conectar: ${e.message?.take(120)}")
                }
            }
            val sid = ctx.streams.newId("spp")
            val hub = ctx.streams
            hub.registerOrClose(sid, SerialSocket(socket), QuilPermission.BLUETOOTH)
            thread(isDaemon = true, name = "quil-spp") {
                val buf = ByteArray(4096)
                try {
                    val input = socket.inputStream
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        hub.emitBytes(sid, "bt.data", JSONObject(), buf, n)
                    }
                } catch (_: IOException) {
                    // desconectado
                } finally {
                    hub.emit(sid, "bt.disconnected")
                    hub.close(sid)
                }
            }
            ctx.audit("bluetooth", "serial ${dev.address}")
            JSONObject().put("sid", sid)
        }

        m["bluetooth.serialWrite"] = BridgeMethod(QuilPermission.BLUETOOTH) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? SerialSocket ?: throw BridgeException("bad_handle", "Porta serial fechada")
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            withContext(Dispatchers.IO) {
                try { s.socket.outputStream.write(data); s.socket.outputStream.flush() } catch (e: IOException) {
                    throw BridgeException("bluetooth_error", e.message?.take(160) ?: "Falha ao enviar")
                }
            }
            JSONObject()
        }
    }
}
