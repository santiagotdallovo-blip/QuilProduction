package com.santiovox.quilproduction.perf

import android.app.ActivityManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.view.Display
import android.view.InputDevice
import android.webkit.WebView
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.gecko.GeckoEngine
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.GpuProtocol
import com.santiovox.quilproduction.runtime.GpuSession
import com.santiovox.quilproduction.runtime.HardwareModule
import com.santiovox.quilproduction.runtime.HardwareProfile
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.runtime.ModelQualifier
import com.santiovox.quilproduction.runtime.NativeBridge
import com.santiovox.quilproduction.runtime.NativeRuntime
import com.santiovox.quilproduction.runtime.NativeRuntimeModule
import com.santiovox.quilproduction.runtime.OfflineVoice
import com.santiovox.quilproduction.runtime.IsolatedBinding
import com.santiovox.quilproduction.runtime.RuntimeExit
import com.santiovox.quilproduction.runtime.RuntimeSession
import com.santiovox.quilproduction.runtime.TermuxInternal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import com.santiovox.quilproduction.runtime.wipe

/**
 * V5 AD-05: a ficha técnica do aparelho. Cada linha é uma prova feita agora, neste aparelho, com o motor de verdade, e o resultado separa "funciona",
 * "não existe neste aparelho", "falhou" e "não executado". A ficha leva a versão do Quil, o resumo SHA-256 do APK, a arquitetura e a versão de cada motor,
 * e diz se é um aparelho ou um emulador. Não leva número de série, contas, rede nem os nomes dos apps.
 */
object DeviceCheck {
    enum class State(val id: String, val label: String) { OK("ok", "Funciona"), ABSENT("ausente", "Não existe aqui"), FAILED("falhou", "Falhou"), SKIPPED("nao_executado", "Não executado") }

    private class Answer(val state: State, val text: String, val data: JSONObject? = null)
    private class Check(val id: String, val group: String, val title: String, val limitMs: Long = 60_000, val run: suspend (Context) -> Answer)

    /** O que nenhuma prova automática alcança: precisa de uma pessoa, de outro aparelho ou de tempo. Vai escrito na ficha. */
    val BY_HAND = listOf(
        "Som saindo do alto-falante ou do fone", "Botões, gatilhos e vibração de um controle físico", "Samsung DeX num monitor", "Câmera, microfone e leitor de digital",
        "Programas do Windows com janela e som", "Um jogo por 20 minutos, com calor e bateria", "Conta da Steam e outras contas", "Transmissão de um computador",
    )

    fun emulator(): Boolean = Build.HARDWARE.lowercase().let { h -> listOf("ranchu", "goldfish", "cutf").any { it in h } } || Build.FINGERPRINT.startsWith("generic") || Build.PRODUCT.startsWith("sdk_")

    // ------------------------------------------------------------------ as provas

    private const val MODEL = "mobilenetv2-12.onnx"
    private var inference: JSONObject? = null

    private fun ms(v: Double) = String.format(java.util.Locale("pt", "BR"), "%.1f ms", v)
    private fun path(id: String): Check = Check("ia.$id", "Inteligência artificial", when (id) { "cpu" -> "Rede neural na CPU"; "xnnpack" -> "Rede neural na CPU otimizada"; else -> "Rede neural na NPU, DSP ou GPU" }, 180_000) { c ->
        val r = inference ?: withContext(Dispatchers.IO) {
            val f = File(c.cacheDir, "conferir/$MODEL").apply { parentFile!!.mkdirs() }; if (!f.isFile) c.assets.open("modelos/$MODEL").use { i -> f.outputStream().use(i::copyTo) }
            try { ModelQualifier.run(c, f, null, ModelQualifier.Options(driver = true)) } finally { f.delete() }
        }.also { inference = it }
        val all = r.getJSONArray("paths"); val p = (0 until all.length()).map(all::getJSONObject).first { it.getString("path") == id }; val s = p.getJSONObject("states")
        val speed = if (p.has("medianMs")) "Mediana ${ms(p.getDouble("medianMs"))}, 95% até ${ms(p.getDouble("p95Ms"))}, ${p.getJSONObject("memory").let { (it.getLong("runningKb") - it.getLong("beforeKb")).coerceAtLeast(0) / 1024 }} MB" else null
        when {
            !s.getBoolean("available") -> Answer(State.ABSENT, if (s.getBoolean("loaded")) "Este aparelho não oferece aos apps uma NPU, DSP ou GPU que rode redes neurais. O cálculo ficou na CPU." else s.optString("why").replaceFirstChar { it.uppercase() } + ".", p)
            speed == null -> Answer(State.FAILED, p.optString("problem"), p)
            !p.getBoolean("withinTolerance") -> Answer(State.FAILED, "O resultado se afasta do da CPU: $speed.", p)
            s.getString("executed") == "none" -> Answer(State.ABSENT, "Carregou, mas nenhum operador rodou nela.", p)
            else -> Answer(State.OK, "$speed. " + (if (id == "cpu") "É a referência." else "Mesmo resultado da CPU.") + (s.optJSONObject("fallback")?.let { " ${it.getInt("nodes")} de ${it.getInt("of")} operadores ficaram na CPU." } ?: ""), p)
        }
    }

