package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.Intent
import com.google.ar.core.ArCoreApk
import com.santiovox.quilproduction.ArActivity
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** `Quil.ar`: medições com ARCore numa tela nativa. O app recebe só pontos e distâncias, nunca a imagem. */
object ArModule {
    private suspend fun availability(ctx: BridgeContext): ArCoreApk.Availability = withContext(Dispatchers.Main.immediate) {
        var a = ArCoreApk.getInstance().checkAvailability(ctx.services.context)
        var tries = 0
        while (a == ArCoreApk.Availability.UNKNOWN_CHECKING && tries++ < 20) {
            delay(200)
            a = ArCoreApk.getInstance().checkAvailability(ctx.services.context)
        }
        a
    }

    /** Onde a câmera pode ser desenhada, por app aberto: a caixa da tela e a página. Só na thread principal. */
    private val holders = java.util.concurrent.ConcurrentHashMap<String, Pair<android.widget.FrameLayout, android.webkit.WebView>>()
    /** Sem o WebView não há câmera atrás da página: o GeckoView não desenha página transparente. */
    fun attach(appId: String, holder: android.widget.FrameLayout, page: android.webkit.WebView?) { if (page != null) { holders[appId] = holder to page; opaque.remove(appId) } else opaque.add(appId) }
    private val opaque = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    fun detach(appId: String, holder: android.widget.FrameLayout) {
        if (holders[appId]?.first !== holder) return
        holders.remove(appId)
        open.remove(appId)?.close() // app mantido em segundo plano: a câmera não fica presa a uma tela que já saiu
    }

    private val open = java.util.concurrent.ConcurrentHashMap<String, ArLayer>()

    /** Só para os testes: o emulador não tem ARCore. */
    @Volatile internal var testSource: (() -> ArSource)? = null

