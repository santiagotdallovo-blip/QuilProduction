package com.santiovox.quilproduction.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import android.app.Activity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarResult
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.BridgeServices
import com.santiovox.quilproduction.runtime.FeedbackInput
import kotlinx.coroutines.launch
import com.santiovox.quilproduction.runtime.RunnerHost
import com.santiovox.quilproduction.runtime.RetainedSessions
import com.santiovox.quilproduction.runtime.SwappableHost
import android.content.MutableContextWrapper
import com.santiovox.quilproduction.runtime.WebViewFactory
import kotlinx.coroutines.flow.MutableSharedFlow

data class BlockedMessage(val text: String, val offerSettings: Boolean)

/** Pergunta de sim/não sobre uma ação concreta; [answer] é completada uma única vez. */
class ConfirmRequest(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val answer: kotlinx.coroutines.CompletableDeferred<Boolean>,
)

/** Estado observável da tela de execução; a RunnerActivity (RunnerHost) escreve, o Compose lê. */
class RunnerState {
    var progress by mutableIntStateOf(0)
    var canGoBack by mutableStateOf(false)
    var failure by mutableStateOf<String?>(null)
    var customView by mutableStateOf<View?>(null)
    var customCallback: WebChromeClient.CustomViewCallback? = null

    /** O controle neste app (AD-21): tradução em teclas, controles na tela, giroscópio. */
    var pad: com.santiovox.quilproduction.pad.PadLink? = null

    /** Janela compacta (PiP): só a página, sem botões nem avisos do Quil por cima. */
    var compact by mutableStateOf(false)

    /** Página do app a abrir no lugar da entrada (atalho, "Compartilhar com"); vale uma vez. */
    var startPath: String? = null

    /** A View do app, para tirar a prévia da grade. Não é estado de tela: não precisa recompor. */
    var captureView: View? = null

    /** Pergunta de permissão em andamento (null = nenhuma). */
    var prompt by mutableStateOf<PromptRequest?>(null)

    /** Confirmação extra de uma ação específica (instalar pacotes, apagar muita coisa...). */
    var confirm by mutableStateOf<ConfirmRequest?>(null)

    /** Nexus: escolha do app que atende uma ferramenta (null = nenhuma aberta). */
    var toolChoice by mutableStateOf<ToolChoiceRequest?>(null)

    /** `Quil.login`: escolher ou criar um perfil (null = nenhuma aberta). */
    var login by mutableStateOf<com.santiovox.quilproduction.accounts.LoginRequest?>(null)

    /** Pedido do app em tempo de execução (Quil.screen.immersive); null = o app não pediu nada. */
    var appImmersive by mutableStateOf<Boolean?>(null)

    /** O usuário tocou em "Sair da tela cheia" nesta abertura: vale mais que qualquer pedido do app. */
    var exitedImmersive by mutableStateOf(false)

    /**
     * O mesmo caminho do botão "Sair da tela cheia", para a tecla Esc (a Activity a recebe antes do WebView). Existe em tela cheia, a menos que
     * o usuário tenha ESCONDIDO o ícone; null = a tecla segue para a página. Não é estado de tela: não precisa recompor.
     */
    var exitImmersiveFromKeyboard: (() -> Unit)? = null

    /** Ícone "Sair da tela cheia" (escolha do app ou geral) e o contador que o faz reaparecer por instantes no modo "some sozinho". */
    var exitIcon by mutableStateOf(com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.FADE)
    var exitPulse by mutableIntStateOf(0)

    /** `display` e `zoom` do manifesto e as escolhas do usuário (Detalhes), lidos antes do primeiro desenho. */
    var declaredDisplay by mutableStateOf("")
    var fullscreenByDefault by mutableStateOf(true)
    var userDisplay by mutableStateOf(com.santiovox.quilproduction.window.WindowPolicy.UserDisplay.FOLLOW)
    var declaredZoom by mutableStateOf("")
    var userZoom by mutableStateOf(com.santiovox.quilproduction.window.WindowPolicy.UserZoom.FOLLOW)