    /** Conta y = 1,5x + 2 em 65.536 números na placa gráfica e confere todos. */
    private fun gpu(id: String, title: String, what: Int, ask: (String, (Any?) -> ByteArray) -> Pair<JSONObject, List<ByteArray>>): Check = Check("gpu.$id", "Placa gráfica", title) { c ->
        val n = 65_536; val raw = ByteBuffer.allocate(n * 4).order(ByteOrder.nativeOrder()).apply { repeat(n) { putFloat(it * 0.25f) } }.array()
        val (request, data) = ask("x") { raw }
        val session = IsolatedBinding.open { GpuSession(c, "conferir-${UUID.randomUUID()}") }
        val work = File(c.cacheDir, "gpu/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val a = File(work, "in.bin"); val b = File(work, "out.bin").apply { createNewFile() }; a.outputStream().use { o -> data.forEach(o::write) }
            val info = runCatching { session.request(when (what) { GpuProtocol.VK_RUN -> GpuProtocol.VK_INFO; GpuProtocol.CL_RUN -> GpuProtocol.CL_INFO; else -> GpuProtocol.INFO }, Bundle(), 20_000) }.getOrNull()
            val t = System.nanoTime()
            val reply = try {
                ParcelFileDescriptor.open(a, ParcelFileDescriptor.MODE_READ_ONLY).use { x -> ParcelFileDescriptor.open(b, ParcelFileDescriptor.MODE_READ_WRITE).use { y ->
                    session.request(what, Bundle().apply { putString("request", request.put("timeout", 20_000).toString()); putParcelable("in", x); putParcelable("out", y) }, 35_000)
                } }
            } catch (e: BridgeException) { return@Check if (e.code == "unsupported" || info?.optBoolean("available", true) == false) Answer(State.ABSENT, (info?.optString("reason")?.ifEmpty { null } ?: e.message.orEmpty()).take(300).replaceFirstChar { it.uppercase() }, info) else Answer(State.FAILED, e.message.orEmpty().take(300), info) }
            val took = (System.nanoTime() - t) / 1e6; HardwareModule.checkedOutputs(what, request, reply, b)
            val out = ByteBuffer.wrap(b.readBytes()).order(ByteOrder.nativeOrder()); val wrong = (0 until n).count { kotlin.math.abs(out.getFloat(it * 4) - (it * 0.25f * 1.5f + 2f)) > 0.01f }
            val name = gpuName(info); val soft = Regex("swiftshader|llvmpipe|lavapipe|pipe-cpu", RegexOption.IGNORE_CASE).containsMatchIn(info.toString())
            if (wrong > 0) Answer(State.FAILED, "$wrong de $n contas saíram erradas.", info)
            else Answer(State.OK, listOfNotNull(name, "65.536 contas certas em ${ms(took)}", if (soft) "é uma placa simulada pela CPU" else null).joinToString(", ") + ".", info)
        } finally { work.wipe(); withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { session.close() } }
    }
    private fun gpuName(o: JSONObject?): String? { if (o == null) return null; for (k in listOf("renderer", "deviceName", "device", "name")) o.opt(k)?.let { v -> if (v is String && v.isNotBlank()) return v.take(80) }
        for (k in o.keys()) when (val v = o.get(k)) { is JSONObject -> gpuName(v)?.let { return it }; is JSONArray -> if (v.length() > 0) v.optJSONObject(0)?.let(::gpuName)?.let { return it } }; return null }

