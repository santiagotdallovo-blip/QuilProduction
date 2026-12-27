package com.santiovox.quilproduction.runtime

import android.os.Build
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** `Quil.capabilities()` e o registro de atividade do próprio app. */
object CatalogModule {
    fun register(m: MutableMap<String, BridgeMethod>) {
        m["capabilities.get"] = BridgeMethod { ctx, _ ->
            val permissions = JSONArray()
            QuilPermission.entries.forEach { p ->
                permissions.put(
                    JSONObject().put("id", p.id).put("title", p.title).put("risk", p.risk.name.lowercase())
                        .put("state", ctx.gate.peek(p).name.lowercase()).put("declared", p.id in ctx.app.declaredPermissions),
                )
            }
            val modules = JSONArray()
            ModuleCatalog.modules.forEach {
                modules.put(
                    JSONObject().put("namespace", it.namespace).put("status", it.status.id).put("permissions", JSONArray(it.permissions)).put("note", it.note),
                )
            }
            JSONObject()
                .put("sdk", BridgeMethods.SDK_VERSION)
                .put("androidSdk", Build.VERSION.SDK_INT)
                .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
                // bibliotecas nativas em uso e se rodam traduzidas (ver NativeBridge)
                .put("libraryAbi", NativeBridge.libraryAbi(ctx.services.context))
                .put("translated", NativeBridge.translated(ctx.services.context))
                .put("methods", JSONArray(ctx.methodNames))
                .put("modules", modules)
                .put("permissions", permissions)
                .put("unsupported", JSONArray(ModuleCatalog.unsupported.map { JSONObject().put("feature", it.first).put("alternative", it.second) }))
                .put("limits", JSONObject(ModuleCatalog.limits))
        }

        m["logs.read"] = BridgeMethod { ctx, p ->
            val limit = p.optInt("limit", 200).coerceIn(1, 1000)
            val entries = withContext(Dispatchers.IO) { ctx.services.audit.read(ctx.app.id, limit) }
            JSONObject().put("entries", JSONArray(entries))
        }
        // Anotações do próprio app aparecem como tipo "app" em Detalhes > Atividade.
        m["logs.add"] = BridgeMethod { ctx, p ->
            ctx.audit("app", p.optString("message", "").take(400))
            JSONObject()
        }
    }
}
