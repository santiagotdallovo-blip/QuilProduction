package com.santiovox.quilproduction.runtime

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException

private class MidiSession(val device: MidiDevice, val toDevice: MidiInputPort?, val fromDevice: MidiOutputPort?) : Closeable {
    override fun close() {
        runCatching { toDevice?.close() }
        runCatching { fromDevice?.close() }
        runCatching { device.close() }
    }
}

private class MidiWatch(private val stop: () -> Unit) : Closeable {
    override fun close() {
        runCatching(stop)
    }
}

/** `Quil.midi`: instrumentos e controladores MIDI (USB, virtuais e Bluetooth já pareados). */
object MidiModule {
    private fun manager(ctx: BridgeContext) = ctx.services.context.getSystemService(Context.MIDI_SERVICE) as? MidiManager
        ?: throw BridgeException("unsupported", "Este aparelho não tem MIDI")

    @Suppress("DEPRECATION")
    private fun devices(m: MidiManager): List<MidiDeviceInfo> = m.devices.toList()

    private fun describe(d: MidiDeviceInfo): JSONObject {
        fun prop(k: String) = d.properties.getString(k) ?: ""
        val ports = JSONArray()
        d.ports.forEach { ports.put(JSONObject().put("number", it.portNumber).put("direction", if (it.type == MidiDeviceInfo.PortInfo.TYPE_INPUT) "toDevice" else "fromDevice").put("name", it.name)) }
        return JSONObject().put("id", d.id).put("name", prop(MidiDeviceInfo.PROPERTY_NAME).ifEmpty { prop(MidiDeviceInfo.PROPERTY_PRODUCT) })
            .put("manufacturer", prop(MidiDeviceInfo.PROPERTY_MANUFACTURER))
            .put("type", when (d.type) { MidiDeviceInfo.TYPE_USB -> "usb"; MidiDeviceInfo.TYPE_BLUETOOTH -> "bluetooth"; else -> "virtual" })
            .put("inputs", d.inputPortCount).put("outputs", d.outputPortCount).put("ports", ports)
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["midi.list"] = BridgeMethod(QuilPermission.MIDI) { ctx, _ ->
            JSONObject().put("devices", JSONArray(devices(manager(ctx)).map { describe(it) }))
        }

        m["midi.watch"] = BridgeMethod(QuilPermission.MIDI) { ctx, _ ->
            val mm = manager(ctx)
            val sid = ctx.streams.newId("midiw")
            val hub = ctx.streams
            val callback = object : MidiManager.DeviceCallback() {
                override fun onDeviceAdded(device: MidiDeviceInfo) = hub.emit(sid, "midi.added", describe(device))
                override fun onDeviceRemoved(device: MidiDeviceInfo) = hub.emit(sid, "midi.removed", describe(device))
            }
            @Suppress("DEPRECATION")
            mm.registerDeviceCallback(callback, Handler(Looper.getMainLooper()))
            hub.registerOrClose(sid, MidiWatch { mm.unregisterDeviceCallback(callback) }, QuilPermission.MIDI)
            JSONObject().put("sid", sid)
        }

        // id (de midi.list) ou bluetooth: endereço de um instrumento MIDI Bluetooth (exige também a permissão bluetooth).
        m["midi.open"] = BridgeMethod(QuilPermission.MIDI) { ctx, p ->
            val mm = manager(ctx)
            val opened = CompletableDeferred<MidiDevice?>()
            val handler = Handler(Looper.getMainLooper())
            val bt = p.optString("bluetooth", "")
            if (bt.isNotEmpty()) {
                NetAccess.need(ctx, QuilPermission.BLUETOOTH)
                if (!ctx.services.host.requestPermissions(QuilPermission.BLUETOOTH.androidPermissions, true)) throw BridgeException("android_permission_denied", "Bluetooth negado no Android")
                val adapter = (ctx.services.context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                if (adapter == null || !BluetoothAdapter.checkBluetoothAddress(bt)) throw BridgeException("bad_args", "Endereço Bluetooth inválido")
                withContext(Dispatchers.Main.immediate) { mm.openBluetoothDevice(adapter.getRemoteDevice(bt), { opened.complete(it) }, handler) }
            } else {
                val info = devices(mm).firstOrNull { it.id == p.optInt("id", -1) } ?: throw BridgeException("not_found", "Dispositivo MIDI não encontrado")
                withContext(Dispatchers.Main.immediate) { mm.openDevice(info, { opened.complete(it) }, handler) }
            }
            val device = withTimeoutOrNull(15_000) { opened.await() } ?: throw BridgeException("midi_error", "Não foi possível abrir o dispositivo")
            val info = device.info
            val inPort = if (info.inputPortCount > 0) device.openInputPort(p.optInt("toPort", 0)) else null
            val outPort = if (info.outputPortCount > 0) device.openOutputPort(p.optInt("fromPort", 0)) else null
            val sid = ctx.streams.newId("midi")
            val hub = ctx.streams
            outPort?.connect(object : MidiReceiver() {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                    hub.emit(sid, "midi.data", JSONObject().put("b64", Base64.encodeToString(msg, offset, count, Base64.NO_WRAP)).put("timestamp", timestamp / 1_000_000.0))
                }
            })
            hub.registerOrClose(sid, MidiSession(device, inPort, outPort), QuilPermission.MIDI)
            ctx.audit("midi", "open ${info.id}")
            JSONObject().put("sid", sid).put("canSend", inPort != null).put("canReceive", outPort != null).put("device", describe(info))
        }

        m["midi.send"] = BridgeMethod(QuilPermission.MIDI) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? MidiSession ?: throw BridgeException("bad_handle", "Dispositivo MIDI fechado")
            val port = s.toDevice ?: throw BridgeException("unsupported", "Este dispositivo não recebe dados")
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.isEmpty() || data.size > 65_536) throw BridgeException("bad_args", "Mensagem de 1 a 65536 bytes")
            val delay = p.optDouble("delayMs", 0.0).coerceIn(0.0, 60_000.0)
            withContext(Dispatchers.IO) {
                try {
                    if (delay > 0) port.send(data, 0, data.size, System.nanoTime() + (delay * 1_000_000).toLong()) else port.send(data, 0, data.size)
                } catch (e: IOException) {
                    throw BridgeException("midi_error", e.message?.take(160) ?: "Falha ao enviar")
                }
            }
            JSONObject()
        }
    }
}