    private val CHECKS: List<Check> = listOf(
        path("cpu"), path("xnnpack"), path("nnapi"),
        gpu("gles", "OpenGL ES 3.1", GpuProtocol.RUN) { x, d -> HardwareModule.gpuRequest(JSONObject().put("shader", "#version 310 es\nlayout(local_size_x=64) in;\nlayout(std430,binding=0) readonly buffer A{float a[];};\nlayout(std430,binding=1) writeonly buffer B{float b[];};\nvoid main(){uint i=gl_GlobalInvocationID.x;b[i]=a[i]*1.5+2.0;}")
            .put("dispatch", JSONArray(listOf(1024, 1, 1))).put("buffers", JSONArray(listOf(JSONObject().put("binding", 0).put("b64", x), JSONObject().put("binding", 1).put("size", 262144).put("read", true)))), d) },
        gpu("vulkan", "Vulkan", GpuProtocol.VK_RUN) { x, d -> HardwareModule.vulkanRequest(JSONObject().put("glsl", "#version 450\nlayout(local_size_x=64) in;\nlayout(std430,binding=0) readonly buffer A{float a[];};\nlayout(std430,binding=1) writeonly buffer B{float b[];};\nvoid main(){uint i=gl_GlobalInvocationID.x;b[i]=a[i]*1.5+2.0;}")
            .put("dispatch", JSONArray(listOf(1024, 1, 1))).put("buffers", JSONArray(listOf(JSONObject().put("b64", x), JSONObject().put("size", 262144).put("read", true)))), d) },
        gpu("opencl", "OpenCL", GpuProtocol.CL_RUN) { x, d -> HardwareModule.openclRequest(JSONObject().put("source", "__kernel void f(__global const float* a, __global float* b){ size_t i=get_global_id(0); b[i]=a[i]*1.5f+2.0f; }").put("kernel", "f")
            .put("global", JSONArray(listOf(65536))).put("args", JSONArray(listOf(JSONObject().put("buffer", JSONObject().put("b64", x)), JSONObject().put("buffer", JSONObject().put("size", 262144).put("read", true))))), d) },
        Check("motor.webview", "Motores", "Páginas (WebView)", 40_000) { c -> page(c) },
        Check("motor.gecko", "Motores", "Páginas (GeckoView)") { c -> if (File(c.applicationInfo.nativeLibraryDir, "libxul.so").isFile) Answer(State.SKIPPED, "Veio com o Quil (${GeckoEngine.VERSION}). Abra um app com ele para testar.") else Answer(State.ABSENT, "O GeckoView não tem versão para este processador.") },
        Check("motor.linux", "Motores", "Linux do Quil", 240_000) { c -> linux(c) },
        Check("seguranca.barreira", "Armazenamento e segurança", "Barreira entre os apps no Linux") { _ ->
            val v = com.santiovox.quilproduction.runtime.NativeSpawn.barrier; val data = JSONObject().put("landlock", v)
            if (com.santiovox.quilproduction.runtime.NativeSpawn.walled) Answer(State.OK, "O kernel impede cada programa de sair dos arquivos do próprio app (Landlock, versão $v).", data)
            else Answer(State.ABSENT, "Este aparelho não oferece a barreira do kernel (exige Linux 5.19). Autorize no Linux só apps em que você confia.", data)
        },
        Check("motor.node", "Motores", "Node.js") { c -> program(c, NativeRuntimeModule.NODE, "console.log(process.version + ' ' + [3,1,2].sort().join(''))", "123") },
        Check("motor.python", "Motores", "Python") { c -> program(c, NativeRuntimeModule.PYTHON, "import sys, json\nprint(sys.version.split()[0], json.dumps(sum(range(101))))", "5050") },
        Check("motor.programas", "Motores", "Programas do Windows e do DOS") { _ -> Answer(State.SKIPPED, "Importe um programa e abra: cada um pede um motor diferente.") },
        Check("dados.disco", "Armazenamento e segurança", "Gravação confirmada") { c ->
            val f = File(c.cacheDir, "conferir-${UUID.randomUUID()}.bin"); try { val b = ByteArray(4 shl 20) { (it * 31).toByte() }; val t = System.nanoTime(); RandomAccessFile(f, "rw").use { r -> repeat(8) { r.write(b) }; r.fd.sync() }; val s = (System.nanoTime() - t) / 1e9
                val same = f.inputStream().use { i -> val x = ByteArray(b.size); (0 until 8).all { var n = 0; while (n < x.size) { val k = i.read(x, n, x.size - n); if (k < 0) break; n += k }; x.contentEquals(b) } }
                if (same) Answer(State.OK, "${(32 / s).toInt()} MB por segundo; a leitura confere.") else Answer(State.FAILED, "O que foi lido não é o que foi gravado.") } finally { f.delete() }
        },
        Check("dados.cofre", "Armazenamento e segurança", "Cofre de chaves do Android") { c -> keystore(c) },
        Check("dados.busca", "Armazenamento e segurança", "Banco de dados com busca em texto") { c ->
            android.database.sqlite.SQLiteDatabase.create(null).use { d -> val v = d.rawQuery("select sqlite_version()", null).use { it.moveToFirst(); it.getString(0) }
                val f5 = runCatching { d.execSQL("create virtual table t using fts5(x)") }.isSuccess; Answer(State.OK, "SQLite $v do Android" + (if (f5) ", com FTS5." else ". Ele não tem FTS5: os apps usam o SQLite do Quil, que tem.")) }
        },
        Check("som.voz", "Som", "Voz sem internet") { c ->
            val f = File(c.cacheDir, "conferir-voz.wav"); try { val v = OfflineVoice.byId(c, OfflineVoice.PREFIX + "pt-br") ?: OfflineVoice.match(c, "pt-BR") ?: return@Check Answer(State.FAILED, "A voz em português não abriu.")
                val t = System.nanoTime(); OfflineVoice.toWav(c, "Este aparelho fala sem internet.", OfflineVoice.Options(v), f); val s = (System.nanoTime() - t) / 1e6; if (f.length() > 20_000) Answer(State.OK, "Frase pronta em ${ms(s)}.") else Answer(State.FAILED, "A voz não gerou som.") } finally { f.delete() }
        },
        Check("som.saida", "Som", "Saída de som") { c ->
            val a = c.getSystemService(AudioManager::class.java); val rate = a.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull(); val frames = a.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull(); val pm = c.packageManager
            val low = pm.hasSystemFeature("android.hardware.audio.low_latency"); val outs = a.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            if (outs.isEmpty()) Answer(State.ABSENT, "O Android não informa nenhuma saída.") else Answer(State.OK, "$rate Hz, blocos de $frames quadros" + (if (rate != null && frames != null) " (${ms(frames * 1000.0 / rate)})" else "") + (if (low) ", baixa latência declarada." else ", sem baixa latência declarada."), JSONObject().put("sampleRate", rate).put("framesPerBuffer", frames).put("lowLatency", low).put("proAudio", pm.hasSystemFeature("android.hardware.audio.pro")))
        },
        Check("entrada.controle", "Tela e controles", "Controles de jogo") { _ ->
            val pads = InputDevice.getDeviceIds().toList().mapNotNull(InputDevice::getDevice).filter { !it.isVirtual && (it.supportsSource(InputDevice.SOURCE_GAMEPAD) || it.supportsSource(InputDevice.SOURCE_JOYSTICK)) }
            if (pads.isEmpty()) Answer(State.SKIPPED, "Nenhum ligado agora.") else Answer(State.OK, pads.joinToString { it.name } + ".", JSONObject().put("pads", JSONArray(pads.map { p -> JSONObject().put("name", p.name).put("vendor", p.vendorId).put("product", p.productId).put("axes", p.motionRanges.size).put("vibrates", vibrates(p)) })))
        },
        Check("entrada.tela", "Tela e controles", "Tela") { c -> screen(c) },
        Check("energia.calor", "Energia", "Leitura de calor") { c -> val t = HardwareProfile.thermal(c); val h = t.opt("headroom10s"); if (t.optInt("statusCode") < 0) Answer(State.ABSENT, "O Android 8 e o 9 não informam o nível de calor.", t) else Answer(State.OK, "Nível agora: ${DeviceMeter.thermalLabel(t.optInt("statusCode"))}" + (if (h is Number) "; folga informada." else "; sem a folga até o limite."), t) },
        Check("energia.adpf", "Energia", "Ajuste fino de desempenho (ADPF)") { c -> if (Build.VERSION.SDK_INT < 31) Answer(State.ABSENT, "Começou no Android 12.") else {
            val m = c.getSystemService(android.os.PerformanceHintManager::class.java); val s = m?.createHintSession(intArrayOf(android.os.Process.myTid()), 16_666_666L); s?.close()
            if (s == null) Answer(State.ABSENT, "O fabricante não ligou este recurso.") else Answer(State.OK, "O Android aceita dicas de ritmo dos jogos.") } },
    )

