package com.santiovox.quilproduction

import kotlinx.coroutines.flow.stateIn
import android.app.Application
import android.content.Context
import androidx.room.Room
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.QuilDatabase
import com.santiovox.quilproduction.importer.ImportStager
import com.santiovox.quilproduction.runtime.BackgroundKeeper
import com.santiovox.quilproduction.runtime.NativeHttp
import com.santiovox.quilproduction.runtime.Notifier
import kotlinx.coroutines.launch

class QuilApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    /**
     * V5 §50: uma restauração preparada é aplicada AQUI, antes dos ContentProviders (WorkManager, Room) e do
     * Application.onCreate abrirem qualquer banco, preferência ou o WebView. Só no processo principal.
     */
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        val main = com.santiovox.quilproduction.runtime.NetSeal.mainProcess(this)
        if (main) {
            runCatching { com.santiovox.quilproduction.backup.EcosystemBackup.applyPendingRestore(base) }.onFailure { e ->
                runCatching { java.io.File(base.applicationInfo.dataDir, "restore_falhou.txt").writeText(e.toString()) }
            }
        }
    }

    override fun onCreate() {
        // V5 §54: o processo dos apps sem rede é selado pelo kernel antes de qualquer outra coisa
        com.santiovox.quilproduction.runtime.NetSeal.onProcessStart(this)
        super.onCreate()
        // processos isolados não alcançam os dados do Quil: até ler uma preferência os derruba (Android 8)
        if (com.santiovox.quilproduction.runtime.NetSeal.isolated) return
        // processos de apoio do GeckoView (página, GPU, mídia): são do Gecko, não abrem nada do Quil
        if (com.santiovox.quilproduction.gecko.GeckoEngine.childProcess(com.santiovox.quilproduction.runtime.NetSeal.processName(this))) return
        // o processo do reinício só abre a próxima tela: não toca em banco nem preferência enquanto a restauração troca os arquivos
        if (com.santiovox.quilproduction.runtime.NetSeal.processName(this).endsWith(RestartActivity.PROCESS_SUFFIX)) return
        // falhas que derrubam o processo vão para a central Feedback e Erros na próxima abertura
        com.santiovox.quilproduction.runtime.Diagnostics.installCrashHandler(this)
        com.santiovox.quilproduction.window.ControllerPrefs.follow(this)
        if (com.santiovox.quilproduction.runtime.NetSeal.sealed) com.santiovox.quilproduction.runtime.PageText.answerHere(this)
        if (com.santiovox.quilproduction.runtime.NetSeal.mainProcess(this) && com.santiovox.quilproduction.runtime.CentralHandle.wanted(this)) com.santiovox.quilproduction.runtime.CentralHandle.sync(this)
        // uma atualização de app interrompida (processo morto no meio da troca) é confirmada ou desfeita antes de qualquer app abrir
        val pendingSwap = java.io.File(filesDir, "apps").listFiles()?.any { java.io.File(it, AppRepository.SWAP_JOURNAL).isFile } == true
        if (pendingSwap && com.santiovox.quilproduction.runtime.NetSeal.mainProcess(this)) {
            runCatching { kotlinx.coroutines.runBlocking { container.repository.recoverInterruptedSwaps() } }.onSuccess { r ->
                if (r.isNotEmpty()) android.util.Log.w("Quil", "atualizações interrompidas tratadas: $r")
            }
        }
    }
}

