package com.santiovox.quilproduction

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.view.WindowManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.santiovox.quilproduction.data.AppEntity
import androidx.activity.result.contract.ActivityResultContract
import android.os.SystemClock

import com.santiovox.quilproduction.permissions.PromptResult
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.ui.PromptRequest
import com.santiovox.quilproduction.ui.ConfirmRequest
import com.santiovox.quilproduction.runtime.ActivityResultData
import kotlinx.coroutines.CompletableDeferred
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.LaunchActions
import com.santiovox.quilproduction.runtime.ThumbnailCapture
import com.santiovox.quilproduction.runtime.RunnerHost
import com.santiovox.quilproduction.runtime.VirtualHost
import com.santiovox.quilproduction.ui.BlockedMessage
import com.santiovox.quilproduction.ui.QuilTheme
import com.santiovox.quilproduction.ui.RunnerScreen
import com.santiovox.quilproduction.ui.RunnerState
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Executa UM app (SFWA). Cada app é um "documento" separado nos recentes do Android
 * (documentLaunchMode=intoExisting + dados quil://app/<id>).
 */
open class RunnerActivity : ComponentActivity(), RunnerHost {

    /** Qual app esta tela mostra. A [HomeActivity] (tela inicial) usa o app escolhido em vez do da intent. */
    protected open fun resolveAppId(intent: Intent?): String? = appIdFrom(intent)

    /** Tela inicial do Android: Voltar não fecha e "Fechar" leva ao Quil. */
    protected open val isHome: Boolean = false

    private val state = RunnerState()

    /** A página aberta agora (os testes conversam com ela). */
    internal val page get() = state.page

    /** Pedido de permissão aberto agora (idem). */
    internal val pendingPrompt get() = state.prompt

    /** Confirmação aberta agora (os testes instrumentados respondem por aqui, como o usuário responderia no diálogo). */
    internal val pendingConfirm get() = state.confirm

    /** Escolha de provedor do Nexus aberta agora (os testes instrumentados respondem por aqui, como o usuário no diálogo). */
    internal val pendingToolChoice get() = state.toolChoice

    /** Tela de entrada de `Quil.login` aberta agora (idem). */
    internal val pendingLogin get() = state.login

    // Tela de configuração de widgets de outros apps (Quil.appWidgets.add): o Android só a abre por
    // AppWidgetHost.startAppWidgetConfigureActivityForResult, que devolve o resultado em onActivityResult.
    private val widgetConfigs = HashMap<Int, CompletableDeferred<Boolean>>()
    private var nextWidgetRequest = 0x7100

    // Quil.display: avisos de mudança da tela e botões/eixos de controles (gamepad) para a página que os acompanha.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        state.page?.textScale(newConfig.fontScale)
        currentAppId?.let { com.santiovox.quilproduction.runtime.DisplayModule.notifyChanged(this, it) }
        currentAppId?.let { com.santiovox.quilproduction.runtime.CustomizationModule.notifyChanged(it) }
    }

    private val guide = com.santiovox.quilproduction.window.GuideGesture { HubActivity.open(this, currentAppId) }

    // Activity.dispatchKeyEvent é API pública do Android; a restrição do lint vem da sobrescrita do androidx
    // (ComponentActivity). É o único ponto que vê o botão do controle antes do WebView consumi-lo.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val id = currentAppId
        // o botão Xbox/Guia é do Quil (como num console); nos ajustes o usuário pode devolvê-lo ao app
        if (com.santiovox.quilproduction.window.ControllerPrefs.inside(this) && guide.onKey(event)) return true
        val pad = state.pad
        pad?.notice(event)
        // quem entende controle recebe o controle; para os outros (ou se a pessoa pediu) ele vira teclado e mouse
        if (id != null && pad?.always != true && com.santiovox.quilproduction.runtime.DisplayModule.deliverKey(id, event)) return true
        if (pad?.onKey(event) == true) return true
        // Esc sai da tela cheia, a menos que o usuário tenha escondido o ícone (o Tab não atravessa do WebView para o botão nativo).
        // Consome o toque inteiro (baixo e cima) para a página não ver metade do gesto; sem o botão, a tecla é da página.
        if (event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE) {
            val leave = state.exitImmersiveFromKeyboard
            if (leave != null) {
                if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) leave()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean {
        val id = currentAppId
        val pad = state.pad
        pad?.notice(ev)
        if (id != null && pad?.always != true && com.santiovox.quilproduction.runtime.DisplayModule.deliverMotion(id, ev)) return true
        if (pad?.onMotion(ev) == true) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    suspend fun configureAppWidget(host: android.appwidget.AppWidgetHost, widgetId: Int): Boolean {
        val d = CompletableDeferred<Boolean>()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            val code = nextWidgetRequest++
            widgetConfigs[code] = d
            try {
                host.startAppWidgetConfigureActivityForResult(this@RunnerActivity, widgetId, 0, code, com.santiovox.quilproduction.runtime.PendingScreens.options())
            } catch (e: Exception) {
                widgetConfigs.remove(code)
                d.complete(false)
            }
        }
        return d.await()
    }

    @Deprecated("Só para a configuração de widgets (API sem alternativa com ActivityResultContract)")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val d = widgetConfigs.remove(requestCode)
        if (d != null) d.complete(resultCode == RESULT_OK) else super.onActivityResult(requestCode, resultCode, data)
    }
    private var permissionCallback: ((Map<String, Boolean>) -> Unit)? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            permissionCallback?.invoke(result)
            permissionCallback = null
        }

    private val fileLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            // parseResult devolve null quando o usuário cancela; o WebView exige sempre uma resposta.
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
            fileCallback = null
        }

    // ---- seletor de documentos, "salvar como" e câmera para a ponte (uma operação de cada tipo por vez)
    private var pickCont: CancellableContinuation<List<Uri>>? = null
    private val pickMultiLauncher = registerForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenMany()) { uris ->
        pickCont?.resume(uris)
        pickCont = null
    }
    private val pickOneLauncher = registerForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenOne()) { uri ->
        pickCont?.resume(listOfNotNull(uri))
        pickCont = null
    }

    private var createCont: CancellableContinuation<Uri?>? = null
    private val createLauncher = registerForActivityResult(object : ActivityResultContract<Pair<String, String>, Uri?>() {
        override fun createIntent(context: Context, input: Pair<String, String>) = com.santiovox.quilproduction.runtime.SystemPicker.save(
            context,
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(input.second)
                .putExtra(Intent.EXTRA_TITLE, input.first),
        )

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            if (resultCode == RESULT_OK) intent?.data else null
    }) { uri ->
        createCont?.resume(uri)
        createCont = null
    }

    private var folderCont: CancellableContinuation<Uri?>? = null
    private val folderLauncher = registerForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenFolder()) { uri -> folderCont?.resume(uri); folderCont = null }

    /** TV e alguns aparelhos não têm a tela pedida: o app recebe a resposta, e o próximo pedido não encontra "já aberto". */
    private fun opening(c: CancellableContinuation<*>, forget: () -> Unit, has: Boolean = true, launch: () -> Unit) {
        val none = { forget(); c.resumeWithException(BridgeException("unsupported", "Este aparelho não tem a tela do Android para isso")) }
        if (!has) return none()
        try { launch() } catch (e: android.content.ActivityNotFoundException) { none() }
    }

    private var photoCont: CancellableContinuation<Boolean>? = null
    private val photoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        photoCont?.resume(ok)
        photoCont = null
    }

    // ---- tela genérica com resultado (contatos, calendário, Bluetooth...): uma por vez
    private var resultCont: CancellableContinuation<ActivityResultData>? = null
    private val resultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        resultCont?.resume(ActivityResultData(r.resultCode, r.data))
        resultCont = null
    }

    override val hostActivity: android.app.Activity get() = this

    override suspend fun startForResult(intent: Intent): ActivityResultData = suspendCancellableCoroutine { c ->
        if (resultCont != null) {
            c.resumeWithException(BridgeException("busy", "Já há uma tela do sistema aberta"))
            return@suspendCancellableCoroutine
        }
        if (com.santiovox.quilproduction.runtime.SystemPicker.isFake(this, intent)) {
            c.resumeWithException(BridgeException("unsupported", "Este aparelho não tem a tela do Android para isso"))
            return@suspendCancellableCoroutine
        }
        resultCont = c
        c.invokeOnCancellation { resultCont = null }
        try {
            resultLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            resultCont = null
            c.resumeWithException(BridgeException("unsupported", "Nenhum aplicativo do aparelho atende este pedido"))
        }
    }

    override suspend fun confirm(title: String, message: String, confirmLabel: String): Boolean {
        if (state.confirm != null) throw BridgeException("busy", "Já há uma confirmação aberta")
        val d = CompletableDeferred<Boolean>()
        state.confirm = ConfirmRequest(title, message, confirmLabel, d)
        try {
            return d.await()
        } finally {
            state.confirm = null
        }
    }

    override suspend fun chooseTool(req: com.santiovox.quilproduction.nexus.ChoiceRequest): com.santiovox.quilproduction.nexus.Choice? {
        if (state.toolChoice != null) throw BridgeException("busy", "Já há uma escolha de ferramenta aberta")
        val d = CompletableDeferred<com.santiovox.quilproduction.nexus.Choice?>()
        state.toolChoice = com.santiovox.quilproduction.ui.ToolChoiceRequest(req, d)
        try {
            return d.await()
        } finally {
            state.toolChoice = null
        }
    }

    override suspend fun login(req: com.santiovox.quilproduction.accounts.LoginRequest): com.santiovox.quilproduction.accounts.LoginAnswer? {
        if (state.login != null) throw BridgeException("busy", "A tela de entrada já está aberta")
        state.login = req
        try {
            return req.answer.await()
        } finally {
            state.login = null
        }
    }

    override fun printPage(jobName: String): Boolean {
        return state.page?.print(this, jobName) ?: false
    }

    override suspend fun captureScreen(): android.graphics.Bitmap? {
        return state.page?.snapshot(this)
    }

    internal var currentAppId: String? = null
        private set
    private var lastBlocked: Pair<String, Long>? = null
    private var lastThumbAt = -1_000_000L

    /** Tempo de jogo: conta aqui, com o app na frente, e vale para qualquer motor e para quem sai sem fechar o programa. [playLeft] = segundos que ainda não fecham um minuto. */
    private var playSince = 0L; private var playLeft = 0L
    private fun played(seconds: Long) { val id = currentAppId ?: return; container.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { container.games.store.played(id, seconds, System.currentTimeMillis()) } } }

    override fun onResume() { super.onResume(); state.pad?.resume(); playSince = SystemClock.elapsedRealtime(); played(0) }

    override fun onPause() {
        super.onPause()
        val total = playLeft + (SystemClock.elapsedRealtime() - playSince) / 1000; playLeft = if (isFinishing) 0 else total % 60; played(total - playLeft)
        state.pad?.pause()
        maybeCaptureThumbnail()
    }

    /** O app pode continuar depois desta tela: nada fica esperando uma resposta que não virá. */
    override fun onDestroy() {
        pipReceiver?.let { runCatching { unregisterReceiver(it) } }
        pipReceiver = null
        val closed = BridgeException("cancelled", "A tela foi fechada")
        pickCont?.resumeWithException(closed)
        pickCont = null
        createCont?.resumeWithException(closed)
        createCont = null
        photoCont?.resumeWithException(closed)
        photoCont = null
        resultCont?.resumeWithException(closed)
        resultCont = null
        permissionCallback?.invoke(emptyMap())
        permissionCallback = null
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        super.onDestroy()
        live.remove(this)
    }

    /** A última tela do app, para o Início (o mais recente e os cards grandes): no máximo a cada 15 s (diálogos do Android também pausam a tela). */
    private fun maybeCaptureThumbnail() {
        val id = currentAppId ?: return
        val page = state.page ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastThumbAt < 15_000) return
        lastThumbAt = now
        fun save(jpeg: ByteArray) { container.appScope.launch { container.repository.saveThumb(id, jpeg) } }
        if (page is com.santiovox.quilproduction.runtime.WebSession) ThumbnailCapture.capture(this, page.view, ::save)
        // o GeckoView desenha numa superfície própria: quem copia é ele
        else container.appScope.launch(kotlinx.coroutines.Dispatchers.Main) { page.snapshot(this@RunnerActivity)?.let { b -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { save(ThumbnailCapture.jpeg(b)) } } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // tema fixo em Ajustes: a janela nasceu na cor do Android e passa já para a escolhida
        com.santiovox.quilproduction.ui.Look.run { val l = flow(this@RunnerActivity).value; if (l != com.santiovox.quilproduction.ui.Look.AUTO) window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (light(this@RunnerActivity)) 0xFFF4F3F8.toInt() else if (l == com.santiovox.quilproduction.ui.Look.BLACK) Color.BLACK else 0xFF13121A.toInt())) }
        val appId = resolveAppId(intent)
        if (appId == null) {
            onNoApp()
            return
        }
        currentAppId = appId
        live.add(this)
        // V5 item 15: a política de tela cheia vale ANTES do primeiro desenho (sem piscar com as barras e só depois esconder)
        val known = runCatching { kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { container.repository.get(appId) } }.getOrNull()
        known?.let { loadWindowPolicy(it) }
        state.pad = com.santiovox.quilproduction.pad.PadLink(this, appId) { state.page }.also { p ->
            val runtimes = known?.runtimes.orEmpty(); p.kind(com.santiovox.quilproduction.pad.AppKind.of(runtimes, known?.declaredDisplay == "fullscreen"))
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { val game = runCatching { container.games.store.byApp(appId) }.getOrNull() != null; if (game) runOnUiThread { p.kind(com.santiovox.quilproduction.pad.AppKind.of(runtimes, true)) } }
        }
        applyWindowPolicy()
        // Toque num widget do app: a ação é entregue ao app (não de novo quando o Android recria a tela).
        if (savedInstanceState == null) deliverLaunchAction(intent, appId)
        if (savedInstanceState == null) askFull(appId, intent)
        // Com "segundo plano" ligado, Voltar manda o app para trás em vez de fechá-lo.
        // (O BackHandler do Compose, registrado depois, tem prioridade para histórico e tela cheia.)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isHome) return // a tela inicial não sai com Voltar
                if (container.keeper.isActiveForApp(appId)) {
                    moveTaskToBack(true)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
        val repo = container.repository
        lifecycleScope.launch { repo.markOpened(appId) }
        if (savedInstanceState == null) container.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { repo.get(appId)?.let { com.santiovox.quilproduction.runtime.Shortcuts.opened(applicationContext, repo, it) } }

        setContent {
            QuilTheme(over = true) {
                // Observa o registro: se o app for atualizado enquanto está aberto, a tela recarrega com o código novo.
                val loaded by produceState(known?.let { Loaded.Ready(it) } ?: Loaded.Loading, appId) {
                    repo.observe(appId).collect { app -> value = app?.let { Loaded.Ready(it) } ?: Loaded.Missing }
                }
                when (val l = loaded) {
                    Loaded.Loading -> Unit
                    Loaded.Missing -> if (isHome) LaunchedEffect(Unit) { onNoApp() } else Text("App não encontrado.")
                    is Loaded.Ready -> {
                        LaunchedEffect(l.app.id) { applyTaskDescription(l.app) }
                        // o app foi atualizado com a janela aberta: o manifesto novo pode ter outro `display` ou `zoom`
                        LaunchedEffect(l.app.declaredDisplay, l.app.declaredZoom) { loadWindowPolicy(l.app); applyWindowPolicy() }
                        RunnerScreen(l.app, state, this@RunnerActivity, onExit = { if (isHome) openQuil() else finish() }, onOpenSettings = ::openAppSettings)
                        Cover()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val appId = currentAppId ?: return
        val want = resolveAppId(intent) ?: return
        if (want == appId) { deliverLaunchAction(intent, appId); askFull(appId, intent) } else elsewhere(intent, want)
    }

    /**
     * O pedido é de OUTRO app: com SINGLE_TOP o Android entrega a quem está na tela, sem olhar de quem é (notificação, Central ou atalho do app B com o A aberto).
     * Se o B já está aberto, ele recebe e vem para a frente; senão, abre na tarefa dele.
     */
    private fun elsewhere(intent: Intent, appId: String) {
        val there = live.firstOrNull { it !== this && it.currentAppId == appId }
        val task = there?.let { t -> runCatching { getSystemService(android.app.ActivityManager::class.java).appTasks.firstOrNull { @Suppress("DEPRECATION") (it.taskInfo?.persistentId == t.taskId) } }.getOrNull() }
        if (there != null && task != null) { there.onNewIntent(intent); task.moveToFront(); return }
        startActivity(Intent(intent).apply { removeFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    /** Numa tela com janelas (DeX), o app deve ocupar a tela inteira? O Android só aceita o pedido com a janela já em foco. */
    @Volatile private var wantsFull = false
    private fun askFull(appId: String, intent: Intent?) {
        val central = intent?.getBooleanExtra(com.santiovox.quilproduction.window.DesktopMode.EXTRA_FULL, false) == true
        lifecycleScope.launch {
            val game = state.declaredDisplay == "fullscreen" || kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { container.games.store.byApp(appId) }.getOrNull() } != null
            if (com.santiovox.quilproduction.window.DesktopMode.wants(this@RunnerActivity, game, central)) if (hasWindowFocus()) com.santiovox.quilproduction.window.DesktopMode.fill(this@RunnerActivity) else wantsFull = true
        }
    }

    /** Por cima do app, do lado do Quil (a página não enxerga nem cobre). */
    @Composable
    protected open fun Cover() = Unit

    /** Sem app para mostrar. */
    protected open fun onNoApp() = finish()

    /** Abre a lista de apps do Quil (saída da tela inicial). */
    protected fun openQuil() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun deliverLaunchAction(intent: Intent?, appId: String) {
        intent?.getStringExtra(EXTRA_LAUNCH_ACTION)?.let { LaunchActions.deliver(appId, it) }
        // atalho ou "Compartilhar com" que abre uma página do próprio app
        intent?.getStringExtra(EXTRA_LAUNCH_URL)?.let { com.santiovox.quilproduction.manifest.AppIntegration.safeUrl(it, 600_000) }?.let { path ->
            state.page?.open(path) ?: run { state.startPath = path }
        }
        // ação de notificação que abriu o app (V5 M-04): vai para a fila do próprio app
        intent?.let { runCatching { container.notifier.deliverFromActivity(appId, it) } }
    }

    private sealed interface Loaded {
        data object Loading : Loaded
        data object Missing : Loaded
        data class Ready(val app: AppEntity) : Loaded
    }

    @Suppress("DEPRECATION")
    private fun applyTaskDescription(app: AppEntity) {
        val icon = if (app.hasIcon) BitmapFactory.decodeFile(container.repository.iconFile(app.id).path) else null
        setTaskDescription(ActivityManager.TaskDescription(app.name, icon))
    }

    // ---------------------------------------------------------------- RunnerHost

    override fun requestAndroidPermissions(perms: List<String>, requireAll: Boolean, cb: (Boolean) -> Unit) {
        fun satisfied(isGranted: (String) -> Boolean) = if (requireAll) perms.all(isGranted) else perms.any(isGranted)
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (satisfied { it !in missing }) {
            cb(true)
            return
        }
        if (permissionCallback != null) { // já há um diálogo aberto
            cb(false)
            return
        }
        permissionCallback = { result -> cb(satisfied { p -> p !in missing || result[p] == true }) }
        permissionLauncher.launch(missing.toTypedArray())
    }

    override fun launchFileChooser(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        return try {
            // showSaveFilePicker: o Quil monta o pedido de criar arquivo (nome sugerido e tipo), igual em qualquer versão do WebView
            val intent = if (params.mode == WebChromeClient.FileChooserParams.MODE_SAVE) {
                val accept = params.acceptTypes.orEmpty().flatMap { it.split(',') }.map { it.trim() }
                val mime = accept.firstOrNull { '/' in it && '*' !in it }
                    ?: accept.firstOrNull { it.startsWith(".") }?.let { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1).lowercase()) }
                com.santiovox.quilproduction.runtime.SystemPicker.save(this, android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    .setType(mime ?: "application/octet-stream").putExtra(android.content.Intent.EXTRA_TITLE, params.filenameHint?.takeIf { it.isNotBlank() } ?: "arquivo"))
            } else com.santiovox.quilproduction.runtime.SystemPicker.open(this, params.createIntent(), params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
            fileLauncher.launch(intent)
            true
        } catch (e: Exception) {
            android.util.Log.w("Quil", "seletor de arquivos: ${e.javaClass.simpleName}: ${e.message}")
            fileCallback = null
            callback.onReceiveValue(null)
            false
        }
    }

    override suspend fun pickFiles(mimeTypes: List<String>, multiple: Boolean): List<Uri> =
        suspendCancellableCoroutine { c ->
            if (pickCont != null) {
                c.resumeWithException(BridgeException("busy", "Já há um seletor de arquivos aberto"))
                return@suspendCancellableCoroutine
            }
            pickCont = c
            c.invokeOnCancellation { pickCont = null }
            opening(c, { pickCont = null }) { if (multiple) pickMultiLauncher.launch(mimeTypes.toTypedArray()) else pickOneLauncher.launch(mimeTypes.toTypedArray()) }
        }

    override suspend fun createDocument(name: String, mime: String): Uri? =
        suspendCancellableCoroutine { c ->
            if (createCont != null) {
                c.resumeWithException(BridgeException("busy", "Já há um diálogo de salvar aberto"))
                return@suspendCancellableCoroutine
            }
            createCont = c
            c.invokeOnCancellation { createCont = null }
            opening(c, { createCont = null }) { createLauncher.launch(name to mime) }
        }

    override suspend fun pickFolder(): Uri? =
        suspendCancellableCoroutine { c ->
            if (folderCont != null) {
                c.resumeWithException(BridgeException("busy", "Já há um seletor de pasta aberto"))
                return@suspendCancellableCoroutine
            }
            folderCont = c
            c.invokeOnCancellation { folderCont = null }
            opening(c, { folderCont = null }, com.santiovox.quilproduction.runtime.SystemPicker.canPickFolder(this)) { folderLauncher.launch(null) }
        }

    override suspend fun takePicture(output: Uri): Boolean =
        suspendCancellableCoroutine { c ->
            if (photoCont != null) {
                c.resumeWithException(BridgeException("busy", "A câmera já está aberta"))
                return@suspendCancellableCoroutine
            }
            photoCont = c
            c.invokeOnCancellation { photoCont = null }
            opening(c, { photoCont = null }, com.santiovox.quilproduction.runtime.SystemPicker.canTakePicture(this)) { photoLauncher.launch(output) }
        }

    /** Downloads por navegação não são suportados: o app baixa com Quil.http.fetch e salva com Quil.files.save. */
    override fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mime: String?) {
        notifyBlocked("Este app tentou um download direto, que o Quil não suporta. O app deve usar Quil.http.fetch() e Quil.files.save().")
    }

    // ---------------------------------------------------------------- V2: permissões e janela

    /** Mostra "«App» quer usar X" por cima do app e espera a resposta do usuário. */
    override suspend fun ask(app: AppEntity, perm: QuilPermission, declared: Boolean): PromptResult {
        val d = CompletableDeferred<PromptResult>()
        state.prompt = PromptRequest(app, perm, declared, d)
        try {
            return d.await()
        } finally {
            state.prompt = null
        }
    }

    override fun setKeepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun setOrientation(mode: String): Boolean {
        requestedOrientation = when (mode) {
            "auto" -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "portrait-reverse" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            "landscape-reverse" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            "sensor" -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            else -> return false
        }
        return true
    }

    override fun setImmersive(on: Boolean) {
        state.appImmersive = on
        applyWindowPolicy()
    }

    // ---------------------------------------------------------------- janela compacta (PiP)

    private var pipAuto = false
    private var pipParams: android.app.PictureInPictureParams? = null
    private var pipReceiver: android.content.BroadcastReceiver? = null

    override fun pictureInPicture(params: android.app.PictureInPictureParams, enter: Boolean, auto: Boolean): Boolean {
        val appId = currentAppId ?: return false
        if (pipReceiver == null) {
            pipReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val id = intent.data?.lastPathSegment ?: return
                    com.santiovox.quilproduction.runtime.PipModule.emit(appId, "pip.action", org.json.JSONObject().put("id", id))
                }
            }
            ContextCompat.registerReceiver(this, pipReceiver, android.content.IntentFilter(com.santiovox.quilproduction.runtime.PipModule.action(appId)).apply { addDataScheme("quil-pip") }, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        pipAuto = auto; pipParams = params
        return runCatching { setPictureInPictureParams(params); !enter || enterPictureInPictureMode(params) }.getOrDefault(false)
    }

    // do Android 12 em diante o próprio sistema entra sozinho (setAutoEnterEnabled)
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pipAuto && Build.VERSION.SDK_INT < 31) pipParams?.let { p -> runCatching { enterPictureInPictureMode(p) } }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        state.compact = isInPictureInPictureMode
        currentAppId?.let { com.santiovox.quilproduction.runtime.PipModule.emit(it, "pip.mode", org.json.JSONObject().put("active", isInPictureInPictureMode).put("width", newConfig.screenWidthDp).put("height", newConfig.screenHeightDp)) }
    }

    /** `display` e `zoom` declarados pelo app e as escolhas do usuário para ele. */
    private fun loadWindowPolicy(app: AppEntity) {
        state.declaredDisplay = app.declaredDisplay
        state.declaredZoom = com.santiovox.quilproduction.window.WindowPolicy.declaredZoom(app.declaredZoom, app.legacy)
        state.fullscreenByDefault = container.windowPrefs.fullscreenByDefault()
        state.userDisplay = container.windowPrefs.display(app.id)
        state.userZoom = container.windowPrefs.zoom(app.id)
        state.exitIcon = container.windowPrefs.effectiveExitIcon(app.id)
    }

    /** Barras e recorte conforme a política em vigor. Também no retorno do foco: o seletor de arquivos e os diálogos as trazem de volta. */
    private fun applyWindowPolicy() {
        val hide = state.immersive || state.customView != null
        com.santiovox.quilproduction.window.WindowChrome.apply(window, window.decorView, hide, cutoutIntoShortEdges = state.immersive)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && wantsFull) { wantsFull = false; com.santiovox.quilproduction.window.DesktopMode.fill(this) }
        if (hasFocus) currentAppId?.let { id ->
            // a escolha pode ter mudado em Ajustes ou Detalhes com o app aberto; o ícone que some sozinho reaparece por instantes ao voltar
            state.exitIcon = container.windowPrefs.effectiveExitIcon(id)
            state.fullscreenByDefault = container.windowPrefs.fullscreenByDefault()
            state.exitPulse++
            applyWindowPolicy()
        }
    }

    override fun windowInfo(): org.json.JSONObject {
        val d = state.display
        val z = state.zoom
        return org.json.JSONObject()
            .put("immersive", d.on).put("source", d.source)
            .put("declared", state.declaredDisplay.ifEmpty { org.json.JSONObject.NULL })
            .put("user", state.userDisplay.id.ifEmpty { "follow" }).put("exitIcon", state.exitIcon.id)
            .put("zoom", org.json.JSONObject().put("page", z.on).put("source", z.source)
                .put("declared", state.declaredZoom.ifEmpty { "fixed" }).put("user", state.userZoom.id.ifEmpty { "follow" }))
    }

    override fun shareText(text: String?, url: String?): Boolean {
        val body = listOfNotNull(text?.takeIf { it.isNotBlank() }, url?.takeIf { it.isNotBlank() }).joinToString("\n")
        if (body.isEmpty()) return false
        return try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), null))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    override fun openSpecialAccessSettings(kind: SpecialAccess) {
        // "Acesso a todos os arquivos" só existe no Android 11+; alarmes exatos, no 12+ (SpecialAccesses.intent devolve null)
        val intent = com.santiovox.quilproduction.permissions.SpecialAccesses.intent(this, kind) ?: return
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            when {
                kind == SpecialAccess.ALL_FILES && Build.VERSION.SDK_INT >= 30 -> runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                else -> runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())) }
            }
        }
    }

    override fun notifyBlocked(message: String, offerSettings: Boolean) {
        // Uma página não pode inundar a tela com avisos iguais.
        val now = SystemClock.elapsedRealtime()
        val last = lastBlocked
        if (last != null && last.first == message && now - last.second < 5_000) return
        lastBlocked = message to now
        state.messages.tryEmit(BlockedMessage(message, offerSettings))
    }

    override fun showMessage(message: String) {
        state.messages.tryEmit(BlockedMessage(message, false))
    }

    override fun openExternal(uri: Uri) {
        if (uri.scheme !in setOf("http", "https", "mailto", "tel", "sms", "geo")) return
        if (!com.santiovox.quilproduction.runtime.SystemPicker.hasBrowser(this, uri)) return notifyBlocked("Este aparelho não abre este link. Abra em outro: $uri")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            notifyBlocked("Nenhum aplicativo encontrado para abrir este link.")
        }
    }

    override fun onProgress(percent: Int) { state.progress = percent }
    override fun onHistoryChanged(canGoBack: Boolean) { state.canGoBack = canGoBack }
    override fun onMainFrameError(description: String) { state.failure = "Não foi possível carregar o app ($description)." }

    override fun onRenderProcessGone(crashed: Boolean) {
        state.failure = if (crashed) "A página travou e foi encerrada." else "O Android encerrou a página (pouca memória). Seus dados salvos continuam."
    }

    override fun showCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        hideCustomView()
        state.customView = view
        state.customCallback = callback
    }

    override fun pageFullscreen(on: Boolean) { state.pageFullscreen = on }

    override fun hideCustomView() {
        if (state.pageFullscreen) state.page?.exitFullscreen()
        if (state.customView == null) return
        state.customView = null
        state.customCallback?.onCustomViewHidden()
        state.customCallback = null
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    companion object {
        const val EXTRA_LAUNCH_ACTION = "quil.launchAction"
        const val EXTRA_LAUNCH_URL = "quil.launchUrl"
        private val live = java.util.concurrent.CopyOnWriteArraySet<RunnerActivity>()

        /** O app ainda tem tela viva neste processo? */
        fun isLive(appId: String) = live.any { it.currentAppId == appId }

        /** O texto da página aberta (o trecho marcado, se houver); null sem janela neste processo. Chame na thread principal. */
        suspend fun pageText(appId: String): String? = live.firstOrNull { it.currentAppId == appId }?.state?.page?.text()

        /** Traz a janela para a tela inteira (DeX e janelas do Android). */
        fun fill(appId: String, tell: (String?) -> Unit) = live.firstOrNull { it.currentAppId == appId }?.let { com.santiovox.quilproduction.window.DesktopMode.fill(it, true, tell) } ?: Unit
        fun windowed(appId: String) = live.any { it.currentAppId == appId && com.santiovox.quilproduction.window.DesktopMode.windowed(it) }

        /** V5 §54: apps em modo offline estrito abrem no processo selado ([RunnerActivitySealed]). */
        fun activityFor(context: Context, appId: String): Class<out RunnerActivity> =
            if (com.santiovox.quilproduction.runtime.Isolation.strict(context, appId)) RunnerActivitySealed::class.java else RunnerActivity::class.java

        /** SINGLE_TOP: até o Android 9, sem ele, atalho e notificação chegavam ao app aberto e ainda criavam outra tela dele por cima. Ver [elsewhere]. */
        fun intent(context: Context, appId: String): Intent =
            Intent(context, activityFor(context, appId)).setData("quil://app/$appId".toUri()).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

        internal fun appIdFrom(intent: Intent?): String? {
            val data = intent?.data ?: return null
            if (data.scheme != "quil" || data.host != "app") return null
            return data.pathSegments.firstOrNull()?.takeIf { VirtualHost.isValidId(it) }
        }
    }
}

/**
 * O mesmo executor no processo `:selado` (V5 §54): o kernel recusa sockets de rede e connect() em todo o processo
 * ([com.santiovox.quilproduction.runtime.NetSeal]). Só apps em modo offline estrito abrem aqui.
 */
class RunnerActivitySealed : RunnerActivity()