    @Suppress("DEPRECATION") private fun vibrates(p: InputDevice) = if (Build.VERSION.SDK_INT >= 31) p.vibratorManager.vibratorIds.isNotEmpty() else p.vibrator.hasVibrator()

    private const val PAGE = """(async()=>{const r={};try{const g=document.createElement('canvas').getContext('webgl2');r.webgl2=!!g;if(g){const e=g.getExtension('WEBGL_debug_renderer_info');r.gpu=e?g.getParameter(e.UNMASKED_RENDERER_WEBGL):''}
r.simd=WebAssembly.validate(new Uint8Array([0,97,115,109,1,0,0,0,1,5,1,96,0,1,123,3,2,1,0,10,10,1,8,0,65,0,253,15,253,98,11]));r.webgpu=!!(navigator.gpu&&await navigator.gpu.requestAdapter().catch(()=>null));
const t=performance.now();let x=0;for(let i=0;i<2e7;i++)x=(x*31+i)|0;r.js=performance.now()-t}catch(e){r.erro=String(e)}window.R=JSON.stringify(r)})();0"""

    private suspend fun page(c: Context): Answer = withContext(Dispatchers.Main) {
        val pack = WebView.getCurrentWebViewPackage() ?: return@withContext Answer(State.ABSENT, "Este Android está sem o WebView.")
        if (com.santiovox.quilproduction.runtime.WebViewFactory.fallsHere()) return@withContext Answer(State.FAILED, com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason().orEmpty())
        val w = WebView(c); val gone = CompletableDeferred<Unit>(); try {
            // sem isto, a queda do processo do navegador durante a conferência fecharia o Quil
            w.webViewClient = object : android.webkit.WebViewClient() { override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean { gone.complete(Unit); return true } }
            w.settings.javaScriptEnabled = true; w.loadDataWithBaseURL("https://conferir.invalid/", "<!doctype html><title>x</title>", "text/html", "utf-8", null); delay(600)
            suspend fun js(s: String) = CompletableDeferred<String>().let { d -> w.evaluateJavascript(s) { d.complete(it ?: "null") }; select { d.onAwait { it }; gone.onAwait { "null" } } }
            js(PAGE); var r = "null"; repeat(100) { if (r == "null" && !gone.isCompleted) { delay(150); r = js("window.R||null") } }
            val o = runCatching { JSONObject(JSONArray("[$r]").getString(0)) }.getOrNull() ?: return@withContext Answer(State.FAILED, "A página de prova não respondeu.")
            o.put("package", pack.packageName).put("version", pack.versionName)
            fun yes(k: String, name: String) = if (o.optBoolean(k)) name else "sem $name"
            Answer(if (o.has("erro")) State.FAILED else State.OK, "Versão ${pack.versionName}: ${yes("webgl2", "WebGL 2")}, ${yes("simd", "WebAssembly SIMD")}, ${yes("webgpu", "WebGPU")}.", o)
        } finally { w.destroy() }
    }