    /** O que vale agora para a tela cheia e de onde vem (usuário, app, manifesto ou padrão). */
    val display: com.santiovox.quilproduction.window.WindowPolicy.Effective
        get() = com.santiovox.quilproduction.window.WindowPolicy.display(declaredDisplay, userDisplay, appImmersive, exitedImmersive, fullscreenByDefault)

    /** Zoom da página inteira em vigor (decidido ao criar o WebView). */
    val zoom: com.santiovox.quilproduction.window.WindowPolicy.Effective
        get() = com.santiovox.quilproduction.window.WindowPolicy.zoom(declaredZoom, userZoom)

    /** Barras do sistema escondidas (tela cheia). */
    val immersive: Boolean get() = display.on

    /** A página aberta agora; null antes de ela existir. */
    var page: com.santiovox.quilproduction.runtime.PageSession? = null

    /** Um elemento da página está em tela cheia no próprio lugar (GeckoView). */
    var pageFullscreen by mutableStateOf(false)

    /** O app está abrindo do zero e a página ainda não desenhou: o ícone dele fica à vista no lugar da tela em branco. */
    var opening by mutableStateOf(false)

    /** Muda para recriar a página (recarregar depois de uma falha). */
    var generation by mutableIntStateOf(0)
    val messages = MutableSharedFlow<BlockedMessage>(extraBufferCapacity = 8)
}

