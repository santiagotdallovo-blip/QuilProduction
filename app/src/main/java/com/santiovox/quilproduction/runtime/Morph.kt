package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Base64
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.santiovox.quilproduction.MainActivity
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.ShellActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.LibraryException
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/**
 * Um app como INTERFACE do Quil (a tela que abre pelo ícone do Quil). O app desenha e organiza; importar, permissões, exportar, ajustes e
 * recuperação continuam em telas nativas, abertas a pedido dele. A original volta sozinha se o app não responder, cair, não oferecer uma ação
 * essencial, perder a permissão ou for removido. Voltar nunca apaga nada: só muda qual tela abre.
 */
object Morph {
    const val PREFS = "quil-interface"
    const val TRIAL_SECONDS = 30
    const val READY_MS = 12_000L
    private const val SHORTCUT = "interface_original"

    /** O que toda interface precisa oferecer. Sem uma destas a pessoa ficaria sem uma parte do Quil. */
    val ESSENTIAL = linkedMapOf(
        "open" to "abrir um app", "search" to "procurar", "import" to "importar", "organize" to "organizar em pastas e favoritos",
        "update" to "atualizar um app", "export" to "exportar um app", "original" to "voltar à interface original",
    )
    private const val CENTRAL = "central"
    private val SCREENS = mapOf(
        "import" to "importar", "update" to "importar", "original" to "home", "processes" to "processos", "permissions" to "permissoes", "settings" to "ajustes", "models" to "modelos", "tools" to "ferramentas",
        "widgets" to "widgets", "launchers" to "telas-iniciais", "limitations" to "limitacoes", "feedback" to "feedback", "skill" to "skill", "agent" to "agente", "help" to "ajuda", "about" to "sobre", "games" to "jogos", "create" to "criar", "performance" to "desempenho", "files" to "arquivos", "linux" to "linux", "reading" to "leitura", "central" to CENTRAL,
    )

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Muda a cada troca, falha ou volta: as telas do Quil se atualizam na hora. */
    val changes = MutableStateFlow(0)

    /** Experiência em andamento. Só na memória: se o Quil fechar no meio, abre a original. */
    @Volatile private var trying: Pair<String, Long>? = null

    fun active(c: Context): String? = prefs(c).getString("app", null)
    /** A contagem é da tela; aqui só se garante que uma experiência esquecida não dure para sempre. */
    fun trial(): String? = trying?.takeIf { SystemClock.elapsedRealtime() - it.second < 10 * 60_000L }?.first
    fun effective(c: Context): String? = trial() ?: active(c)

    fun candidates(apps: List<AppEntity>) = apps.filter { QuilPermission.INTERFACE.id in it.declaredPermissions }

    /** Mostra o app como interface por [TRIAL_SECONDS] segundos; sem um "usar esta", a de antes volta. */
    fun begin(from: Context, app: AppEntity) {
        trying = app.id to SystemClock.elapsedRealtime(); changes.value++
        from.startActivity(shell(from))
    }

