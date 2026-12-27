package com.santiovox.quilproduction.gecko

import android.content.Context
import android.os.Build
import android.os.Looper
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.runtime.BridgeServices
import com.santiovox.quilproduction.runtime.NetSeal
import com.santiovox.quilproduction.runtime.PageSession
import com.santiovox.quilproduction.runtime.RunnerHost
import kotlinx.coroutines.CompletableDeferred
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import java.io.File
import com.santiovox.quilproduction.runtime.wipe

/** O motor Gecko do processo: um só, ligado na primeira página que precisar dele e mantido até o Quil fechar. */
/** Cópias dos arquivos que a pessoa escolheu para uma página, dentro do cache. */
internal const val PICKS = "gecko-escolhidos"

object GeckoEngine {
    val VERSION: String get() = org.mozilla.geckoview.BuildConfig.MOZILLA_VERSION
    private var runtime: GeckoRuntime? = null

    private val CHILD = Regex(":(media|\\w+_disable_art_image_\\w*)")
    fun childProcess(name: String) = ':' in name && CHILD.matches(name.substring(name.indexOf(':')))

    /** Por que o GeckoView não existe neste aparelho; null = existe. */
    fun unavailable(c: Context): String? = when {
        NetSeal.sealed -> "O processo sem rede só tem o WebView"
        !File(c.applicationInfo.nativeLibraryDir, "libxul.so").isFile -> "A Mozilla não publica o GeckoView para o processador deste aparelho (${Build.SUPPORTED_ABIS.firstOrNull()})"
        else -> null
    }

    fun open(context: Context, app: AppEntity, registry: AppRegistry, repo: AppRepository, host: RunnerHost, services: BridgeServices, path: String?): PageSession =
        GeckoPage(runtime(context), context, app, registry, repo, host, services, path)

    internal fun runtime(c: Context): GeckoRuntime {
        check(Looper.myLooper() == Looper.getMainLooper())
        runtime?.let { return it }
        unavailable(c)?.let { error(it) }
        val app = c.applicationContext; val port = GeckoGate.port()
        File(app.cacheDir, "$PICKS-sobra").let { old -> File(app.cacheDir, PICKS).renameTo(old); Thread { old.wipe() }.start() } // sobra de um processo que caiu; nenhuma página existe ainda
        val file = File(app.filesDir, "gecko-ajustes.yaml").apply { writeText("prefs:\n" + prefs(port).entries.joinToString("") { (k, v) -> "  $k: ${if (v is String) "\"$v\"" else v}\n" }) }
        val s = GeckoRuntimeSettings.Builder()
            .configFilePath(file.path)
            .contentBlocking(ContentBlocking.Settings.Builder().safeBrowsing(ContentBlocking.SafeBrowsing.NONE).antiTracking(ContentBlocking.AntiTracking.NONE).cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS).build())
            .automaticFontSizeAdjustment(false).fontInflation(false).fontSizeFactor(app.resources.configuration.fontScale.coerceIn(0.5f, 3f))
            .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_DARK)
            .loginAutofillEnabled(false).webManifest(false).aboutConfigEnabled(false).inputAutoZoomEnabled(false).doubleTapZoomingEnabled(true)
            .consoleOutput(BuildConfig.DEBUG).remoteDebuggingEnabled(BuildConfig.DEBUG).build()
        return GeckoRuntime.create(app, s).also { runtime = it; sign(it, port) }
    }

    /** A extensão embutida que diz ao [GeckoGate] qual app abriu cada conexão. Se ela não abrir, o portão fica mais fechado, nunca mais aberto. */
    private fun sign(r: GeckoRuntime, port: Int) {
        val talk = object : WebExtension.MessageDelegate {
            override fun onMessage(app: String, message: Any, from: WebExtension.MessageSender): GeckoResult<Any>? =
                if (from.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION) GeckoResult.fromValue("$port:${GeckoGate.key}") else null // o GeckoView só devolve texto, não objeto
        }
        r.webExtensionController.ensureBuiltIn("resource://android/assets/gecko/porta/", "porta@quil").accept({ it?.setMessageDelegate(talk, "quil") }, { e -> android.util.Log.e("Quil", "porta do GeckoView", e) })
    }

    internal fun textScale(scale: Float) { runtime?.settings?.setFontSizeFactor(scale.coerceIn(0.5f, 3f)) }

