package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.UUID

private class CloseAll(private val actions: List<() -> Unit>) : Closeable {
    override fun close() {
        actions.forEach { runCatching(it) }
    }
}

/** Eventos do sistema, recursos do aparelho, lanterna, atalhos do Android, compartilhamento, captura e impressão. */
object SystemModule {
    private val EVENT_TYPES = setOf("network", "battery", "power", "screen", "thermal", "memory", "audio")

    fun networkState(c: Context): JSONObject {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val type = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        return JSONObject().put("type", type)
            .put("online", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            .put("metered", !(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ?: true))
            .put("downKbps", caps?.linkDownstreamBandwidthKbps ?: 0).put("upKbps", caps?.linkUpstreamBandwidthKbps ?: 0)
    }

    private fun batteryJson(i: Intent): JSONObject {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return JSONObject().put("level", if (level >= 0 && scale > 0) level * 100.0 / scale else -1.0)
            .put("charging", status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
            .put("plugged", when (plugged) { BatteryManager.BATTERY_PLUGGED_AC -> "ac"; BatteryManager.BATTERY_PLUGGED_USB -> "usb"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"; else -> "none" })
            .put("temperatureC", i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
    }

    private fun thermalName(s: Int) = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(s) { "unknown" }

    private fun startEvents(ctx: BridgeContext, types: Set<String>): String {
        val c = ctx.services.context
        val sid = ctx.streams.newId("evt")
        val hub = ctx.streams
        val cleanup = ArrayList<() -> Unit>()
        val main = Handler(Looper.getMainLooper())
        fun emit(type: String, data: JSONObject) = hub.emit(sid, "sys.event", JSONObject().put("type", type).put("data", data))
        fun receiver(filter: IntentFilter, onIntent: (Intent) -> Unit) {
            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = onIntent(intent)
            }
            ContextCompat.registerReceiver(c, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            cleanup += { c.unregisterReceiver(r) }
        }
        if ("network" in types) {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            var last = ""
            fun changed() = main.post {
                val state = networkState(c)
                val key = "${state.optString("type")}|${state.optBoolean("online")}|${state.optBoolean("metered")}"
                if (key != last) { last = key; emit("network", state) }
            }
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { changed() }
                override fun onLost(network: Network) { changed() }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { changed() }
            }
            cm.registerDefaultNetworkCallback(cb)
            cleanup += { cm.unregisterNetworkCallback(cb) }
            changed()
        }
        if ("battery" in types) {
            var last = ""
            receiver(IntentFilter(Intent.ACTION_BATTERY_CHANGED)) { i ->
                val b = batteryJson(i)
                val key = "${b.optInt("level")}|${b.optBoolean("charging")}|${b.optString("plugged")}"
                if (key != last) { last = key; emit("battery", b) }
            }
        }
        val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
        if ("power" in types) {
            receiver(IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)) { emit("power", JSONObject().put("powerSave", pm.isPowerSaveMode)) }
        }
        if ("screen" in types) {
            receiver(IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }) { i ->
                emit("screen", JSONObject().put("state", when (i.action) { Intent.ACTION_SCREEN_ON -> "on"; Intent.ACTION_SCREEN_OFF -> "off"; else -> "unlocked" }))
            }
        }
        if ("thermal" in types) {
            if (Build.VERSION.SDK_INT >= 29) {
                val l = PowerManager.OnThermalStatusChangedListener { s -> emit("thermal", JSONObject().put("status", thermalName(s))) }
                pm.addThermalStatusListener(c.mainExecutor, l)
                cleanup += { pm.removeThermalStatusListener(l) }
            } else {
                // avisa uma vez, em vez de ficar calado: o Android 8 e 9 não têm essa informação
                main.post { emit("thermal", JSONObject().put("status", "unsupported")) }
            }
        }
        if ("memory" in types) {
            val cb = object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit
                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = emit("memory", JSONObject().put("level", "low"))
                override fun onTrimMemory(level: Int) = emit("memory", JSONObject().put("level", level))
            }
            c.registerComponentCallbacks(cb)
            cleanup += { c.unregisterComponentCallbacks(cb) }
        }
        if ("audio" in types) {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            fun devices(a: Array<out AudioDeviceInfo>) = JSONArray(a.map { JSONObject().put("name", it.productName.toString()).put("type", it.type).put("output", it.isSink) })
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = emit("audio", JSONObject().put("added", devices(addedDevices)))
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = emit("audio", JSONObject().put("removed", devices(removedDevices)))
            }
            am.registerAudioDeviceCallback(cb, main)
            cleanup += { am.unregisterAudioDeviceCallback(cb) }
        }
        hub.registerOrClose(sid, CloseAll(cleanup))
        return sid
    }