    private suspend fun linux(c: Context): Answer {
        LinuxBase.missing(c)?.let { return Answer(State.ABSENT, it) }
        val id = "conferiraparelho"; val t = System.nanoTime()
        try {
            val p = LinuxBase.ensure(c, id); val ready = (System.nanoTime() - t) / 1_000_000
            val r = TermuxInternal.runCapture(c, id, listOf("/bin/sh", "-c", "uname -m; echo $((6*7)); bash -c 'echo bash'"), "/", emptyMap(), false, null, 60_000, "conferir o aparelho", distro = LinuxBase.NAME)
            val out = String(r.stdout).trim().lines(); val data = JSONObject().put("installMs", ready).put("commandMs", r.ms).put("machine", out.firstOrNull())
            return if (r.code == 0 && out.drop(1) == listOf("42", "bash")) Answer(State.OK, "${LinuxBase.label(c)} em ${out[0]}: pronto em ${ready / 1000} s, comando em ${r.ms} ms.", data) else Answer(State.FAILED, "Terminou com ${r.code}: ${String(r.stderr).take(200)}", data)
        } finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { TermuxInternal.stopApp(id); TermuxInternal.deleteTree(File(c.filesDir, "termux/apps/$id")) } }
    }

    private suspend fun program(c: Context, e: NativeRuntime, code: String, want: String): Answer {
        e.missing(c)?.let { return Answer(State.ABSENT, "$it.") }
        val out = java.io.ByteArrayOutputStream(); val done = CompletableDeferred<RuntimeExit>(); val t = System.nanoTime()
        val s = IsolatedBinding.open { RuntimeSession(c, "conferir-${UUID.randomUUID()}", e.id, null, code, "[]", 30_000, 65_536, { _, d -> out.write(d) }, { _, _, _ -> throw BridgeException("denied", "a prova não usa a ponte") }, { done.complete(it) }) }
        try { s.write(null, eof = true); val x = done.await(); val text = out.toString("UTF-8").trim(); val took = (System.nanoTime() - t) / 1e6
            return if (x.code == 0 && text.endsWith(want)) Answer(State.OK, "Versão ${text.substringBefore(' ').removePrefix("v")}, resposta em ${ms(took)}.") else Answer(State.FAILED, "Terminou com ${x.code}: ${(x.error ?: text).take(200)}")
        } finally { s.close() }
    }

    private fun keystore(c: Context): Answer {
        val alias = "quil-conferir"; val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun make(strong: Boolean): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).apply { if (strong && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }.build())
        }.generateKey()
        try {
            val chip = Build.VERSION.SDK_INT >= 28 && c.packageManager.hasSystemFeature("android.hardware.strongbox_keystore") && runCatching { make(true) }.isSuccess
            val key = make(false); val e = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }; val secret = "confere".toByteArray(); val box = e.doFinal(secret)
            val back = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, e.iv)) }.doFinal(box)
            val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java) as KeyInfo
            @Suppress("DEPRECATION") val hard = if (Build.VERSION.SDK_INT >= 31) info.securityLevel in setOf(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_STRONGBOX, KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE) else info.isInsideSecureHardware
            return if (!back.contentEquals(secret)) Answer(State.FAILED, "O que foi cifrado não voltou igual.") else Answer(State.OK, when { chip -> "Chaves num chip de segurança próprio (StrongBox)."; hard -> "Chaves na área protegida do processador."; else -> "Chaves guardadas por software: este aparelho não usa área protegida." }, JSONObject().put("strongbox", chip).put("hardware", hard))
        } finally { runCatching { store.deleteEntry(alias) } }
    }

    private fun screen(c: Context): Answer {
        val d = c.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return Answer(State.ABSENT, "Sem tela.")
        val m = d.mode; val rates = d.supportedModes.map { Math.round(it.refreshRate) }.distinct().sorted(); val dpi = c.resources.configuration.densityDpi
        @Suppress("DEPRECATION") val hdr = d.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
        return Answer(State.OK, "${m.physicalWidth} × ${m.physicalHeight}, $dpi dpi, ${rates.joinToString(", ")} Hz" + (if (hdr) ", HDR." else "."), JSONObject().put("width", m.physicalWidth).put("height", m.physicalHeight).put("densityDpi", dpi).put("refreshRates", JSONArray(rates)).put("hdr", hdr)
            .put("smallestWidthDp", c.resources.configuration.smallestScreenWidthDp).put("touch", c.packageManager.hasSystemFeature("android.hardware.touchscreen")).put("tv", c.packageManager.hasSystemFeature("android.software.leanback")).put("fold", Build.VERSION.SDK_INT >= 30 && c.packageManager.hasSystemFeature("android.hardware.sensor.hinge_angle")))
    }

    // ------------------------------------------------------------------ a ficha

    private fun file(c: Context) = File(c.filesDir, "ficha/aparelho.json")
    fun last(c: Context): JSONObject? = runCatching { JSONObject(file(c).readText()) }.getOrNull()

    val count get() = CHECKS.size

    suspend fun run(c: Context, step: (done: Int, title: String) -> Unit): JSONObject = withContext(Dispatchers.IO) {
        inference = null; val items = JSONArray(); val from = System.currentTimeMillis()
        for ((i, k) in CHECKS.withIndex()) {
            step(i, k.title); val t = System.nanoTime()
            val a = try { withTimeout(k.limitMs) { k.run(c) } } catch (_: TimeoutCancellationException) { Answer(State.FAILED, "Passou de ${k.limitMs / 1000} segundos.") } catch (e: CancellationException) { throw e } catch (e: Throwable) { Answer(State.FAILED, (e.message ?: e.javaClass.simpleName).take(300)) }
            items.put(JSONObject().put("id", k.id).put("group", k.group).put("title", k.title).put("state", a.state.id).put("text", a.text).put("ms", (System.nanoTime() - t) / 1_000_000).put("data", a.data ?: JSONObject.NULL))
        }
        val apk = File(c.applicationInfo.sourceDir); val d = MessageDigest.getInstance("SHA-256"); step(CHECKS.size, "Identidade do Quil")
        apk.inputStream().use { s -> val b = ByteArray(1 shl 20); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }
        val memory = ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val sheet = JSONObject().put("format", "quil-device-sheet/1").put("at", from).put("tookMs", System.currentTimeMillis() - from)
            .put("environment", if (emulator()) "emulador" else if (NativeBridge.translated(c)) "aparelho com tradução de processador" else "aparelho")
            .put("quil", JSONObject().put("version", BuildConfig.VERSION_NAME).put("code", BuildConfig.VERSION_CODE).put("debug", BuildConfig.DEBUG).put("apkSha256", d.digest().joinToString("") { "%02x".format(it) }).put("apkBytes", apk.length()).put("abi", NativeBridge.processAbi()))
            .put("engines", JSONObject().put("webview", WebView.getCurrentWebViewPackage()?.versionName ?: JSONObject.NULL).put("gecko", GeckoEngine.VERSION).put("node", NativeRuntimeModule.NODE.version).put("python", NativeRuntimeModule.PYTHON.version).put("linux", LinuxBase.version(c)))
            .put("profile", HardwareProfile.profile(c).apply { remove("codecs") }).put("ramMb", memory.totalMem / 1048576).put("lowRam", c.getSystemService(ActivityManager::class.java).isLowRamDevice)
            .put("sustained", c.getSystemService(PowerManager::class.java).isSustainedPerformanceModeSupported).put("checks", items).put("byHand", JSONArray(BY_HAND))
        inference = null
        file(c).apply { parentFile!!.mkdirs() }.writeText(sheet.toString()); sheet
    }

    fun items(s: JSONObject): List<JSONObject> = s.getJSONArray("checks").let { a -> List(a.length(), a::getJSONObject) }
    fun state(o: JSONObject): State = State.entries.first { it.id == o.getString("state") }

    /** A ficha em texto, para ler ou colar. */
    fun text(s: JSONObject): String = buildString {
        val p = s.getJSONObject("profile"); val q = s.getJSONObject("quil"); val dev = p.getJSONObject("device"); val an = p.getJSONObject("android"); val soc = p.getJSONObject("soc")
        appendLine("FICHA DO APARELHO, Quil ${q.getString("version")} (${q.getInt("code")})")
        appendLine(java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale("pt", "BR")).format(s.getLong("at"))); appendLine()
        appendLine("Onde: ${s.getString("environment")}"); appendLine("Modelo: ${dev.getString("manufacturer")} ${dev.getString("model")}")
        appendLine("Processador: ${soc.opt("model")}, ${p.getJSONObject("cpu").getInt("cores")} núcleos, ${q.getString("abi")}"); appendLine("Memória: ${s.getLong("ramMb")} MB"); appendLine("Android ${an.getString("release")} (API ${an.getInt("sdk")}), páginas de ${an.getLong("pageSize") / 1024} KB")
        appendLine("APK: ${q.getString("apkSha256")}" + if (q.getBoolean("debug")) " (de testes)" else "")
        items(s).groupBy { it.getString("group") }.forEach { (g, l) -> appendLine(); appendLine(g.uppercase()); l.forEach { appendLine("- ${it.getString("title")}: ${state(it).label}. ${it.getString("text")}") } }
        appendLine(); appendLine("SÓ UMA PESSOA CONFERE"); s.getJSONArray("byHand").let { a -> for (i in 0 until a.length()) appendLine("- ${a.getString(i)}") }
    }
}
