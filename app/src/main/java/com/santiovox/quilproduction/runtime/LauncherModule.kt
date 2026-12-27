package com.santiovox.quilproduction.runtime

import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Base64
import com.santiovox.quilproduction.HomeActivity
import com.santiovox.quilproduction.MainActivity
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Qual app do Quil é a tela inicial (o Quil também precisa ser o launcher padrão do Android) — e o gerenciador de telas
 * iniciais (4.5.0): histórico das escolhas, a lista do Quil como tela inicial ([QUIL_LIST]) e a recuperação automática
 * (falhas seguidas ao carregar fazem o Início abrir a lista do Quil: o usuário nunca fica preso).
 */
object HomeApp {
    private const val PREFS = "launcher"

    /** Valor especial: a própria lista de apps do Quil como tela inicial. */
    const val QUIL_LIST = "@quil"
    const val MAX_FAILURES = 3
    const val FAILURE_WINDOW_MS = 3 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(c: Context): String? = prefs(c).getString("homeApp", null)

    /** Liga (ou desliga) a tela inicial do Quil no Android: sem escolha o Quil nem aparece como opção de launcher. */
    fun set(c: Context, appId: String?) {
        val e = prefs(c).edit().putString("homeApp", appId).remove("recovery")
        if (appId != null) {
            val list = history(c).filter { it.optString("appId") != appId }.take(9)
            e.putString("history", JSONArray(listOf(JSONObject().put("appId", appId).put("since", System.currentTimeMillis())) + list).toString())
            e.remove("fails:$appId")
        }
        e.apply()
        c.packageManager.setComponentEnabledSetting(
            ComponentName(c, HomeActivity::class.java),
            if (appId != null) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    /** Escolhas anteriores, da mais recente: [{appId, since}] (appId pode ser [QUIL_LIST]). */
    fun history(c: Context): List<JSONObject> = runCatching {
        val a = JSONArray(prefs(c).getString("history", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    /** App em recuperação (falhou seguidas vezes): o Início mostra a lista do Quil até o usuário escolher de novo. */
    fun recovery(c: Context): String? = prefs(c).getString("recovery", null)

    /** O que o Início deve abrir agora: um app, ou null para a lista do Quil. */
    fun effective(c: Context): String? = get(c)?.takeIf { it != QUIL_LIST && it != recovery(c) }

    /** O app da tela inicial carregou: zera as falhas. */
    fun loaded(c: Context, appId: String) {
        if (prefs(c).contains("fails:$appId")) prefs(c).edit().remove("fails:$appId").apply()
    }

    /** O app da tela inicial falhou ao carregar. Devolve true se entrou em recuperação ([MAX_FAILURES] em [FAILURE_WINDOW_MS]). */
    fun failed(c: Context, appId: String, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(c)
        val recent = p.getString("fails:$appId", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < FAILURE_WINDOW_MS } + now
        val e = p.edit().putString("fails:$appId", recent.joinToString(","))
        val trip = recent.size >= MAX_FAILURES
        if (trip) e.putString("recovery", appId).remove("fails:$appId")
        e.apply()
        return trip
    }

    fun isQuilDefaultHome(c: Context): Boolean {
        val r = c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        return r?.activityInfo?.packageName == c.packageName && r.activityInfo.name == HomeActivity::class.java.name
    }

    /** Na abertura do Quil: tira do histórico (e da escolha) apps que não existem mais (remoção interrompida). */
    suspend fun prune(c: Context, exists: suspend (String) -> Boolean) {
        val gone = (history(c).map { it.optString("appId") } + listOfNotNull(get(c))).distinct().filter { it != QUIL_LIST && !exists(it) }
        gone.forEach { forget(c, it) }
    }

    /** App removido: deixa de ser a tela inicial (e sai do histórico). */
    fun forget(c: Context, appId: String) {
        if (get(c) == appId) set(c, null)
        val list = history(c).filter { it.optString("appId") != appId }
        prefs(c).edit().putString("history", JSONArray(list).toString()).remove("fails:$appId").apply()
        if (recovery(c) == appId) prefs(c).edit().remove("recovery").apply()
    }
}

/** Blocos das configurações rápidas: 3 vagas fixas (o Android só aceita blocos declarados no manifesto). */
object TileStore {
    const val SLOTS = 3
    private const val PREFS = "tiles"

    fun component(c: Context, slot: Int) = ComponentName(c, "com.santiovox.quilproduction.runtime.QuilTile$slot")

    fun get(c: Context, slot: Int): JSONObject? =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("s$slot", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun put(c: Context, slot: Int, value: JSONObject?) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply { if (value == null) remove("s$slot") else putString("s$slot", value.toString()) }.apply()
        runCatching { TileService.requestListeningState(c, component(c, slot)) }
    }

    fun clearApp(c: Context, appId: String) {
        for (s in 1..SLOTS) if (get(c, s)?.optString("appId") == appId) put(c, s, null)
    }
}

/** Um bloco das configurações rápidas. O toque abre o app dono com a ação dele (Quil.app.onLaunch). */
open class QuilTileService : TileService() {
    open val slot = 1

    override fun onStartListening() {
        val b = TileStore.get(this, slot)
        val tile = qsTile ?: return
        tile.label = b?.optString("label")?.takeIf { it.isNotBlank() } ?: "Quil $slot"
        tile.state = when {
            b == null -> Tile.STATE_UNAVAILABLE
            b.optBoolean("active", false) -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = b?.optString("subtitle")?.takeIf { it.isNotBlank() }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_quil)
        tile.updateTile()
    }

    override fun onClick() {
        val b = TileStore.get(this, slot) ?: return
        val intent = RunnerActivity.intent(this, b.getString("appId")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        b.optString("action").takeIf { it.isNotBlank() }?.let { intent.putExtra(RunnerActivity.EXTRA_LAUNCH_ACTION, it) }
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, slot, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}

class QuilTile1 : QuilTileService() { override val slot = 1 }
class QuilTile2 : QuilTileService() { override val slot = 2 }
class QuilTile3 : QuilTileService() { override val slot = 3 }

/**
 * `Quil.launcher` (tela inicial e apps instalados), `Quil.wallpaper`, `Quil.lockscreen` e `Quil.tiles`.
 *
 * Limites do Android, não do Quil: nenhum app comum substitui a central de controle (a cortina) nem a tela de bloqueio
 * segura. O que existe: ser o launcher padrão (o usuário escolhe), blocos nas configurações rápidas, aparecer sobre a tela
 * de bloqueio sem desbloquear e trocar os papéis de parede.
 */
object LauncherModule {
    private val lastLock = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val MAX_IMAGE = 30 * 1024 * 1024

    /**
     * Entradas da gaveta: as de celular (LAUNCHER) e as da TV (LEANBACK_LAUNCHER), sem repetir a mesma tela. Na TV quase
     * todos os apps só têm a da TV (medido no Android TV 16: Configurações e Play Games ficavam de fora na 4.5.0).
     */
    private fun launchables(c: Context): List<android.content.pm.ResolveInfo> {
        val pm = c.packageManager
        val phone = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val tv = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
        val seen = HashSet<String>()
        return (phone + tv).filter { seen.add(it.activityInfo.packageName + "/" + it.activityInfo.name) }
    }

    private fun isTvEntry(c: Context, ri: android.content.pm.ResolveInfo): Boolean =
        c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setClassName(ri.activityInfo.packageName, ri.activityInfo.name), 0,
        ).isNotEmpty()

    private fun iconData(c: Context, ri: android.content.pm.ResolveInfo, size: Int): String? = runCatching {
        val d = ri.loadIcon(c.packageManager)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(bmp))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun activity(ctx: BridgeContext) =
        ctx.services.host.hostActivity ?: throw BridgeException("unsupported", "Precisa da tela do app (não funciona na janela flutuante)")

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["launcher.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val mine = HomeApp.get(c) == ctx.app.id
            val recovering = HomeApp.recovery(c) == ctx.app.id
            JSONObject().put("chosen", mine).put("quilIsDefault", HomeApp.isQuilDefaultHome(c))
                .put("isHome", mine && !recovering && HomeApp.isQuilDefaultHome(c))
                .put("recovery", recovering)
                .put("runningAsHome", ctx.services.host.hostActivity is HomeActivity)
        }

        m["launcher.apps"] = BridgeMethod(QuilPermission.LAUNCHER) { ctx, p ->
            val c = ctx.services.context
            val withIcons = p.optBoolean("icons", false)
            val size = p.optInt("size", 96).coerceIn(24, 192)
            val list = withContext(Dispatchers.IO) {
                launchables(c).filter { it.activityInfo.packageName != c.packageName || p.optBoolean("includeQuil", true) }
                    .sortedBy { it.loadLabel(c.packageManager).toString().lowercase() }
                    .map { ri ->
                        JSONObject().put("package", ri.activityInfo.packageName).put("activity", ri.activityInfo.name)
                            .put("label", ri.loadLabel(c.packageManager).toString())
                            .put("system", (ri.activityInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0)
                            .put("tv", isTvEntry(c, ri))
                            .apply { if (withIcons) iconData(c, ri, size)?.let { put("icon", it) } }
                    }
            }
            ctx.audit("launcher", "lista de apps (${list.size})")
            JSONObject().put("apps", JSONArray(list))
        }

        m["launcher.launch"] = BridgeMethod(QuilPermission.LAUNCHER) { ctx, p ->
            val c = ctx.services.context
            val pkg = p.optString("package", "")
            val act = p.optString("activity", "")
            // só o que aparece na gaveta de apps (nada de telas internas de outros apps)
            val target = launchables(c).firstOrNull { it.activityInfo.packageName == pkg && (act.isEmpty() || it.activityInfo.name == act) }
                ?: throw BridgeException("not_found", "App não encontrado ou sem tela de abertura: $pkg")
            // a categoria do filtro da tela (Android 14+ só entrega intenção explícita que case com ele): TV ou celular
            val phoneEntry = c.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(target.activityInfo.packageName, target.activityInfo.name), 0,
            ).isNotEmpty()
            val intent = Intent(Intent.ACTION_MAIN).addCategory(if (phoneEntry) Intent.CATEGORY_LAUNCHER else Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setComponent(ComponentName(target.activityInfo.packageName, target.activityInfo.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            (ctx.services.host.hostActivity ?: c).startActivity(intent)
            JSONObject()
        }

        m["launcher.details"] = BridgeMethod(QuilPermission.LAUNCHER) { ctx, p ->
            val pkg = p.optString("package", "")
            if (launchables(ctx.services.context).none { it.activityInfo.packageName == pkg }) throw BridgeException("not_found", "App não encontrado")
            ctx.services.context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            JSONObject()
        }

        // O usuário confirma no Quil e depois escolhe no Android (Apps padrão > Tela inicial).
        m["launcher.setAsHome"] = BridgeMethod(QuilPermission.LAUNCHER) { ctx, _ ->
            val c = ctx.services.context
            val ok = ctx.services.host.confirm(
                "Tela inicial",
                "«${ctx.app.name}» vai ser a tela inicial do Android: o botão Início abre este app. Em seguida o Android pede para " +
                    "você escolher o Quil como launcher. Para desfazer: Configurações do Android > Apps padrão > Tela inicial, ou " +
                    "\"Deixar de ser a tela inicial\" nos detalhes do app no Quil.",
                "Continuar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            HomeApp.set(c, ctx.app.id)
            ctx.audit("launcher", "escolhido como tela inicial")
            if (!HomeApp.isQuilDefaultHome(c)) {
                var asked = false
                if (Build.VERSION.SDK_INT >= 29) {
                    val rm = c.getSystemService(RoleManager::class.java)
                    if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                        ctx.services.host.startForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                        asked = true
                    }
                }
                if (!asked) runCatching { activity(ctx).startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
            }
            JSONObject().put("chosen", true).put("isHome", HomeApp.isQuilDefaultHome(c))
        }

        m["launcher.clearHome"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val mine = HomeApp.get(c) == ctx.app.id
            if (mine) {
                HomeApp.set(c, null)
                ctx.audit("launcher", "deixou de ser a tela inicial")
            }
            JSONObject().put("cleared", mine)
        }

        // Saída sempre disponível: a lista de apps do Quil (uma tela inicial nunca prende o usuário).
        m["launcher.openQuil"] = BridgeMethod { ctx, _ ->
            ctx.services.context.startActivity(Intent(ctx.services.context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            JSONObject()
        }

        m["wallpaper.info"] = BridgeMethod { ctx, _ ->
            val wm = WallpaperManager.getInstance(ctx.services.context)
            JSONObject().put("supported", wm.isWallpaperSupported).put("allowed", wm.isSetWallpaperAllowed).put("lockScreen", Build.VERSION.SDK_INT >= 24)
        }

        m["wallpaper.set"] = BridgeMethod(QuilPermission.WALLPAPER) { ctx, p ->
            val c = ctx.services.context
            val target = p.optString("target", "home")
            if (target !in setOf("home", "lock", "both")) throw BridgeException("bad_args", "target: home, lock ou both")
            val b64 = p.optString("data", "")
            if (b64.isEmpty() || b64.length > MAX_IMAGE * 4 / 3 + 4) throw BridgeException("bad_args", "Imagem ausente ou maior que 30 MB")
            withContext(Dispatchers.IO) {
                val wm = WallpaperManager.getInstance(c)
                if (!wm.isWallpaperSupported || !wm.isSetWallpaperAllowed) throw BridgeException("unsupported", "Este aparelho não permite trocar o papel de parede")
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0) throw BridgeException("bad_data", "Imagem inválida (use PNG, JPEG ou WebP)")
                val dm = c.resources.displayMetrics
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= dm.widthPixels && bounds.outHeight / (sample * 2) >= dm.heightPixels) sample *= 2
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: throw BridgeException("bad_data", "Imagem inválida")
                val flags = when (target) {
                    "home" -> WallpaperManager.FLAG_SYSTEM
                    "lock" -> WallpaperManager.FLAG_LOCK
                    else -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
                }
                // recorte (4.5.0): retângulo em pixels da imagem original; o Android mostra só essa área
                val crop = p.optJSONObject("crop")?.let { r ->
                    val x = r.optInt("x", 0); val y = r.optInt("y", 0); val cw = r.optInt("width", 0); val ch = r.optInt("height", 0)
                    if (x < 0 || y < 0 || cw <= 0 || ch <= 0 || x + cw > bounds.outWidth || y + ch > bounds.outHeight) {
                        bmp.recycle()
                        throw BridgeException("bad_args", "crop fora da imagem (${bounds.outWidth}×${bounds.outHeight})")
                    }
                    android.graphics.Rect(x / sample, y / sample, (x + cw) / sample, (y + ch) / sample)
                }
                wm.setBitmap(bmp, crop, true, flags)
                bmp.recycle()
            }
            ctx.audit("wallpaper", target)
            JSONObject().put("target", target)
        }

        // Prévia e recorte na tela do próprio Android (o usuário ajusta e aplica lá).
        m["wallpaper.preview"] = BridgeMethod(QuilPermission.WALLPAPER) { ctx, p ->
            val c = ctx.services.context
            val b64 = p.optString("data", "")
            if (b64.isEmpty() || b64.length > MAX_IMAGE * 4 / 3 + 4) throw BridgeException("bad_args", "Imagem ausente ou maior que 30 MB")
            val uri = withContext(Dispatchers.IO) {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0) throw BridgeException("bad_data", "Imagem inválida (use PNG, JPEG ou WebP)")
                // A extensão decide o tipo que o FileProvider informa: com ".img" ele dizia application/octet-stream e o
                // recortador do Android (só image/*) era descartado, sobrando o seletor genérico "Usar como" (medido).
                val ext = when (bounds.outMimeType) { "image/png" -> "png"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "jpg" }
                val dir = java.io.File(c.cacheDir, "wallpaper").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val f = java.io.File(dir, "previa-${System.currentTimeMillis()}.$ext").apply { writeBytes(bytes) }
                androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)
            }
            val wm = WallpaperManager.getInstance(c)
            val intent = runCatching { wm.getCropAndSetWallpaperIntent(uri) }.getOrNull()
                ?: Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(uri, "image/*").putExtra("mimeType", "image/*")
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val ok = runCatching { activity(ctx).startActivity(intent) }.isSuccess
            ctx.audit("wallpaper", "prévia")
            JSONObject().put("opened", ok)
        }

        // Papel de parede animado por shader (QuilWallpaperService). Um por vez: o do último app que o definiu.
        m["wallpaper.live.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val current = LiveShader.current(c)
            val active = WallpaperManager.getInstance(c).wallpaperInfo?.component == ComponentName(c, QuilWallpaperService::class.java)
            JSONObject().put("active", active).put("mine", current?.optString("appId") == ctx.app.id)
                .put("supported", c.packageManager.hasSystemFeature(PackageManager.FEATURE_LIVE_WALLPAPER))
        }

        m["wallpaper.live.set"] = BridgeMethod(QuilPermission.WALLPAPER) { ctx, p ->
            val c = ctx.services.context
            if (!c.packageManager.hasSystemFeature(PackageManager.FEATURE_LIVE_WALLPAPER)) throw BridgeException("unsupported", "Este aparelho não aceita papel de parede animado")
            val shader = p.optString("shader", "")
            if (shader.isBlank() || shader.length > LiveShader.MAX_CHARS) throw BridgeException("bad_args", "shader: de 1 a ${LiveShader.MAX_CHARS} caracteres")
            val fps = p.optInt("fps", 30).coerceIn(1, 60)
            withContext(Dispatchers.IO) { LiveShader.check(shader) }?.let { throw BridgeException("bad_shader", "O shader não compila: $it") }
            val ok = ctx.services.host.confirm(
                "Papel de parede animado",
                "«${ctx.app.name}» quer pôr um papel de parede animado (desenhado pelo app, até $fps quadros por segundo; gasta um pouco mais de " +
                    "bateria e para quando não aparece). Em seguida o Android mostra a prévia para você aplicar.",
                "Continuar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            LiveShader.save(c, ctx.app.id, shader, fps)
            ctx.audit("wallpaper", "animado")
            val wm = WallpaperManager.getInstance(c)
            val component = ComponentName(c, QuilWallpaperService::class.java)
            val active = wm.wallpaperInfo?.component == component
            if (!active) {
                val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
                if (runCatching { activity(ctx).startActivity(intent) }.isFailure) {
                    runCatching { activity(ctx).startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) }
                }
            }
            JSONObject().put("active", active)
        }

        // Tira o desenho deste app (se o animado estiver ativo, volta ao papel de parede padrão do aparelho).
        m["wallpaper.live.clear"] = BridgeMethod(QuilPermission.WALLPAPER) { ctx, _ ->
            val c = ctx.services.context
            val mine = LiveShader.current(c)?.optString("appId") == ctx.app.id
            if (mine) {
                LiveShader.clear(c)
                val wm = WallpaperManager.getInstance(c)
                if (wm.wallpaperInfo?.component == ComponentName(c, QuilWallpaperService::class.java)) withContext(Dispatchers.IO) { runCatching { wm.clear() } }
                ctx.audit("wallpaper", "animado retirado")
            }
            JSONObject().put("cleared", mine)
        }

        m["lockscreen.status"] = BridgeMethod { ctx, _ ->
            val km = ctx.services.context.getSystemService(KeyguardManager::class.java)
            val c = ctx.services.context
            JSONObject().put("locked", km.isKeyguardLocked).put("secure", km.isKeyguardSecure)
                .put("canLock", ScreenLock.supported(c) || AccessibilityLock.supported()).put("lockAccess", ScreenLock.active(c) || AccessibilityLock.active(c))
                .put("methods", JSONObject()
                    .put("accessibility", JSONObject().put("supported", AccessibilityLock.supported()).put("active", AccessibilityLock.active(c)).put("biometricAfter", true))
                    .put("deviceAdmin", JSONObject().put("supported", ScreenLock.supported(c)).put("active", ScreenLock.active(c)).put("biometricAfter", false)))
                .put("replaceable", false).put("note", "O Android não deixa apps substituírem a tela de bloqueio nem a central de controle")
        }

        m["lockscreen.show"] = BridgeMethod(QuilPermission.LOCKSCREEN) { ctx, p ->
            val a = activity(ctx)
            val on = p.optBoolean("on", true)
            val wake = on && p.optBoolean("turnScreenOn", false)
            withContext(Dispatchers.Main) {
                if (Build.VERSION.SDK_INT >= 27) {
                    a.setShowWhenLocked(on)
                    a.setTurnScreenOn(wake)
                } else {
                    @Suppress("DEPRECATION")
                    val f = android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or (if (wake) android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON else 0)
                    if (on) a.window.addFlags(f) else a.window.clearFlags(f)
                }
            }
            ctx.audit("lockscreen", if (on) "aparece sobre a tela de bloqueio" else "não aparece mais")
            JSONObject().put("on", on)
        }

        // Pede o desbloqueio de verdade (PIN, digital): o app nunca vê nem decide.
        m["lockscreen.requestUnlock"] = BridgeMethod { ctx, _ ->
            val a = activity(ctx)
            val km = a.getSystemService(KeyguardManager::class.java)
            if (!km.isKeyguardLocked) return@BridgeMethod JSONObject().put("unlocked", true)
            if (Build.VERSION.SDK_INT < 26) throw BridgeException("unsupported", "Android 8 ou mais novo")
            val unlocked = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    km.requestDismissKeyguard(a, object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() { if (cont.isActive) cont.resume(true) }
                        override fun onDismissCancelled() { if (cont.isActive) cont.resume(false) }
                        override fun onDismissError() { if (cont.isActive) cont.resume(false) }
                    })
                }
            }
            JSONObject().put("unlocked", unlocked)
        }

        // Bloqueia a tela de verdade (administrador do aparelho com a única política "bloquear a tela", que o usuário ativa).
        // No máximo um bloqueio a cada 10 s por app: um app não consegue prender o usuário bloqueando sem parar.
        // V5 (K15 medido): o administrador força o PIN depois do bloqueio; a acessibilidade bloqueia como o botão
        // liga/desliga. method: 'auto' (acessibilidade se ligada; senão administrador se ligado; senão pede a
        // acessibilidade no Android 9+ ou o administrador antes), 'accessibility' ou 'deviceAdmin'.
        m["lockscreen.lock"] = BridgeMethod(QuilPermission.SCREEN_LOCK) { ctx, p ->
            val c = ctx.services.context
            val asked = p.optString("method", "auto").ifEmpty { "auto" }
            if (asked !in setOf("auto", "accessibility", "deviceAdmin")) throw BridgeException("bad_args", "method: auto, accessibility ou deviceAdmin")
            val canA11y = AccessibilityLock.supported()
            val canAdmin = ScreenLock.supported(c)
            val method = when (asked) {
                "accessibility" -> if (canA11y) "accessibility" else throw BridgeException("unsupported", "Bloquear pela acessibilidade exige Android 9 ou mais novo")
                "deviceAdmin" -> if (canAdmin) "deviceAdmin" else throw BridgeException("unsupported", "Este aparelho não tem administradores")
                else -> when {
                    canA11y && AccessibilityLock.active(c) -> "accessibility"
                    canAdmin && ScreenLock.active(c) -> "deviceAdmin"
                    canA11y -> "accessibility"
                    canAdmin -> "deviceAdmin"
                    else -> throw BridgeException("unsupported", "Bloquear a tela pelo app não existe neste aparelho")
                }
            }
            ControlCenterModule.needSpecial(ctx, if (method == "accessibility") SpecialAccess.ACCESSIBILITY_LOCK else SpecialAccess.DEVICE_ADMIN)
            val now = android.os.SystemClock.elapsedRealtime()
            val last = lastLock.put(ctx.app.id, now)
            if (last != null && now - last < 10_000) throw BridgeException("rate_limited", "Bloqueio pedido há menos de 10 s")
            ctx.audit("lockscreen", "bloqueou a tela ($method)")
            val ok = if (method == "accessibility") AccessibilityLock.lock() else { ScreenLock.lockNow(c); true }
            if (!ok) throw BridgeException("unsupported", "O Android recusou o bloqueio pela acessibilidade")
            JSONObject().put("locked", true).put("method", method)
                // depois do bloqueio pelo administrador o Android exige PIN/senha (a digital não vale até lá)
                .put("biometricAfter", method == "accessibility")
        }

        m["tiles.list"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            JSONObject().put("tiles", JSONArray((1..TileStore.SLOTS).mapNotNull { s ->
                TileStore.get(c, s)?.takeIf { it.optString("appId") == ctx.app.id }?.let { JSONObject(it.toString()).put("slot", s).apply { remove("appId") } }
            })).put("free", JSONArray((1..TileStore.SLOTS).filter { TileStore.get(c, it) == null }))
        }

        m["tiles.set"] = BridgeMethod(QuilPermission.TILES) { ctx, p ->
            val c = ctx.services.context
            val label = p.optString("label", "").trim().take(40)
            if (label.isEmpty()) throw BridgeException("bad_args", "Informe label")
            val requested = p.optInt("slot", 0)
            val slot = if (requested != 0) {
                if (requested !in 1..TileStore.SLOTS) throw BridgeException("bad_args", "slot: 1 a ${TileStore.SLOTS}")
                val owner = TileStore.get(c, requested)?.optString("appId")
                if (owner != null && owner != ctx.app.id) throw BridgeException("busy", "O bloco $requested é de outro app")
                requested
            } else {
                (1..TileStore.SLOTS).firstOrNull { TileStore.get(c, it)?.optString("appId") == ctx.app.id }
                    ?: (1..TileStore.SLOTS).firstOrNull { TileStore.get(c, it) == null }
                    ?: throw BridgeException("limit_reached", "Os ${TileStore.SLOTS} blocos do Quil estão em uso")
            }
            TileStore.put(
                c, slot,
                JSONObject().put("appId", ctx.app.id).put("label", label).put("subtitle", p.optString("subtitle", "").take(60))
                    .put("action", p.optString("action", "").take(200)).put("active", p.optBoolean("active", false)),
            )
            ctx.audit("tiles", "bloco $slot: $label")
            var added: Boolean? = null
            if (p.optBoolean("add", false) && Build.VERSION.SDK_INT >= 33) {
                val sbm = c.getSystemService(android.app.StatusBarManager::class.java)
                added = withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        sbm.requestAddTileService(
                            TileStore.component(c, slot), label, Icon.createWithResource(c, R.drawable.ic_stat_quil), c.mainExecutor,
                        ) { r -> if (cont.isActive) cont.resume(r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED || r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) }
                    }
                }
            }
            JSONObject().put("slot", slot).apply { added?.let { put("added", it) } }
        }

        m["tiles.remove"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val slot = p.optInt("slot", 0)
            val mine = slot in 1..TileStore.SLOTS && TileStore.get(c, slot)?.optString("appId") == ctx.app.id
            if (mine) TileStore.put(c, slot, null)
            JSONObject().put("removed", mine)
        }
    }
}