@Composable
fun RunnerScreen(
    app: AppEntity,
    state: RunnerState,
    host: RunnerHost,
    onExit: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val container = context.container
    val unsupported = remember(app.id, state.generation) { WebViewFactory.unsupportedReason()?.takeIf { com.santiovox.quilproduction.runtime.WebEngines.of(context, app.id) == com.santiovox.quilproduction.runtime.WebEngine.WEBVIEW } }
    // dados que chegaram de outro aparelho, voltaram de uma versão ou ficaram pela metade numa queda: entram antes de a página existir
    var settling by remember(app.id) { mutableStateOf(com.santiovox.quilproduction.runtime.Continuity.unsettled(context, app.id)) }
    var unsettled by remember(app.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(app.id, settling) {
        if (settling) runCatching { com.santiovox.quilproduction.runtime.Continuity.settle(context, app.id) }
            .onSuccess { settling = false }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; unsettled = it.message ?: "Erro desconhecido"; settling = false }
    }
    val perf = rememberPerf(app, active = unsupported == null && !settling && unsettled == null && state.failure == null)
    perf.engine = { com.santiovox.quilproduction.runtime.WebEngines.of(context, app.id).label }
    val snackbar = remember { SnackbarHostState() }
    val fullscreen = state.customView != null || state.pageFullscreen
    val hideBars = fullscreen || state.immersive

    BackHandler(enabled = fullscreen || state.canGoBack) {
        if (fullscreen) host.hideCustomView() else state.page?.goBack()
    }

    LaunchedEffect(Unit) {
        state.messages.collect { m ->
            val result = snackbar.showSnackbar(
                message = m.text,
                actionLabel = if (m.offerSettings) "Configurações" else null,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) onOpenSettings()
        }
    }

    // Feedback nativo com o app aberto (não depende do HTML do app): no primeiro erro desta abertura, um aviso discreto
    // com "Contar" abre o formulário do Quil. Uma vez por abertura, para não incomodar.
    val openedAt = remember(app.id) { System.currentTimeMillis() }
    LaunchedEffect(app.id) {
        val diag = container.diagnostics
        var offered = false
        diag.revision.collect { rev ->
            if (offered || rev < openedAt) return@collect
            val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { diag.query(appId = app.id, categories = setOf("error", "crash", "runtime", "webview"), minSeverity = "ERROR", limit = 5) }
                    .getOrDefault(emptyList())
            }.firstOrNull { it.lastSeen >= openedAt && it.source != "app" } ?: return@collect
            offered = true
            val r = snackbar.showSnackbar("«${app.name}» teve um erro. Algo deu errado?", actionLabel = "Contar", withDismissAction = true, duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) {
                val f = runCatching { host.openFeedback(app.name, FeedbackInput(type = "bug", observed = fresh.message.take(400))) }.getOrNull() ?: return@collect
                runCatching { com.santiovox.quilproduction.runtime.DiagnosticsModule.submitNative(diag, app, f, "quil-aviso", host) }
                snackbar.showSnackbar("Obrigado. Está em Feedback e Erros, no Quil.")
            }
        }
    }

    // Tela cheia (pedida pelo app, pelo manifesto ou pelo usuário) e vídeo em tela cheia: barras escondidas, recorte ocupado.
    val view = LocalView.current
    LaunchedEffect(hideBars, state.immersive) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        com.santiovox.quilproduction.window.WindowChrome.apply(window, view, hideBars, cutoutIntoShortEdges = state.immersive)
    }

    // Em tela cheia o fundo atrás do recorte e das bordas é preto (jogo, vídeo, mapa); fora dela, o fundo do Quil.
    Box(Modifier.fillMaxSize().background(if (state.immersive) Color.Black else MaterialTheme.colorScheme.background)) {
        val failure = state.failure
        when {
            unsupported != null -> {
                // o app pode sair daqui já funcionando: o motor que vem no Quil não depende do WebView do aparelho
                val engineScope = androidx.compose.runtime.rememberCoroutineScope()
                val gecko = remember(app.id, state.generation) { com.santiovox.quilproduction.runtime.WebEngines.why(context, app.id) == null }
                val useGecko: () -> Unit = { engineScope.launch { runCatching { com.santiovox.quilproduction.runtime.WebEngines.move(context, app.id, com.santiovox.quilproduction.runtime.WebEngine.GECKO) }; state.generation++ } }
                val update: () -> Unit = {
                    runCatching { context.startActivity(WebViewFactory.updateIntent()) }.onFailure {
                        val pkg = WebViewFactory.provider()?.packageName ?: "com.google.android.webview"
                        runCatching {
                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }
                Message(
                    QIcons.Globe, "WebView desatualizado", unsupported + if (gecko) "\n\nOu abra este app no GeckoView, o motor que vem no Quil. O que ele tiver guardado no WebView continua lá." else if (com.santiovox.quilproduction.runtime.Isolation.strict(context, app.id)) "\n\nEste app está no modo offline estrito, que só existe com o WebView. Para abri-lo no GeckoView, desligue o modo em Detalhes > Isolamento." else "",
                    if (gecko) "Abrir no GeckoView" else "Atualizar o WebView", if (gecko) useGecko else update,
                    secondary = if (gecko) "Atualizar o WebView" to update else "Fechar" to onExit,
                    tertiary = if (gecko) "Fechar" to onExit else null,
                )
            }
            settling -> androidx.compose.foundation.layout.Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator(Modifier.size(136.dp), strokeWidth = 5.dp); AppIcon(app, size = 80.dp) }
                Text("Colocando os dados de «${app.name}» no lugar…", Modifier.padding(top = 20.dp, start = 24.dp, end = 24.dp), color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
            }
            unsettled != null -> Message(
                QIcons.History, "Os dados ainda não entraram", "Nada foi perdido: a cópia continua guardada. ${unsettled.orEmpty()}", "Tentar de novo",
                { unsettled = null; settling = true }, secondary = "Fechar" to onExit,
            )
            failure != null -> Message(
                QIcons.TriangleAlert, "O app parou", failure, "Recarregar",
                { state.failure = null; state.progress = 0; state.canGoBack = false; state.generation++ },
                secondary = "Fechar" to onExit,
                // a falha já foi para a central; o usuário pode contar o que estava fazendo
                tertiary = "Contar o que aconteceu" to {
                    container.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                        // a página caiu: não há tela do app para capturar
                        val activity = context as? Activity ?: return@launch
                        val f = runCatching { com.santiovox.quilproduction.runtime.FeedbackDialog.show(activity, app.name, FeedbackInput(type = "bug", title = "O app parou", observed = failure)) }.getOrNull() ?: return@launch
                        com.santiovox.quilproduction.runtime.DiagnosticsModule.submitNative(container.diagnostics, app, f, "quil-falha")
                    }
                },
            )
            else -> {
                // A página ocupa SEMPRE a área segura: fora das barras (quando visíveis), do recorte da câmera e do teclado. Nenhum botão do app
                // fica sob o furo, a barra de gestos ou o teclado, mesmo em tela cheia e em página que não trata `env(safe-area-inset-*)`.
                Box(Modifier.fillMaxSize().then(if (hideBars) Modifier.displayCutoutPadding().imePadding() else Modifier.systemBarsPadding().displayCutoutPadding().imePadding())) {
                    // criar a página ocupa a thread por um bom tempo: a capa é desenhada antes
                    var painted by remember { mutableStateOf(container.retained.isDetached(app.id).also { if (!it) state.opening = true }) }
                    LaunchedEffect(Unit) { if (!painted) { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; painted = true } }
                    if (painted) androidx.compose.runtime.key(state.generation, app.updatedAt) {
                        val generation = state.generation
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                // App que continuou rodando depois de fechado: volta a MESMA sessão (página e Linux ligados).
                                val kept = container.retained.take(app.id, app.updatedAt)
                                val entry = if (kept != null) {
                                    kept.context.baseContext = ctx
                                    kept.host.current = host
                                    state.canGoBack = kept.session.canGoBack
                                    state.startPath?.let { kept.session.open(it) }
                                    state.startPath = null
                                    kept
                                } else {
                                    state.opening = true
                                    val swappable = SwappableHost(host)
                                    val wrapper = MutableContextWrapper(ctx)
                                    val services = BridgeServices(ctx.applicationContext, swappable, container.http, container.notifier, container.keeper, container.repository, container.audit, container.debug, container.diagnostics)
                                    val session = com.santiovox.quilproduction.runtime.WebEngines.create(wrapper, app, container.registry, container.repository, swappable, services, path = state.startPath.also { state.startPath = null })
                                    RetainedSessions.Entry(session, swappable, wrapper, app.updatedAt)
                                }
                                val page = entry.session.view
                                state.page = entry.session
                                // sessão mantida em segundo plano: a escala de fonte pode ter mudado enquanto ela esperava
                                entry.session.textScale(ctx.resources.configuration.fontScale)
                                state.captureView = page
                                FrameLayout(ctx).apply {
                                    addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                                    // camada dos widgets de outros apps (Quil.appWidgets): por cima da página; toques fora
                                    // dos widgets atravessam para a página
                                    val widgets = FrameLayout(ctx)
                                    addView(widgets, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                                    com.santiovox.quilproduction.runtime.AppWidgetHosting.attach(ctx.applicationContext, app.id, widgets)
                                    setTag(com.santiovox.quilproduction.R.id.quil_widget_layer, widgets)
                                    com.santiovox.quilproduction.runtime.ArModule.attach(app.id, this, page as? WebView)
                                    tag = entry
                                    // Sem isto o teclado e o controle só chegavam à página depois do primeiro toque (medido: Esc não gerava keydown).
                                    page.post { if (page.isAttachedToWindow && !page.hasFocus()) page.requestFocus() }
                                }
                            },
                            onRelease = { holder ->
                                (holder.getTag(com.santiovox.quilproduction.R.id.quil_widget_layer) as? FrameLayout)?.let {
                                    com.santiovox.quilproduction.runtime.AppWidgetHosting.detach(holder.context.applicationContext, app.id, it)
                                }
                                com.santiovox.quilproduction.runtime.ArModule.detach(app.id, holder)
                                val entry = holder.tag as? RetainedSessions.Entry ?: return@AndroidView
                                val view = entry.session.view
                                if (state.page === entry.session) { state.page = null; state.pageFullscreen = false }
                                if (state.captureView === view) state.captureView = null
                                holder.removeAllViews()
                                // Só continua se o app pediu (e o usuário confirmou) e a tela está saindo: recarregar,
                                // atualizar, remover ou a página morrer encerram a sessão como antes.
                                val closing = state.failure == null && state.generation == generation &&
                                    container.registry.get(app.id)?.updatedAt == entry.updatedAt
                                if (closing && container.keeper.retains(app.id)) {
                                    // um diálogo aberto some com a tela: responde (sem gravar decisão) para não travar a fila
                                    state.prompt?.answer?.cancel()
                                    state.confirm?.answer?.complete(false)
                                    container.retained.keep(app.id, entry)
                                } else {
                                    entry.session.destroy()
                                }
                            },
                        )
                    }
                    if (!state.compact) state.pad?.let { PadOverlay(it) { context.startActivity(com.santiovox.quilproduction.HubActivity.intent(context, app.id)) } }
                    if (state.progress in 1..99 && !state.opening) {
                        LinearProgressIndicator(
                            progress = { state.progress / 100f },
                            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                        )
                    }
                }
                LaunchedEffect(state.generation, state.opening) { if (state.opening) { kotlinx.coroutines.delay(OPENING_MS); state.opening = false } }
                LaunchedEffect(state.progress) { if (state.progress >= 70) state.opening = false }
            }
        }

        // Vai de borda a borda, com o anel no centro exato da janela: é a continuação da imagem que o Android mostrou ao abrir (janela_abertura.xml). Não recebe toques.
        if (unsupported == null && state.failure == null && !settling) androidx.compose.animation.AnimatedVisibility(state.opening && !state.compact, enter = androidx.compose.animation.EnterTransition.None, exit = androidx.compose.animation.fadeOut()) { Opening(app, state.progress) }

        state.customView?.let { custom ->
            AndroidView(factory = { custom }, modifier = Modifier.fillMaxSize().background(Color.Black))
        }

        // Saída óbvia da tela cheia: à vista (discreta), dentro da área segura (fora do recorte e dos gestos), a menos que o usuário a esconda
        val inImmersive = state.immersive && state.customView == null && !state.compact && !state.opening
        val exitIcon = state.exitIcon
        var exitRecent by remember { mutableStateOf(true) }
        LaunchedEffect(exitIcon, state.exitPulse, inImmersive) {
            if (exitIcon != com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.FADE || !inImmersive) return@LaunchedEffect
            exitRecent = true
            kotlinx.coroutines.delay(EXIT_ICON_FADE_MS)
            exitRecent = false
        }
        val exploring = rememberTouchExploration()
        ScreenReaderNotice(app.id, exploring)
        val showExit = inImmersive && com.santiovox.quilproduction.window.WindowPolicy.exitIconVisible(exitIcon, exitRecent, exploring)
        val escLeaves = inImmersive && exitIcon != com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.HIDE
        val leaveImmersive by rememberUpdatedState {
            state.exitedImmersive = true
            container.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                val r = snackbar.showSnackbar("Tela cheia desligada neste uso.", actionLabel = "Não pedir mais", duration = SnackbarDuration.Long)
                if (r == SnackbarResult.ActionPerformed) container.windowPrefs.setDisplay(app.id, com.santiovox.quilproduction.window.WindowPolicy.UserDisplay.NEVER)
            }
        }
        // Teclado e chave de acesso: o Tab fica dentro da página (o WebView só entrega o foco por busca direcional e o botão está dentro da
        // área dele; medido em WindowZoomTest), então a tecla Esc, como no navegador, faz o mesmo que o botão (escondido: a tecla é da página).
        DisposableEffect(escLeaves) {
            state.exitImmersiveFromKeyboard = if (escLeaves) ({ leaveImmersive() }) else null
            onDispose { state.exitImmersiveFromKeyboard = null }
        }
        if (showExit) {
            ImmersiveExit(
                Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing), state.exitIcon,
                onHide = { mode, everywhere ->
                    if (everywhere) { container.windowPrefs.setExitIcon(app.id, null); container.windowPrefs.setGeneralExitIcon(mode) }
                    else container.windowPrefs.setExitIcon(app.id, mode)
                    state.exitIcon = mode
                    container.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                        snackbar.showSnackbar(
                            if (mode == com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.HIDE) "Ícone escondido. Para sair: passe o dedo na borda e use Voltar. Para trazê-lo de volta: Ajustes, ou Detalhes → Janela."
                            else if (mode == com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.SHOW) "O ícone fica sempre à vista neste app."
                            else "O ícone aparece por alguns segundos e some. Para mudar: Ajustes, ou Detalhes → Janela.",
                            duration = SnackbarDuration.Long,
                        )
                    }
                },
                onCentral = { context.startActivity(com.santiovox.quilproduction.HubActivity.intent(context, app.id)) },
            ) { leaveImmersive() }
        }

        if (perf.showing && !state.compact && state.failure == null) Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            PerfHud(perf, onHide = { com.santiovox.quilproduction.perf.PerfProfiles.meter(context, app.id, false) }, onProfile = { context.startActivity(com.santiovox.quilproduction.MainActivity.at(context, "desempenho/${app.id}")) })
        }

        if (!state.compact) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(8.dp))

        val debugging = remember(app.id) { container.debugSettings.isEnabled(app.id) }
        if (debugging && !state.compact) {
            var panel by remember { mutableStateOf(false) }
            val revision by container.debug.revision.collectAsStateWithLifecycle()
            val errors = remember(revision) { container.debug.errorCount(app.id) }
            SmallFloatingActionButton(
                onClick = { panel = true },
                containerColor = if (errors > 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.align(Alignment.BottomEnd).systemBarsPadding().padding(12.dp),
            ) {
                androidx.compose.foundation.layout.Row(Modifier.padding(horizontal = 10.dp).clearAndSetSemantics { contentDescription = if (errors > 0) "Depuração, $errors erros" else "Depuração" }, verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(QIcons.Bug, null, Modifier.size(20.dp)); if (errors > 0) Text("$errors", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (panel) DebugPanel(app, onDismiss = { panel = false }, onReload = { panel = false; state.generation++ })
        }

        state.prompt?.let { PermissionDialog(it) }
        state.toolChoice?.let { ToolChoiceDialog(it) }
        state.login?.let { LoginDialog(it) }
        state.confirm?.let { req ->
            val sure = rememberDeliberate(req)
            AlertDialog(
                onDismissRequest = { req.answer.complete(false) },
                title = { Text(req.title) },
                text = { Text(req.message) },
                confirmButton = { androidx.compose.material3.TextButton(onClick = { sure { req.answer.complete(true) } }, modifier = Modifier.deliberate(sure)) { Text(req.confirmLabel) } },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { req.answer.complete(false) }, modifier = Modifier.firstFocus(req)) { Text("Cancelar") } },
            )
        }
    }
}