    /** Apaga o que um app guardou no Gecko. */
    fun clear(c: Context, appId: String, done: () -> Unit = {}) {
        if (!File(c.filesDir, "mozilla").isDirectory || unavailable(c) != null) return done() // nunca foi usado neste aparelho
        // Só as partes que sabem apagar por endereço, e num pedido só: ClearFlags.ALL zera também o que é comum a todos os apps (senhas de sites, aparelhos de
        // mídia), e pedidos seguidos falham enquanto o Gecko ainda carrega essa parte dele (medido). Quem confirma é o disco, não a resposta.
        val s = runtime(c).storageController
        val what = StorageController.ClearFlags.DOM_STORAGES or StorageController.ClearFlags.COOKIES or StorageController.ClearFlags.NETWORK_CACHE or StorageController.ClearFlags.PERMISSIONS or StorageController.ClearFlags.SITE_SETTINGS
        fun ask() { s.clearDataFromHost("$appId${GeckoGate.SUFFIX}", what).accept({}, { e -> android.util.Log.w("Quil", "limpeza do GeckoView", e) }) }
        val hand = android.os.Handler(Looper.getMainLooper())
        fun look(n: Int) {
            if (stored(c, appId).isEmpty()) return done()
            if (n >= 40) { android.util.Log.w("Quil", "o GeckoView não apagou tudo de $appId"); return }
            if (n % 8 == 7) ask() // a página que acabou de fechar ainda pode ter gravado
            hand.postDelayed({ look(n + 1) }, 500)
        }
        ask(); hand.postDelayed({ look(0) }, 700)
    }

    /** As pastas que o Gecko guarda para um app (banco, arquivos, localStorage). */
    internal fun stored(c: Context, appId: String): List<File> = File(c.filesDir, "mozilla").listFiles().orEmpty().flatMap { p ->
        listOf("default", "temporary", "private").flatMap { k -> File(p, "storage/$k").listFiles().orEmpty().filter { "$appId${GeckoGate.SUFFIX}" in it.name } }
    }

    /**
     * Tudo passa pelo proxy do Quil, sem caminho alternativo, e o Gecko não procura a Mozilla por conta própria (configurações remotas, atualizações,
     * proteção contra sites, medições): nada disso foi pedido pelo app nem pela pessoa.
     */
    private fun prefs(port: Int): Map<String, Any> = linkedMapOf(
        "network.proxy.type" to 1, "network.proxy.http" to "127.0.0.1", "network.proxy.http_port" to port, "network.proxy.ssl" to "127.0.0.1", "network.proxy.ssl_port" to port,
        "network.proxy.allow_hijacking_localhost" to true, "network.proxy.failover_direct" to false, "network.proxy.no_proxies_on" to "",
        "network.http.http3.enable" to false, "network.dns.disablePrefetch" to true, "network.prefetch-next" to false, "network.http.speculative-parallel-limit" to 0, "network.trr.mode" to 5,
        "network.captive-portal-service.enabled" to false, "network.connectivity-service.enabled" to false, "network.lna.enabled" to false,
        "network.http.max-persistent-connections-per-proxy" to 256, "network.http.max-connections" to 900,
        "media.peerconnection.ice.proxy_only" to true, // WebRTC também não sai por fora
        "dom.security.https_first" to false, "dom.security.https_only_mode" to false, "dom.push.connection.enabled" to false,
        "browser.sessionhistory.max_total_viewers" to 0, "fission.bfcacheInParent" to false, // uma página que volta do cache voltaria sem a ponte dela
        "services.settings.server" to "data:,#remote-settings-dummy/v1", "extensions.update.enabled" to false, "extensions.blocklist.enabled" to false, "media.gmp-manager.updateEnabled" to false,
        "toolkit.telemetry.enabled" to false, "datareporting.healthreport.uploadEnabled" to false, "browser.safebrowsing.malware.enabled" to false, "browser.safebrowsing.phishing.enabled" to false,
        "privacy.resistFingerprinting" to false, "media.autoplay.default" to 0, "media.autoplay.blocking_policy" to 0, "dom.disable_open_during_load" to true,
        "dom.suspend_inactive.enabled" to false, // um app atrás de outro continua (som, servidor, ferramenta emprestada), como no WebView
        "browser.cache.disk.capacity" to 262144, "dom.webgpu.enabled" to true, "javascript.options.shared_memory" to true,
    )
}

/** GeckoResult numa coroutine da thread principal. */
internal suspend fun <T> GeckoResult<T>.await(): T? {
    val d = CompletableDeferred<T?>()
    then<Void>({ v -> d.complete(v); null }, { e -> d.completeExceptionally(e); null })
    return d.await()
}
