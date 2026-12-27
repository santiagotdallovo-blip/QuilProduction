package com.santiovox.quilproduction.runtime

import android.app.Application
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File

/**
 * V5 §54 — isolamento real de rede para páginas sem permissão de rede.
 *
 * No WebView, WebRTC, WebSocket e a resolução de nomes saem pela pilha de rede do Chromium DENTRO do processo que
 * hospeda o WebView (medido nas versões 4.2 e 4.3: CSP, remover construtores, setBlockNetworkLoads e proxy falharam).
 * A barreira que o kernel garante é por processo: o processo `:selado` instala, antes de qualquer outra coisa, um
 * filtro seccomp com TSYNC (todas as threads, sem volta) que recusa `socket(AF_INET/AF_INET6/AF_PACKET)` e
 * `connect()`. Nada nesse processo consegue abrir conexão de rede nem pedir DNS ao netd, venha do JavaScript, do
 * Chromium ou de código nativo; e os filhos herdam o filtro.
 *
 * Limites (escritos, não escondidos): x86 de 32 bits recusa por `socketcall` também sockets locais; um log do sistema
 * que precise reconectar ao logd se perde; o processo selado não pode usar nenhum recurso que dependa de rede.
 */
object NetSeal {
    const val PROCESS_SUFFIX = ":selado"
    const val FLAGS = NativeSpawn.NO_INET or NativeSpawn.NO_CONNECT or NativeSpawn.HARDEN

    @Volatile
    var sealed = false
        private set

    /** 0 = selado; negativo = -errno do kernel; 1 = não é o processo selado. */
    @Volatile
    var result = 1
        private set

    fun processName(app: Application): String =
        if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else runCatching { File("/proc/${Process.myPid()}/cmdline").readText().trimEnd('\u0000').substringBefore('\u0000') }.getOrDefault(app.packageName)

    /** Processo isolado (GPU, voz, modelos, arquivos): sem acesso aos dados do Quil. Até o Android 9 ele tem o MESMO nome do processo principal, então o nome não basta. */
    val isolated: Boolean get() = if (Build.VERSION.SDK_INT >= 28) Process.isIsolated() else Process.myUid() % 100_000 in 99_000..99_999

    fun mainProcess(app: Application) = !isolated && ':' !in processName(app)

    fun isSealedProcess(app: Application) = processName(app).endsWith(PROCESS_SUFFIX)

    /** Marca deixada quando o kernel recusou o filtro neste aparelho (o modo estrito deixa de ser oferecido). */
    private fun failureFlag(c: android.content.Context) = File(c.filesDir, "netseal-recusado")

    /**
     * O modo estrito existe neste aparelho? Em x86 de 32 bits o filtro não distingue o tipo de socket (socketcall) e
     * cortaria também os locais de que o WebView precisa; e se o kernel já recusou o filtro uma vez, não há garantia.
     */
    fun supported(c: android.content.Context? = null): Boolean =
        Build.SUPPORTED_ABIS.firstOrNull() != "x86" && (c == null || !failureFlag(c).exists())

    /**
     * Chamado no início de [com.santiovox.quilproduction.QuilApp.onCreate]. No processo selado: separa a pasta de dados
     * do WebView (obrigatório com WebView em mais de um processo) e sela. Se o kernel recusar, o processo é encerrado:
     * um app sem rede nunca roda achando que está isolado sem estar.
     */
    fun onProcessStart(app: Application) {
        if (!isSealedProcess(app)) return
        if (Build.VERSION.SDK_INT >= 28) runCatching { android.webkit.WebView.setDataDirectorySuffix("selado") }
        // conecta o log do sistema antes do filtro (o liblog mantém o socket aberto depois)
        Log.i("QuilNetSeal", "selando o processo ${Process.myPid()}")
        result = NativeSpawn.sealProcess(FLAGS)
        sealed = result == 0
        if (!sealed) {
            Log.e("QuilNetSeal", "o kernel recusou o filtro: $result")
            runCatching { failureFlag(app).writeText(result.toString()) }
            Process.killProcess(Process.myPid())
        }
    }
}