    fun shell(c: Context): Intent = Intent(c, ShellActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun keep(c: Context, app: AppEntity) {
        trying = null
        prefs(c).edit().putString("app", app.id).putString("version", app.version).putLong("since", System.currentTimeMillis()).remove("reason").apply()
        shortcut(c, true); changes.value++
    }

    fun cancelTrial() { if (trying != null) { trying = null; changes.value++ } }

    /** A pessoa pediu a original. */
    fun restore(c: Context) {
        trying = null
        prefs(c).edit().remove("app").remove("reason").apply()
        shortcut(c, false); changes.value++
    }

    /** A interface [id] não serve mais: sai de cena e a tela do Quil explica [why]. Falhar numa experiência não mexe na que já estava em uso. */
    fun failed(c: Context, id: String, name: String, why: String) {
        if (trying?.first == id) trying = null
        val e = prefs(c).edit().putString("reason", why).putString("failed", id).putString("failedName", name)
        if (active(c) == id) { e.remove("app"); shortcut(c, false) }
        e.apply(); changes.value++
    }

    class Notice(val appId: String?, val name: String, val reason: String)

    fun notice(c: Context): Notice? = prefs(c).getString("reason", null)?.let { Notice(prefs(c).getString("failed", null), prefs(c).getString("failedName", null).orEmpty(), it) }
    fun clearNotice(c: Context) { prefs(c).edit().remove("reason").apply(); changes.value++ }
    fun since(c: Context) = prefs(c).getLong("since", 0)

    fun forget(c: Context, appId: String, why: String = "o app foi removido", name: String = "") {
        if (active(c) == appId || trying?.first == appId) failed(c, appId, name, why)
    }

    suspend fun prune(c: Context, exists: suspend (String) -> Boolean) { active(c)?.let { if (!exists(it)) forget(c, it) } }

    /** Segurar o ícone do Quil sempre oferece a saída, mesmo que a interface não colabore. */
    fun shortcut(c: Context, on: Boolean) {
        runCatching {
            if (!on) ShortcutManagerCompat.removeDynamicShortcuts(c, listOf(SHORTCUT)) else ShortcutManagerCompat.pushDynamicShortcut(
                c, ShortcutInfoCompat.Builder(c, SHORTCUT).setShortLabel("Interface original").setLongLabel("Voltar à interface original do Quil").setRank(0)
                    .setIcon(IconCompat.createWithResource(c, R.mipmap.ic_launcher)).setIntent(Intent(c, MainActivity::class.java).setAction(MainActivity.ACTION_ORIGINAL)).build(),
            )
        }
    }

    // ------------------------------------------------------------------ ponte

    private fun host(ctx: BridgeContext) = ctx.services.host.hostActivity as? ShellActivity

    fun register(m: MutableMap<String, BridgeMethod>) {
        val p1 = QuilPermission.INTERFACE
        m["interface.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            JSONObject().put("active", active(c) == ctx.app.id).put("trial", trial() == ctx.app.id).put("running", host(ctx) != null)
                .put("essential", JSONArray(ESSENTIAL.keys)).put("screens", JSONArray(SCREENS.keys + listOf("details", "export")))
        }

        m["interface.apply"] = BridgeMethod(p1) { ctx, _ ->
            val c = ctx.services.context
            if (active(c) == ctx.app.id) return@BridgeMethod JSONObject().put("active", true)
            val ok = ctx.services.host.confirm(
                "Usar como interface do Quil?",
                "«${ctx.app.name}» passa a ser a tela que abre pelo ícone do Quil. Primeiro você experimenta por $TRIAL_SECONDS segundos; se não confirmar, tudo volta sozinho. " +
                    "Seus apps, dados e permissões não mudam. Permissões, importação e ajustes continuam nas telas do Quil.",
                "Experimentar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            withContext(Dispatchers.Main) { begin(ctx.services.host.hostActivity ?: c, ctx.app) }
            ctx.audit("interface", "experiência iniciada")
            JSONObject().put("active", false).put("trial", true)
        }

        /** A interface está pronta e diz quais ações tem. Faltando uma essencial, a original volta agora. */
        m["interface.ready"] = BridgeMethod(p1) { ctx, p ->
            val given = p.optJSONArray("actions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().toSet()
            val missing = ESSENTIAL.filterKeys { it !in given }
            val shell = host(ctx)
            if (missing.isNotEmpty()) {
                withContext(Dispatchers.Main) { shell?.fail("ela não oferece: " + missing.values.joinToString(", ")) }
                throw BridgeException("missing_actions", "Faltam ações essenciais: ${missing.keys.joinToString(", ")}")
            }
            withContext(Dispatchers.Main) { shell?.ready() }
            JSONObject().put("running", shell != null).put("trial", trial() == ctx.app.id)
        }

        m["interface.apps"] = BridgeMethod(p1) { ctx, _ -> withContext(Dispatchers.IO) { snapshot(ctx) } }

        m["interface.picture"] = BridgeMethod(p1) { ctx, p ->
            val repo = ctx.services.repo
            val app = target(ctx, p)
            withContext(Dispatchers.IO) {
                val f = if (p.optString("kind") == "screen") repo.thumbFile(app.id) else repo.iconFile(app.id)
                JSONObject().put("data", if (f.isFile && f.length() < 4_000_000) "data:image/${if (f.name.endsWith("png")) "png" else "jpeg"};base64," + Base64.encodeToString(f.readBytes(), Base64.NO_WRAP) else JSONObject.NULL)
            }
        }

        m["interface.open"] = BridgeMethod(p1) { ctx, p ->
            val app = target(ctx, p)
            withContext(Dispatchers.Main) { (ctx.services.host.hostActivity ?: ctx.services.context).startActivity(RunnerActivity.intent(ctx.services.context, app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            JSONObject()
        }

        /** Telas nativas do Quil: tudo que é sensível (permissões, importar, exportar, ajustes) acontece nelas. */
        m["interface.native"] = BridgeMethod(p1) { ctx, p ->
            val screen = p.optString("screen")
            val route = when (screen) { "details" -> "details/${target(ctx, p).id}"; "export" -> "exportar/${target(ctx, p).id}"; else -> SCREENS[screen] ?: throw BridgeException("bad_args", "Tela desconhecida: $screen (use ${SCREENS.keys.joinToString()}, details ou export)") }
            withContext(Dispatchers.Main) {
                val from = ctx.services.host.hostActivity ?: throw BridgeException("unsupported", "Precisa da tela do app")
                if (route == CENTRAL) com.santiovox.quilproduction.HubActivity.open(from, ctx.app.id)
                else from.startActivity(Intent(from, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, route).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            JSONObject()
        }

        m["interface.organize"] = BridgeMethod(p1) { ctx, p ->
            val lib = ctx.services.context.container.library
            val known = ctx.services.repo.observeAll().first().map { it.id }.toSet()
            val apps = p.optJSONArray("apps")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().also { l -> if (l.any { it !in known }) throw BridgeException("not_found", "App não encontrado") }
            val folder = p.optString("folder").ifEmpty { null }
            try {
                when (val op = p.optString("op")) {
                    "favorite" -> lib.setFavorite(apps, p.optBoolean("on", true))
                    "move" -> lib.moveApps(apps, folder)
                    "reorder" -> lib.reorder(apps)
                    "create" -> return@BridgeMethod JSONObject().put("id", lib.create(p.optString("name"), p.optString("parent").ifEmpty { null }, p.optString("emoji")).id)
                    "rename" -> lib.rename(folder ?: throw BridgeException("bad_args", "folder"), p.optString("name"), p.optString("emoji"))
                    "moveFolder" -> lib.moveFolder(folder ?: throw BridgeException("bad_args", "folder"), p.optString("parent").ifEmpty { null })
                    "remove" -> lib.delete(folder ?: throw BridgeException("bad_args", "folder")) // os apps sobem um nível; nenhum é apagado
                    else -> throw BridgeException("bad_args", "op desconhecida: $op")
                }
            } catch (e: LibraryException) { throw BridgeException("bad_args", e.message ?: "não foi possível organizar") }
            JSONObject()
        }

        /** Avisa quando apps, pastas ou favoritos mudam (importou, atualizou, removeu, organizou). */
        m["interface.watch"] = BridgeMethod(p1) { ctx, _ ->
            val sid = ctx.streams.newId("ui")
            val streams = ctx.streams
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val lib = ctx.services.context.container.library
            val job: Job = scope.launch { combine(ctx.services.repo.observeAll(), lib.folders(), lib.places()) { a, f, p -> Triple(a, f, p) }.drop(1).collect { streams.emit(sid, "change", JSONObject()) } }
            streams.registerOrClose(sid, Closeable { job.cancel(); scope.cancel() })
            JSONObject().put("sid", sid)
        }
    }

    private suspend fun target(ctx: BridgeContext, p: JSONObject): AppEntity = ctx.services.repo.get(p.optString("id")) ?: throw BridgeException("not_found", "App não encontrado")

    private suspend fun snapshot(ctx: BridgeContext): JSONObject {
        val lib = ctx.services.context.container.library
        val places = lib.places().first().associateBy { it.appId }
        val folders = lib.folders().first()
        val known = folders.map { it.id }.toSet()
        return JSONObject().put("apps", JSONArray(ctx.services.repo.observeAll().first().map { a ->
            JSONObject().put("id", a.id).put("name", a.name).put("version", a.version).put("description", a.description).put("hasIcon", a.hasIcon).put("hasScreen", a.thumbAt > 0)
                .put("favorite", places[a.id]?.favorite == true).put("folder", places[a.id]?.folderId?.takeIf { it in known } ?: JSONObject.NULL).put("order", a.sortOrder)
                .put("installedAt", a.installedAt).put("updatedAt", a.updatedAt).put("openedAt", a.lastOpenedAt).put("size", a.sizeBytes).put("self", a.id == ctx.app.id)
        })).put("folders", JSONArray(folders.map { f -> JSONObject().put("id", f.id).put("name", f.name).put("emoji", f.emoji).put("parent", f.parentId ?: JSONObject.NULL) }))
    }
}