@Composable
private fun Message(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    text: String,
    primary: String,
    onPrimary: () -> Unit,
    secondary: Pair<String, () -> Unit>? = null,
    tertiary: Pair<String, () -> Unit>? = null,
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().verticalScroll(androidx.compose.foundation.rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
        Blank(icon, title, text) {
            Button(onClick = onPrimary, modifier = Modifier.firstFocus(title)) { Text(primary) }
            if (secondary != null) OutlinedButton(onClick = secondary.second) { Text(secondary.first) }
            if (tertiary != null) androidx.compose.material3.TextButton(onClick = tertiary.second) { Text(tertiary.first) }
        }
    }
}

/** A página que demora mais que isto para começar aparece como estiver: o ícone não pode esconder um app que abriu em branco. */
private const val OPENING_MS = 6_000L

/** O app abrindo: o ícone dele no anel, na cor do tema da pessoa. */
@Composable
private fun Opening(app: AppEntity, progress: Int) = com.santiovox.quilproduction.ui.QuilTheme(central = true) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).clearAndSetSemantics { contentDescription = "Abrindo ${app.name}" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Ring(progress / 100f, size = 136.dp, thickness = 5.dp) { AppIcon(app, size = 80.dp) }
        Text(app.name, Modifier.weight(1f).padding(24.dp, 20.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground)
    }
}