    private fun resources(c: Context): JSONObject {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(c.filesDir.path)
        val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
        return JSONObject()
            .put("memory", JSONObject().put("totalBytes", mem.totalMem).put("availableBytes", mem.availMem).put("low", mem.lowMemory).put("appHeapMaxBytes", Runtime.getRuntime().maxMemory()))
            .put("storage", JSONObject().put("totalBytes", stat.totalBytes).put("freeBytes", stat.availableBytes))
            .put("thermal", if (Build.VERSION.SDK_INT >= 29) thermalName(pm.currentThermalStatus) else "unknown")
            .put("powerSave", pm.isPowerSaveMode).put("interactive", pm.isInteractive)
            .put("ignoringBatteryOptimizations", pm.isIgnoringBatteryOptimizations(c.packageName))
    }

    private fun capabilities(c: Context): JSONObject {
        val pm = c.packageManager
        val features = pm.systemAvailableFeatures.mapNotNull { it.name }.sorted()
        fun has(f: String) = pm.hasSystemFeature(f)
        val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
        return JSONObject()
            .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList())).put("pageSizeBytes", pageSize)
            .put("hardware", JSONObject()
                .put("bluetooth", has(PackageManager.FEATURE_BLUETOOTH)).put("bluetoothLe", has(PackageManager.FEATURE_BLUETOOTH_LE))
                .put("usbHost", has(PackageManager.FEATURE_USB_HOST)).put("nfc", has(PackageManager.FEATURE_NFC))
                .put("midi", has(PackageManager.FEATURE_MIDI)).put("camera", has(PackageManager.FEATURE_CAMERA_ANY))
                .put("flash", has(PackageManager.FEATURE_CAMERA_FLASH)).put("microphone", has(PackageManager.FEATURE_MICROPHONE))
                .put("gps", has(PackageManager.FEATURE_LOCATION_GPS)).put("telephony", has(PackageManager.FEATURE_TELEPHONY))
                .put("fingerprint", has(PackageManager.FEATURE_FINGERPRINT)).put("ar", has("android.hardware.camera.ar"))
                .put("vulkan", has(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)).put("opengles3", true))
            .put("features", JSONArray(features))
    }

    private val SETTINGS = mapOf(
        "wifi" to Settings.ACTION_WIFI_SETTINGS, "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS, "nfc" to Settings.ACTION_NFC_SETTINGS,
        "battery" to Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS, "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "date" to Settings.ACTION_DATE_SETTINGS, "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "security" to Settings.ACTION_SECURITY_SETTINGS, "data" to Settings.ACTION_DATA_ROAMING_SETTINGS,
        "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS, "notifications" to Settings.ACTION_APP_NOTIFICATION_SETTINGS,
        "app" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "tts" to "com.android.settings.TTS_SETTINGS",
    )

    private fun phone(raw: String): String {
        val n = raw.filter { it.isDigit() || it in "+*#," }
        if (n.isEmpty() || n.length > 40) throw BridgeException("bad_args", "Número inválido")
        // Códigos USSD/MMI (*#...) podem executar ações na operadora: não são discados por apps.
        if (n.contains('*') || n.contains('#')) throw BridgeException("blocked", "Códigos com * ou # não são permitidos")
        return n
    }

    private suspend fun startActivity(ctx: BridgeContext, intent: Intent) {
        withContext(Dispatchers.Main.immediate) {
            try {
                ctx.services.context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: android.content.ActivityNotFoundException) {
                throw BridgeException("unsupported", "Nenhum app do aparelho atende este pedido")
            }
        }
    }

    /** Copia arquivos do app para uma pasta de compartilhamento e devolve Uris que outros apps podem LER. */
    private suspend fun shareableUris(ctx: BridgeContext, p: JSONObject, paths: List<String>): List<Pair<Uri, String>> {
        val files = paths.map { FsModule.resolve(ctx, JSONObject().put("scope", p.optString("scope", "private")).put("path", it)) }
        val context = ctx.services.context
        return withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "share/${ctx.app.id}/${UUID.randomUUID()}").apply { mkdirs() }
            // pastas de compartilhamentos antigos (mais de 1 dia)
            dir.parentFile?.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000L }?.forEach { it.wipe() }
            var total = 0L
            files.map { f ->
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado: ${f.name}")
                total += f.length()
                if (total > 512L * 1024 * 1024) throw BridgeException("too_large", "Compartilhamento limitado a 512 MB")
                val copy = File(dir, SafeNames.fileName(f.name))
                f.copyTo(copy, overwrite = true)
                FileProvider.getUriForFile(context, context.packageName + ".fileprovider", copy) to MimeTypes.forName(f.name)
            }
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["events.start"] = BridgeMethod { ctx, p ->
            val types = p.optJSONArray("types")?.let { a -> (0 until a.length()).map { a.optString(it) } }?.toSet() ?: EVENT_TYPES
            val unknown = types - EVENT_TYPES
            if (unknown.isNotEmpty()) throw BridgeException("bad_args", "Tipos desconhecidos: ${unknown.joinToString()}. Use ${EVENT_TYPES.joinToString()}")
            if (ctx.streams.countPrefix("evt") >= 8) throw BridgeException("limit_reached", "Ouvintes demais (máx. 8)")
            JSONObject().put("sid", withContext(Dispatchers.Main.immediate) { startEvents(ctx, types) })
        }

        m["device.resources"] = BridgeMethod { ctx, _ -> withContext(Dispatchers.IO) { resources(ctx.services.context) } }
        m["device.capabilities"] = BridgeMethod { ctx, _ -> withContext(Dispatchers.IO) { capabilities(ctx.services.context) } }

        // Lanterna: fica ligada enquanto o canal existir (fecha o app, apaga).
        m["device.torch"] = BridgeMethod { ctx, _ ->
            val cm = ctx.services.context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: throw BridgeException("unsupported", "Este aparelho não tem lanterna")
            val sid = ctx.streams.newId("torch")
            try {
                cm.setTorchMode(id, true)
            } catch (e: android.hardware.camera2.CameraAccessException) {
                throw BridgeException("busy", "A câmera está em uso: ${e.message?.take(100)}")
            }
            ctx.streams.registerOrClose(sid, CloseAll(listOf<() -> Unit>({ cm.setTorchMode(id, false) })))
            JSONObject().put("sid", sid)
        }

        m["device.telephony"] = BridgeMethod { ctx, _ ->
            val tm = ctx.services.context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val phoneType = when (tm.phoneType) { TelephonyManager.PHONE_TYPE_GSM -> "gsm"; TelephonyManager.PHONE_TYPE_CDMA -> "cdma"; TelephonyManager.PHONE_TYPE_SIP -> "sip"; else -> "none" }
            JSONObject().put("phoneType", phoneType).put("operator", tm.networkOperatorName).put("country", tm.networkCountryIso)
                .put("simOperator", tm.simOperatorName).put("simReady", tm.simState == TelephonyManager.SIM_STATE_READY)
                .put("roaming", tm.isNetworkRoaming)
        }

        m["system.settings"] = BridgeMethod { ctx, p ->
            val page = p.optString("page", "app")
            val action = SETTINGS[page] ?: throw BridgeException("bad_args", "Página desconhecida. Use ${SETTINGS.keys.joinToString()}")
            val i = Intent(action)
            if (page == "app") i.data = Uri.fromParts("package", ctx.services.context.packageName, null)
            if (page == "notifications") i.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.services.context.packageName)
            startActivity(ctx, i)
            JSONObject()
        }
        m["system.dial"] = BridgeMethod { ctx, p ->
            startActivity(ctx, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone(p.optString("number")), null)))
            JSONObject()
        }
        m["system.composeSms"] = BridgeMethod { ctx, p ->
            val i = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone(p.optString("number")), null))
            i.putExtra("sms_body", p.optString("body", "").take(2000))
            startActivity(ctx, i)
            JSONObject()
        }
        m["system.composeEmail"] = BridgeMethod { ctx, p ->
            val to = p.optJSONArray("to")?.let { a -> (0 until minOf(a.length(), 50)).map { a.optString(it) } } ?: listOfNotNull(p.optString("to", "").takeIf { it.isNotEmpty() })
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                .putExtra(Intent.EXTRA_EMAIL, to.toTypedArray())
                .putExtra(Intent.EXTRA_SUBJECT, p.optString("subject", "").take(500))
                .putExtra(Intent.EXTRA_TEXT, p.optString("body", "").take(50_000))
            startActivity(ctx, i)
            JSONObject()
        }

        m["system.openFile"] = BridgeMethod { ctx, p ->
            val (uri, mime) = shareableUris(ctx, p, listOf(p.optString("path"))).single()
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, p.optString("mime", "").ifEmpty { mime }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(ctx, Intent.createChooser(i, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            JSONObject()
        }
        m["share.file"] = BridgeMethod { ctx, p ->
            val paths = p.optJSONArray("paths")?.let { a -> (0 until minOf(a.length(), 20)).map { a.optString(it) } }.orEmpty()
            if (paths.isEmpty()) throw BridgeException("bad_args", "Informe paths")
            val items = shareableUris(ctx, p, paths)
            val i = if (items.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, items[0].first).setType(items[0].second)
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.first }))
                    .setType(items.map { it.second }.distinct().singleOrNull() ?: "*/*")
            }
            p.optString("text", "").takeIf { it.isNotEmpty() }?.let { i.putExtra(Intent.EXTRA_TEXT, it.take(10_000)) }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri("", items[0].first).apply { items.drop(1).forEach { addItem(android.content.ClipData.Item(it.first)) } }
            startActivity(ctx, Intent.createChooser(i, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            JSONObject().put("shown", true)
        }

        // Foto da própria tela do app (nunca de outros apps).
        m["screen.capture"] = BridgeMethod { ctx, p ->
            val path = p.optString("path", "").ifEmpty { "captures/${System.currentTimeMillis()}.png" }
            val target = FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", path))
            val bmp = withContext(Dispatchers.Main.immediate) { ctx.services.host.captureScreen() }
                ?: throw BridgeException("unavailable", "Não foi possível capturar (o app precisa estar visível e em tela cheia do Quil)")
            withContext(Dispatchers.IO) {
                target.parentFile?.mkdirs()
                val jpeg = path.endsWith(".jpg", true) || path.endsWith(".jpeg", true)
                target.outputStream().use { bmp.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 90, it) }
                JSONObject().put("path", path).put("width", bmp.width).put("height", bmp.height).put("size", target.length())
            }
        }

        m["print.page"] = BridgeMethod { ctx, p ->
            val name = p.optString("name", "").take(80).ifBlank { ctx.app.name }
            val ok = withContext(Dispatchers.Main.immediate) { ctx.services.host.printPage(name) }
            if (!ok) throw BridgeException("unavailable", "Impressão só com o app aberto em tela cheia no Quil")
            JSONObject()
        }
    }
}