    private suspend fun arCore(ctx: BridgeContext, activity: androidx.activity.ComponentActivity, depth: Boolean): ArSource {
        if (!availability(ctx).isSupported) throw BridgeException("unsupported", "Este aparelho não suporta ARCore")
        return withContext(Dispatchers.Main.immediate) {
            if (!ArNotice.ask(activity)) throw BridgeException("cancelled", "Cancelado pelo usuário")
            try {
                if (ArCoreApk.getInstance().requestInstall(activity, true) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    throw BridgeException("ar_install", "O Google Play vai instalar o Google Play Services para RA. Volte ao app quando terminar e tente de novo.")
                }
                ArCoreSource(activity, depth)
            } catch (e: BridgeException) {
                throw e
            } catch (e: com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException) {
                throw BridgeException("ar_unavailable", "A instalação do Google Play Services para RA foi recusada")
            } catch (e: Exception) {
                throw BridgeException("ar_unavailable", "Realidade aumentada indisponível: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Ângulo de visão (graus) do lado maior e do menor da câmera traseira principal, do que o fabricante informa. Sem permissão. */
    private fun cameraFov(c: android.content.Context): JSONObject? = runCatching {
        val cm = c.getSystemService(android.hardware.camera2.CameraManager::class.java)
        val k = android.hardware.camera2.CameraCharacteristics.LENS_FACING
        val info = cm.cameraIdList.map { cm.getCameraCharacteristics(it) }.firstOrNull { it.get(k) == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK } ?: return null
        val f = info.get(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!![0]
        val s = info.get(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)!!
        fun deg(size: Float) = Math.round(Math.toDegrees(2 * Math.atan(size / 2.0 / f)) * 10) / 10.0
        val long = deg(maxOf(s.width, s.height)); val short = deg(minOf(s.width, s.height))
        if (long !in 30.0..130.0) null else JSONObject().put("long", long).put("short", short)
    }.getOrNull()

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["ar.status"] = BridgeMethod { ctx, _ ->
            val a = availability(ctx)
            JSONObject().put("supported", a.isSupported || testSource != null)
                .put("installed", a == ArCoreApk.Availability.SUPPORTED_INSTALLED || testSource != null)
                .put("state", a.name.lowercase())
                .put("declared", QuilPermission.CAMERA.id in ctx.app.declaredPermissions)
                .put("cameraFov", cameraFov(ctx.services.context) ?: JSONObject.NULL)
                .put("motion", ctx.services.context.getSystemService(android.hardware.SensorManager::class.java).let { it.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR) ?: it.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR) } != null)
        }
        // Sessão atrás da página: a câmera do ARCore por baixo e a página transparente por cima. O SDK cuida da queda para câmera + sensores.
        m["ar.open"] = BridgeMethod(QuilPermission.CAMERA) { ctx, p ->
            val activity = ctx.services.host.hostActivity as? androidx.activity.ComponentActivity ?: throw BridgeException("unavailable_floating", "A realidade aumentada precisa da tela do app aberta")
            if (ctx.app.id in opaque) throw BridgeException("unsupported", "No GeckoView a câmera não aparece atrás da página. Use mode: 'auto' (câmera e sensores) ou troque o motor deste app para WebView em Detalhes.")
            val layer = holders[ctx.app.id] ?: throw BridgeException("unavailable_floating", "A realidade aumentada precisa da tela do app aberta")
            ctx.streams.findPrefix("ar")?.let { ctx.streams.close(it) }
            if (!ctx.services.host.requestPermissions(QuilPermission.CAMERA.androidPermissions, true)) throw BridgeException("android_permission_denied", "Permissão de câmera negada no Android")
            val source = testSource?.invoke() ?: arCore(ctx, activity, p.optBoolean("depth"))
            ctx.audit("camera", "sessão de realidade aumentada")
            val sid = ctx.streams.newId("ar")
            val session = ArLayer(activity, layer.first, layer.second, source) { ev, d -> ctx.streams.emit(sid, ev, d) }
            withContext(Dispatchers.Main.immediate) { session.open() }
            open.put(ctx.app.id, session)?.close()
            ctx.streams.registerOrClose(sid, session, QuilPermission.CAMERA)
            JSONObject().put("sid", sid).put("mode", source.name).put("depth", (source as? ArCoreSource)?.depthOn ?: false)
        }
        fun session(ctx: BridgeContext, p: JSONObject) = ctx.streams.get(p.optString("sid")) as? ArLayer ?: throw BridgeException("bad_handle", "A sessão de realidade aumentada já foi fechada")
        fun point(p: JSONObject): FloatArray {
            val x = p.optDouble("x", Double.NaN); val y = p.optDouble("y", Double.NaN)
            if (x !in 0.0..1.0 || y !in 0.0..1.0) throw BridgeException("bad_args", "x e y vão de 0 a 1 (fração da tela)")
            return floatArrayOf(x.toFloat(), y.toFloat())
        }
        m["ar.hit"] = BridgeMethod { ctx, p ->
            val s = session(ctx, p); val at = point(p); val anchor = p.optBoolean("anchor")
            JSONObject().put("hits", s.onGl { _, _ -> s.hit(at[0], at[1], anchor) })
        }
        m["ar.watch"] = BridgeMethod { ctx, p ->
            val s = session(ctx, p); val id = p.optString("id").take(20)
            if (p.optBoolean("off")) s.watched.remove(id) else { if (s.watched.size >= 8 && !s.watched.containsKey(id)) throw BridgeException("limit_reached", "Até 8 pontos acompanhados"); s.watched[id] = point(p) }
            JSONObject()
        }
        m["ar.drop"] = BridgeMethod { ctx, p -> val s = session(ctx, p); s.onGl { _, _ -> s.drop(p.optString("id")) }; JSONObject() }
        m["ar.photo"] = BridgeMethod(QuilPermission.CAMERA) { ctx, p -> val s = session(ctx, p); s.onGl { _, _ -> s.photo() } }
        m["ar.measure"] = BridgeMethod(QuilPermission.CAMERA) { ctx, p ->
            // argumento errado é recusado ANTES de pedir a câmera ao usuário (antes era ajustado em silêncio para 1..100)
            if (p.has("maxPoints") && p.optInt("maxPoints", -1) !in 1..100) {
                throw BridgeException("bad_args", "maxPoints deve estar entre 1 e 100")
            }
            val a = availability(ctx)
            if (a.isUnsupported) throw BridgeException("unsupported", "Este aparelho não suporta ARCore")
            if (!ctx.services.host.requestPermissions(QuilPermission.CAMERA.androidPermissions, true)) {
                throw BridgeException("android_permission_denied", "Permissão de câmera negada no Android")
            }
            val intent = Intent(ctx.services.context, ArActivity::class.java)
                .putExtra(ArActivity.EXTRA_MAX_POINTS, p.optInt("maxPoints", 20))
            ctx.audit("camera", "medição com realidade aumentada")
            val r = withContext(Dispatchers.Main.immediate) { ctx.services.host.startForResult(intent) }
            if (r.resultCode == Activity.RESULT_FIRST_USER) {
                throw BridgeException(
                    r.data?.getStringExtra(ArActivity.EXTRA_ERROR) ?: "ar_unavailable",
                    r.data?.getStringExtra(ArActivity.EXTRA_MESSAGE) ?: "Falha na realidade aumentada",
                )
            }
            if (r.resultCode != Activity.RESULT_OK) throw BridgeException("cancelled", "Cancelado pelo usuário")
            JSONObject(r.data?.getStringExtra(ArActivity.EXTRA_RESULT) ?: "{}")
        }
    }
}