/** Injeção de dependências manual: poucos objetos, todos vivem tanto quanto o processo. */
class AppContainer(app: Application) {
    // Sem fallbackToDestructiveMigration de propósito: apagar o banco deixaria arquivos órfãos
    // e perderia as permissões que o usuário aprovou. Mudou o schema? Escreva a Migration.
    private val database = Room.databaseBuilder(app, QuilDatabase::class.java, "quil.db")
        .addMigrations(*QuilDatabase.MIGRATIONS)
        // V5 §54: o processo selado também abre este banco; mudanças de um lado avisam o outro
        .enableMultiInstanceInvalidation()
        .build()
    /** Índice local e separado das limitações percebidas pelas IAs (V5 item 16). */
    val limitations = com.santiovox.quilproduction.limitations.LimitationsStore(app)
    /** Pastas e favoritos da tela inicial (V5 M-24): organização, sem tocar nos apps. */
    val library = com.santiovox.quilproduction.data.LibraryStore(database.libraryDao(), database.appDao())
    val repository = AppRepository(app, database.appDao(), limitations, library)
    /** A lista de apps, lida uma vez e mantida: o Início e a Central já nascem com ela em vez de esperar o banco. null = ainda lendo. */
    val apps: kotlinx.coroutines.flow.StateFlow<List<com.santiovox.quilproduction.data.AppEntity>?> by lazy { repository.observeAll().stateIn(appScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null) }
    val registry = AppRegistry(repository)
    val audit = com.santiovox.quilproduction.runtime.AuditLog(
        { repository.appDir(it) },
        executor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "quil-audit").apply { isDaemon = true } },
    )
    val stager = ImportStager(app, repository)
    /** Trabalho que precisa sobreviver à tela que o iniciou (ex.: gravar a prévia ao fechar um app). */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    val http = NativeHttp()
    val notifier = Notifier(app)
    val keeper = BackgroundKeeper(app)
    /** Tela cheia e zoom escolhidos pelo usuário para cada app (V5 itens 15 e 22). */
    val windowPrefs = com.santiovox.quilproduction.window.WindowPrefs(app)
    /** Apps autorizados a rodar depois de fechados (a sessão espera aqui até reabrir). Só na thread principal. */
    val retained = com.santiovox.quilproduction.runtime.RetainedSessions(app, repository, keeper, appScope)
    val debug = com.santiovox.quilproduction.runtime.DebugRecorder()
    val debugSettings = com.santiovox.quilproduction.ui.DebugSettings(app)
    /** Central Feedback e Erros (banco próprio, local). */
    val diagnostics = com.santiovox.quilproduction.runtime.Diagnostics(app)

    /**
     * Nexus (V5 F01/F02): catálogo de ferramentas dos apps e execução de uma ferramenta por outro app. Um por processo (o principal e o
     * `:selado`); só nasce quando algo o usa.
     */
    val nexus: com.santiovox.quilproduction.nexus.NexusBroker by lazy {
        com.santiovox.quilproduction.nexus.NexusBroker(
            app, repository, registry, appScope,
            servicesFor = { host -> com.santiovox.quilproduction.runtime.BridgeServices(app, host, http, notifier, keeper, repository, audit, debug, diagnostics) },
        )
    }

    /** Biblioteca de jogos, Steam, instalador, saves e compatibilidade (V5 AD-08 a AD-16). */
    val games: com.santiovox.quilproduction.games.Games by lazy { com.santiovox.quilproduction.games.Games(app, appScope) }

    init {
        // O processo selado (V5 §54) só executa apps: a manutenção é do processo principal.
        if (!com.santiovox.quilproduction.runtime.NetSeal.sealed) initMaintenance(app)
    }

    private fun initMaintenance(app: Application) {
        diagnostics.importSystemFailures()
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.santiovox.quilproduction.agent.McpHost.resume(app) } }
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { limitations.purgeExpired(); limitations.reviewForBuild(com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION) } }
        repository.onPermissionRevoked = { appId, p ->
            appScope.launch {
                com.santiovox.quilproduction.runtime.Revocation.applyOffline(app, appId, p) { audit.log(appId, "revoked", it) }
            }
        }
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.santiovox.quilproduction.runtime.Scheduler.heal(app, overdue = false) }
            kotlinx.coroutines.delay(20_000)
            runCatching { com.santiovox.quilproduction.runtime.Scheduler.heal(app, overdue = true) }
            if (com.santiovox.quilproduction.runtime.WebDataCleaner.unfinished(app).isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { com.santiovox.quilproduction.runtime.WebDataCleaner.finish(app) } }
        }
        // Termina remoções interrompidas: o que sobrou de apps que já não existem. A pergunta "existe?" vai ao banco na hora de
        // cada decisão; com uma lista tirada no começo, um app instalado enquanto a lixeira esvaziava perdia a pasta do Linux (E75).
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val exists: suspend (String) -> Boolean = { repository.get(it) != null }
            runCatching { com.santiovox.quilproduction.runtime.HomeApp.prune(app, exists) }
            runCatching { com.santiovox.quilproduction.runtime.Morph.prune(app, exists) }
            runCatching { com.santiovox.quilproduction.runtime.TermuxInternal.purge(app, exists) }
        }
    }
}

val Context.container: AppContainer
    get() = (applicationContext as QuilApp).container