/** Quanto tempo o ícone fica à vista no modo "some sozinho". */
private const val EXIT_ICON_FADE_MS = 4_000L

/** Exploração por toque ligada (TalkBack), acompanhando a mudança com o app aberto. */
@Composable
private fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(android.view.accessibility.AccessibilityManager::class.java) }
    var on by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** Leitor de tela ligado depois que o WebView já tinha lido o estado: a página ficaria muda para sempre. Oferece reabrir (veja [ScreenReaderState]). */
@Composable
private fun ScreenReaderNotice(appId: String, exploring: Boolean) {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(android.view.accessibility.AccessibilityManager::class.java) }
    var enabled by remember { mutableStateOf(manager?.isEnabled == true) }
    DisposableEffect(manager) {
        val listener = android.view.accessibility.AccessibilityManager.AccessibilityStateChangeListener { enabled = it }
        manager?.addAccessibilityStateChangeListener(listener)
        onDispose { manager?.removeAccessibilityStateChangeListener(listener) }
    }
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, exploring) {
        ask = false
        kotlinx.coroutines.delay(1_500) // o Android avisa "ligada" um pouco antes de "explorando por toque"
        ask = com.santiovox.quilproduction.window.ScreenReaderState.process.pageIsMute(enabled, exploring) &&
            com.santiovox.quilproduction.window.ScreenReaderState.askToReopen
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Reabrir para o leitor de tela") },
        text = { Text("O leitor de tela foi ligado depois que o Quil abriu, e ainda não consegue ler este app. Reabrir resolve. O que estiver rodando no Quil para, e o que não foi salvo no app se perde.") },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { com.santiovox.quilproduction.RestartActivity.restart(context, appId) }) { Text("Reabrir agora") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { ask = false }, modifier = Modifier.firstFocus(Unit)) { Text("Agora não") } },
    )
}

