package com.santiovox.quilproduction

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.santiovox.quilproduction.importer.ImportState
import com.santiovox.quilproduction.importer.ImportViewModel
import com.santiovox.quilproduction.ui.Area
import com.santiovox.quilproduction.ui.CreateScreen
import com.santiovox.quilproduction.ui.DetailsScreen
import com.santiovox.quilproduction.ui.GameScreen
import com.santiovox.quilproduction.ui.GamesScreen
import com.santiovox.quilproduction.ui.HomeScreen
import com.santiovox.quilproduction.ui.ImportScreen
import com.santiovox.quilproduction.ui.QuilTheme
import com.santiovox.quilproduction.ui.SettingsScreen
import com.santiovox.quilproduction.ui.Shell
import com.santiovox.quilproduction.ui.SteamScreen
import com.santiovox.quilproduction.ui.ToolsScreen

class MainActivity : ComponentActivity() {
    private val importVm: ImportViewModel by viewModels()

    /** Algo veio do menu Compartilhar e há apps do Quil que aceitam: a pergunta fica por cima da lista. */
    private var sharing by mutableStateOf<Pair<com.santiovox.quilproduction.ui.Incoming, List<com.santiovox.quilproduction.data.AppEntity>>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.santiovox.quilproduction.ui.Look.splash(this)
        container.apps // começa a ler agora, enquanto a primeira tela se monta
        enableEdgeToEdge(SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT), SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)) // a cor dos ícones segue o tema do Quil (QuilTheme)
        // Só na primeira criação: ao girar a tela ou recriar o processo o Intent original não pode reimportar. Reabrir
        // pelos "recentes" repete o Intent antigo, e o acesso ao arquivo dele já expirou.
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) handleIncoming(intent)
        if (intent.action == ACTION_ORIGINAL) com.santiovox.quilproduction.runtime.Morph.restore(this)
        if (savedInstanceState == null && toShell(intent)) return
        route = if (savedInstanceState == null) intent.getStringExtra(EXTRA_ROUTE) ?: if (intent.action == Intent.ACTION_MAIN && com.santiovox.quilproduction.window.ControllerPrefs.startsInConsole(this)) "console" else null else null
        setContent {
            QuilTheme {
                QuilNav(importVm, onOpenApp = { id -> startActivity(RunnerActivity.intent(this, id)) }, route, onRouted = { route = null }, onLeave = { finish() }, onShoulder = { shoulder = it })
                com.santiovox.quilproduction.ui.MorphNotice()
                sharing?.let { (inc, apps) ->
                    com.santiovox.quilproduction.ui.ShareSheet(
                        apps, inc,
                        onPick = { a -> sharing = null; lifecycleScope.launch { com.santiovox.quilproduction.ui.deliverShare(this@MainActivity, a, inc) } },
                        onImport = { sharing = null; importIncoming(inc) }, onDismiss = { sharing = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_ORIGINAL) com.santiovox.quilproduction.runtime.Morph.restore(this)
        if (toShell(intent)) return
        handleIncoming(intent)
        route = intent.getStringExtra(EXTRA_ROUTE)
    }

    /** Tela pedida por um app que é a interface do Quil ([com.santiovox.quilproduction.runtime.Morph]). */
    private var route by mutableStateOf<String?>(null)

    /** Aberto pelo ícone do Quil com um app como interface: vai para ele. Qualquer outro caminho (arquivo, atalho, tela pedida) fica aqui. */
    private fun toShell(intent: Intent): Boolean {
        val icon = intent.action == Intent.ACTION_MAIN && (intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        if (!icon || com.santiovox.quilproduction.runtime.Morph.effective(this) == null) return false
        startActivity(com.santiovox.quilproduction.runtime.Morph.shell(this))
        finish()
        return true
    }

    companion object {
        const val EXTRA_ROUTE = "quil.rota"
        fun at(c: android.content.Context, route: String) = android.content.Intent(c, MainActivity::class.java).putExtra(EXTRA_ROUTE, route).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        const val ACTION_ORIGINAL = "com.santiovox.quilproduction.INTERFACE_ORIGINAL"
    }

    private val guide = com.santiovox.quilproduction.window.GuideGesture { HubActivity.open(this) }

    /** L1 e R1 nas cinco áreas: a anterior e a próxima. Nas outras telas eles continuam andando pelos itens. */
    private var shoulder: ((Int) -> Unit)? = null
    private fun shoulders(e: android.view.KeyEvent): Boolean {
        val step = when (e.keyCode) { android.view.KeyEvent.KEYCODE_BUTTON_L1 -> -1; android.view.KeyEvent.KEYCODE_BUTTON_R1 -> 1; else -> return false }
        val go = shoulder?.takeIf { com.santiovox.quilproduction.window.GamepadKeys.isGamepad(e.source) && hasWindowFocus() } ?: return false
        if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) go(step)
        return true
    }

    @android.annotation.SuppressLint("RestrictedApi") // Activity.dispatchKeyEvent é público; a restrição é da sobrescrita do androidx
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        guide.onKey(event) || com.santiovox.quilproduction.pad.PadTester.key?.takeIf { com.santiovox.quilproduction.window.GamepadKeys.isGamepad(event.source) }?.invoke(event) == true || shoulders(event) || com.santiovox.quilproduction.window.GamepadKeys.dispatch(this, event) { super.dispatchKeyEvent(it) }

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean =
        com.santiovox.quilproduction.pad.PadTester.motion?.takeIf { com.santiovox.quilproduction.window.GamepadKeys.isGamepad(ev.source) }?.invoke(ev) == true || super.dispatchGenericMotionEvent(ev)

    /** VIEW/SEND de um .html. Nunca instala sozinho: sempre cai na tela de aprovação. */
    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { importVm.stageUri(it) }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> lifecycleScope.launch {
                val inc = com.santiovox.quilproduction.ui.Incoming.from(this@MainActivity, intent)
                val apps = com.santiovox.quilproduction.ui.receivers(container.repository.observeAll().first(), inc)
                // alvo direto (o app aparece com nome próprio no menu Compartilhar do Android): não pergunta de novo
                val direct = intent.getStringExtra(androidx.core.content.pm.ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.let { id -> apps.firstOrNull { com.santiovox.quilproduction.runtime.Shortcuts.shortcutId(it.id) == id } }
                when {
                    direct != null -> com.santiovox.quilproduction.ui.deliverShare(this@MainActivity, direct, inc)
                    apps.isNotEmpty() -> sharing = inc to apps
                    else -> importIncoming(inc)
                }
            }
        }
    }

    private fun importIncoming(inc: com.santiovox.quilproduction.ui.Incoming) {
        when {
            inc.uris.size > 1 -> importVm.stageUris(inc.uris)
            inc.uris.size == 1 -> importVm.stageUri(inc.uris.single())
            inc.text.isNotBlank() -> importVm.stageText(inc.text) // código colado ou compartilhado: HTML, Python, .bat...
        }
    }
}

@Composable
private fun QuilNav(importVm: ImportViewModel, onOpenApp: (String) -> Unit, route: String?, onRouted: () -> Unit, onLeave: () -> Unit, onShoulder: (((Int) -> Unit)?) -> Unit) {
    val nav = rememberNavController()
    val container = androidx.compose.ui.platform.LocalContext.current.container; val repo = container.repository; val catalog = container.apps
    // null = o banco ainda não respondeu: a tela não pode dizer "Nenhum app ainda" enquanto lê
    val loaded by remember { catalog }.collectAsStateWithLifecycle()
    val apps = loaded.orEmpty()
    val importState by importVm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf(false) }
    var visiting by rememberSaveable { mutableStateOf<String?>(null) }
    var arrived by rememberSaveable { mutableStateOf(false) }

    // Chegou um arquivo (seletor, VIEW ou SEND): vai para a tela de aprovação.
    val importing = importState !is ImportState.Idle
    LaunchedEffect(importing) {
        if (importing && nav.currentDestination?.route != "import") nav.navigate("import")
    }

    val picker = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenMany()) { uris ->
        if (uris.isNotEmpty()) importVm.stageUris(uris) else if (visiting == "importar") onLeave()
    }

    // Uma interface alternativa pediu esta tela: ao voltar dela, volta-se para a interface, não para a lista original.
    val entry by nav.currentBackStackEntryAsState()
    LaunchedEffect(route) {
        val r = route ?: return@LaunchedEffect
        visiting = r.takeIf { it != "console" }; arrived = false // sair do modo console leva ao Quil, não para fora dele
        onRouted()
        when (r) { "home" -> { visiting = null; nav.popBackStack("home", false) }; "importar" -> picker.launch(arrayOf("*/*")); else -> runCatching { nav.navigate(r) { launchSingleTop = true } }.onFailure { visiting = null } }
    }
    LaunchedEffect(entry?.destination?.route) {
        val at = entry?.destination?.route ?: return@LaunchedEffect
        if (visiting == null) return@LaunchedEffect
        if (at != "home") arrived = true else if (arrived) { visiting = null; onLeave() }
    }

    val back: () -> Unit = { nav.popBackStack() }
    val go: (String) -> Unit = { nav.navigate(it) { launchSingleTop = true } }
    // As áreas não se empilham: cada uma guarda a própria posição, e Voltar em qualquer uma leva ao Início.
    val area: (Area) -> Unit = { a -> nav.navigate(a.route) { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true } }
    val at = entry?.destination?.route
    val top = Area.of(at)
    var last by rememberSaveable { mutableStateOf(Area.HOME) }
    val lit = top ?: last
    LaunchedEffect(top) { if (top != null) last = top }
    DisposableEffect(top) {
        onShoulder(if (top == null) null else { step -> Area.entries.let { l -> area(l[(l.indexOf(top) + step + l.size) % l.size]) } })
        onDispose { onShoulder(null) }
    }

    Shell(lit, bar = top != null, onGo = { a -> if (a == lit && top == null) nav.popBackStack(a.route, false) || run { area(a); true } else area(a) }, rail = at != "console") {
    NavHost(nav, startDestination = "home", enterTransition = { fadeIn(tween(160)) }, exitTransition = { fadeOut(tween(120)) }) {
        composable("home") {
            HomeScreen(
                apps = apps, loading = loaded == null,
                editing = editing,
                onToggleEditing = { editing = !editing },
                onImport = { picker.launch(arrayOf("*/*")) },
                onOpen = { onOpenApp(it.id) },
                onDetails = { nav.navigate("details/${it.id}") },
                onResize = { app -> scope.launch { repo.cycleTileSize(app.id) } },
                onGo = go,
            )
        }
        composable("jogos") { GamesScreen(onGame = { go("jogo/" + Uri.encode(it)) }, onPlay = onOpenApp, onSteam = { go("steam") }, onConsole = { go("console") }) }
        composable("jogo/{id}") { e -> GameScreen(e.arguments?.getString("id") ?: return@composable, onBack = back, onPlay = onOpenApp, onApp = { go("details/$it") }) }
        composable("steam") { SteamScreen(onBack = back, onGames = { area(Area.GAMES) }) }
        composable("criar") { CreateScreen(onGo = go, onImport = { picker.launch(arrayOf("*/*")) }, onPaste = importVm::stageText) }
        composable("painel") { ToolsScreen(onGo = go) }
        composable("ajustes") { SettingsScreen(null, onPage = { go("ajustes/$it") }, onGo = go, onBack = back) }
        composable("ajustes/{pagina}") { e -> SettingsScreen(e.arguments?.getString("pagina"), onPage = { p -> nav.navigate("ajustes/$p") { popUpTo("ajustes"); launchSingleTop = true } }, onGo = go, onBack = back) }
        composable("telas-iniciais") {
            com.santiovox.quilproduction.ui.LaunchersScreen(onBack = { nav.popBackStack() }, onApp = { nav.navigate("details/$it") })
        }
        composable("widgets") { com.santiovox.quilproduction.ui.WidgetsScreen(onBack = { nav.popBackStack() }) }
        composable("desempenho") { com.santiovox.quilproduction.ui.PerformanceScreen(onBack = back, onApp = { go("desempenho/$it") }) }
        composable("desempenho/{id}") { e -> com.santiovox.quilproduction.ui.AppPerformanceScreen(e.arguments?.getString("id") ?: return@composable, onBack = back, onOpen = onOpenApp, onGeneral = { go("desempenho") }) }
        composable("console") { com.santiovox.quilproduction.ui.ConsoleScreen(onPlay = onOpenApp, onGame = { go("jogo/" + Uri.encode(it)) }, onApp = { go("details/$it") }, onBack = back) }
        composable("controle/{id}") { e -> com.santiovox.quilproduction.ui.PadScreen(e.arguments?.getString("id") ?: return@composable, onBack = back) }
        composable("aparelho") { com.santiovox.quilproduction.ui.DeviceCheckScreen(onBack = back) }
        composable("arquivos") { com.santiovox.quilproduction.ui.FilesScreen(onBack = back, onRead = { go("leitura") }, onImport = importVm::stageUri) }
        composable("leitura") { com.santiovox.quilproduction.ui.ReadingScreen(onBack = back, onFiles = { go("arquivos") }) }
        composable("linux") { com.santiovox.quilproduction.ui.LinuxScreen(onBack = back, onApp = { go("details/$it") }, onProcesses = { go("processos") }, onSecurity = { go("ajustes/seguranca") }) }
        composable("processos") { com.santiovox.quilproduction.ui.ProcessesScreen(onBack = { nav.popBackStack() }) }
        composable("modelos") { com.santiovox.quilproduction.ui.ModelsScreen(onBack = { nav.popBackStack() }, onApp = { nav.navigate("details/$it") }) }
        composable("ferramentas") {
            com.santiovox.quilproduction.ui.NexusScreen(onBack = { nav.popBackStack() }, onApp = { nav.navigate("details/$it") })
        }
        composable("permissoes") {
            com.santiovox.quilproduction.ui.PermissionsCenterScreen(onBack = { nav.popBackStack() }, onApp = { nav.navigate("details/$it") })
        }
        composable("feedback") { com.santiovox.quilproduction.ui.FeedbackCenterScreen(null, onBack = { nav.popBackStack() }, onLimitations = { nav.navigate("limitacoes") }) }
        composable("feedback/{id}") { entry ->
            val fid = entry.arguments?.getString("id")
            com.santiovox.quilproduction.ui.FeedbackCenterScreen(fid, onBack = { nav.popBackStack() }, onLimitations = { nav.navigate(if (fid == null) "limitacoes" else "limitacoes/$fid") })
        }
        composable("limitacoes") { com.santiovox.quilproduction.ui.LimitationsScreen(null, onBack = { nav.popBackStack() }, onFeedback = { nav.navigate("feedback") }) }
        composable("limitacoes/{id}") { entry ->
            val lid = entry.arguments?.getString("id")
            com.santiovox.quilproduction.ui.LimitationsScreen(lid, onBack = { nav.popBackStack() }, onFeedback = { nav.navigate(if (lid == null) "feedback" else "feedback/$lid") })
        }
        composable("skill") { com.santiovox.quilproduction.ui.SkillScreen(onBack = { nav.popBackStack() }) }
        composable("agente") { com.santiovox.quilproduction.ui.AgentChatScreen(onBack = { nav.popBackStack() }, onConnect = { nav.navigate("ajustes/agente") }) }
        composable("ajuda") {
            com.santiovox.quilproduction.ui.WelcomeScreen(
                onBack = { nav.popBackStack() },
                onImport = { nav.popBackStack(); picker.launch(arrayOf("*/*")) },
                onSettings = { nav.navigate("ajustes") },
            )
        }
        composable("sobre") { com.santiovox.quilproduction.ui.AboutScreen(onBack = { nav.popBackStack() }) }
        composable("import") {
            ImportScreen(importVm, onClose = { nav.popBackStack("home", inclusive = false) }, onOpen = onOpenApp, onPick = { picker.launch(arrayOf("*/*")) })
        }
        composable("receber") { com.santiovox.quilproduction.ui.ReceiveScreen(onBack = { nav.popBackStack() }, onFile = { f, name -> nav.popBackStack(); importVm.stageFile(f, name) }, onUris = { nav.popBackStack(); importVm.stageUris(it) }) }
        composable("continuar/{id}") { entry -> com.santiovox.quilproduction.ui.ContinueScreen(entry.arguments?.getString("id") ?: return@composable, onBack = { nav.popBackStack() }) }
        composable("exportar/{id}") { entry -> com.santiovox.quilproduction.ui.ExportScreen(entry.arguments?.getString("id") ?: return@composable, onBack = { nav.popBackStack() }) }
        composable("details/{id}") { e -> val id = e.arguments?.getString("id") ?: return@composable; DetailsScreen(id, null, { go("details/$id/$it") }, go, back, onOpenApp) }
        composable("details/{id}/{pagina}") { e ->
            val id = e.arguments?.getString("id") ?: return@composable
            DetailsScreen(id, e.arguments?.getString("pagina"), { p -> nav.navigate("details/$id/$p") { popUpTo("details/{id}"); launchSingleTop = true } }, go, back, onOpenApp)
        }
    }
    }
}
