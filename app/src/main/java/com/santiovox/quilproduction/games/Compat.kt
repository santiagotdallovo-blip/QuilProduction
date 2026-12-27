package com.santiovox.quilproduction.games

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.BridgeMethod
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Banco de compatibilidade (AD-16): o que aconteceu quando cada programa abriu, com o aparelho, a GPU, o motor e as opções. `Quil.compat.record` só
 * escreve sobre o próprio app e só até "iniciou"; "chegou ao menu", "jogável" e "validado" são afirmações da pessoa, feitas na tela do Quil.
 */
object Compat {
    @Volatile private var gpu: JSONObject? = null

    /** Nome e driver da GPU, lidos uma vez de um contexto mínimo. */
    internal fun gpu(): JSONObject = gpu ?: synchronized(this) {
        gpu ?: runCatching {
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY); EGL14.eglInitialize(d, IntArray(2), 0, IntArray(2), 1)
            val cfg = arrayOfNulls<EGLConfig>(1); EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, cfg, 0, 1, IntArray(1), 0)
            val ctx = EGL14.eglCreateContext(d, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0); val s = EGL14.eglCreatePbufferSurface(d, cfg[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            val before = Triple(EGL14.eglGetCurrentContext(), EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW), EGL14.eglGetCurrentSurface(EGL14.EGL_READ))
            EGL14.eglMakeCurrent(d, s, s, ctx)
            try { JSONObject().put("gpu", GLES20.glGetString(GLES20.GL_RENDERER) ?: "").put("driver", GLES20.glGetString(GLES20.GL_VERSION) ?: "") }
            finally { EGL14.eglMakeCurrent(d, before.second, before.third, before.first); EGL14.eglDestroySurface(d, s); EGL14.eglDestroyContext(d, ctx) }
        }.getOrDefault(JSONObject()).also { gpu = it }
    }

    /** O aparelho em que a prova foi feita, sem nada que identifique a pessoa. */
    fun device(c: Context): JSONObject = JSONObject(gpu().toString()).put("modelo", "${Build.MANUFACTURER} ${Build.MODEL}").put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "").put("android", Build.VERSION.SDK_INT)
        .put("chip", if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE).put("quil", com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION)

    fun json(r: CompatRecord): JSONObject = JSONObject().put("state", r.state.id).put("label", r.state.label).put("engine", r.engine).put("setup", r.setup).put("device", r.device).put("seconds", r.seconds).put("failure", r.failure).put("at", r.at).put("byPerson", r.byPerson)

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["compat.record"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context; val games = c.container.games; val app = ctx.app
            val opened = p.optBoolean("opened"); val failure = p.optString("failure").take(500); val seconds = p.optLong("seconds").coerceIn(0, 7 * 24 * 3600)
            val engine = p.optString("engine").trim(); if (engine.isEmpty()) throw BridgeException("bad_args", "engine: o motor que abriu o programa")
            val id = games.store.byApp(app.id) ?: games.store.add(Shop.LOCAL, app.id, app.name).also { games.store.link(it, app.id, app.sizeBytes) }
            val state = if (opened) CompatState.STARTED else CompatState.INSTALLED
            JSONObject().put("id", games.store.record(id, app.id, state, engine, p.optJSONObject("setup") ?: JSONObject(), device(c), seconds, failure, false, same = p.optLong("id"))).put("state", state.id)
        }
        m["compat.list"] = BridgeMethod { ctx, _ ->
            val s = ctx.services.context.container.games.store; val id = s.byApp(ctx.app.id)
            JSONObject().put("records", JSONArray(if (id == null) emptyList<JSONObject>() else s.records(id).map(::json)))
        }
    }
}

/** Tudo da biblioteca de jogos, criado só quando algo a usa. */
class Games(context: Context, scope: kotlinx.coroutines.CoroutineScope) {
    val store = GameStore(context)
    val steam by lazy { Steam(context, store) }
    val saves = GameSaves(context, store)
    val covers by lazy { Covers(context) }
    val installer by lazy { GameInstaller(context, store, saves, scope) }

    init { val apps = context.container.repository; scope.launch { apps.observeAll().map { l -> l.map { it.id to it.name } }.distinctUntilChanged().collect { store.followApps { apps.observeAll().first() } } } }
}