/**
 * Botão discreto "Sair da tela cheia": quatro cantos virados para dentro, no mesmo desenho do ícone do sistema. Toque longo abre as opções
 * do próprio ícone (sumir sozinho, esconder neste app ou em todos).
 */
@Composable
private fun ImmersiveExit(modifier: Modifier, mode: com.santiovox.quilproduction.window.WindowPolicy.ExitIcon, onHide: (com.santiovox.quilproduction.window.WindowPolicy.ExitIcon, Boolean) -> Unit, onCentral: () -> Unit, onClick: () -> Unit) {
    val label = "Sair da tela cheia"
    var menu by remember { mutableStateOf(false) }
    Box(
        modifier
            .padding(6.dp)
            .size(48.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(Color(0x66000000))
            .combinedClickable(
                onClickLabel = label, role = androidx.compose.ui.semantics.Role.Button,
                onLongClickLabel = "Opções deste ícone", onLongClick = { menu = true }, onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.DropdownMenu(menu, { menu = false }, Modifier.guideKey()) {
            @Composable
            fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) = androidx.compose.material3.DropdownMenuItem({ Text(text) }, { menu = false; action() }, leadingIcon = { androidx.compose.material3.Icon(icon, null) })
            val fade = com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.FADE
            val hide = com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.HIDE
            item("Abrir a Central do Quil", QIcons.LayoutDashboard, onCentral)
            item("Sair da tela cheia", QIcons.Minimize, onClick)
            if (mode == fade) item("Manter o ícone à vista neste app", QIcons.Eye) { onHide(com.santiovox.quilproduction.window.WindowPolicy.ExitIcon.SHOW, false) }
            else item("Fazer o ícone sumir sozinho neste app", QIcons.Timer) { onHide(fade, false) }
            item("Esconder o ícone neste app", QIcons.EyeOff) { onHide(hide, false) }
            item("Esconder o ícone em todos os apps", QIcons.EyeOff) { onHide(hide, true) }
        }
        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
            val s = size.width
            val k = s * 0.34f
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = s * 0.1f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            val c = Color(0xE6FFFFFF)
            fun corner(x: Float, y: Float, dx: Float, dy: Float) {
                val p = androidx.compose.ui.graphics.Path().apply { moveTo(x + dx * k, y); lineTo(x + dx * k, y + dy * k); lineTo(x, y + dy * k) }
                drawPath(p, c, style = stroke)
            }
            // cada canto é um "L" cujo vértice aponta para dentro: o desenho de "sair da tela cheia"
            corner(0f, 0f, 1f, 1f)
            corner(s, 0f, -1f, 1f)
            corner(0f, s, 1f, -1f)
            corner(s, s, -1f, -1f)
        }
    }
}
