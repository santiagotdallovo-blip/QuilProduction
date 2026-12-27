package com.santiovox.quilproduction

import android.content.Intent
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AppCleanup
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Erro devolvido pelo JavaScript do app. */
class JsError(val code: String?, message: String) : AssertionError("JS: $code $message")

/**
 * Instala apps de verdade pelo mesmo caminho da importação, abre cada um na [RunnerActivity] e executa JavaScript
 * dentro do WebView dele. Nada é simulado: ponte, permissões, origem isolada e banco são os do Quil.
 */
class QuilHarness {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val container = context.container
    private val installed = ArrayList<String>()
    /** Ids instalados por fora do harness (ex.: pelo agente) também são removidos no fim. */
    fun installedIds(): MutableList<String> = installed
    private val sessions = ArrayList<Session>()
    private var counter = 0

    fun html(name: String, permissions: List<String>, version: String = "1.0.0", runtimes: List<String> = emptyList()): String {
        val manifest = JSONObject().put("id", "com.quil.teste.${name.lowercase().filter { it.isLetterOrDigit() }}")
            .put("name", name).put("version", version).put("permissions", JSONArray(permissions))
        if (runtimes.isNotEmpty()) manifest.put("runtimes", JSONArray(runtimes))
        return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>$name</title>" +
            "<script type=\"quil+json\">$manifest</script></head><body><h1>$name</h1></body></html>"
    }

    fun install(name: String, permissions: List<String> = emptyList(), granted: List<String> = permissions, runtimes: List<String> = emptyList()): AppEntity = runBlocking {
        val staged = container.stager.stageText(html(name, permissions, runtimes = runtimes))
        container.repository.install(staged.request, InstallMode.New, granted.toSet()).also { installed.add(it.id) }
    }

    /** Instala um .html pronto (ex.: os exemplos) com as permissões [granted] em Permitir. */
    fun installHtml(html: String, granted: Set<String>): AppEntity = runBlocking {
        val staged = container.stager.stageText(html)
        container.repository.install(staged.request, InstallMode.New, granted).also { installed.add(it.id) }
    }

    fun update(app: AppEntity, permissions: List<String>): AppEntity = runBlocking {
        val staged = container.stager.stageText(html(app.name, permissions, version = "2.0.0"))
        container.repository.install(staged.request, InstallMode.Update(app.id), emptySet())
    }

    fun app(id: String): AppEntity = runBlocking { container.repository.get(id)!! }

    fun set(app: AppEntity, permission: QuilPermission, state: PermState) = runBlocking {
        container.repository.setPermissionState(app.id, permission, state)
    }

    fun open(app: AppEntity): Session {
        // WebView abaixo do mínimo e sem GeckoView (Android 8 x86 sem atualização): nenhum app abre, e o Quil diz isso no Início
        val noPage = com.santiovox.quilproduction.runtime.WebViewFactory.homeNotice(context)?.takeIf { it.second }?.first
        org.junit.Assume.assumeTrue("NÃO EXECUTADO, sem página neste aparelho: $noPage", noPage == null)
        val intent = RunnerActivity.intent(context, app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = SystemClock.elapsedRealtime()
        val activity = instrumentation.startActivitySync(intent) as RunnerActivity
        var page: com.santiovox.quilproduction.runtime.PageSession? = null
        waitFor(30_000, "página do app ${app.name}") { instrumentation.runOnMainSync { page = activity.page }; page != null }
        val session = Session(activity, page!!)
        waitFor(30_000, "SDK pronto em ${app.name}") {
            session.raw("document.readyState + '|' + typeof window.Quil + '|' + location.host") in setOf("\"complete|object|${app.id}.invalid\"", "\"complete|object|${app.id}.localhost\"")
        }
        session.openMs = SystemClock.elapsedRealtime() - started
        sessions.add(session)
        return session
    }

    fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            assertTrue("Tempo esgotado esperando: $what", SystemClock.elapsedRealtime() < end)
            SystemClock.sleep(50)
        }
    }

    /** V5: o Linux nativo só roda com o modo de código confiável (Ajustes). Os testes ligam quando precisam. */
    fun trusted(on: Boolean) = com.santiovox.quilproduction.runtime.TrustedMode.setEnabledByUser(context, on)

    fun cleanUp() {
        sessions.forEach { it.close() }
        sessions.clear()
        runBlocking {
            installed.forEach {
                AppCleanup.onRemove(context, it)
                container.repository.remove(it)
            }
        }
        // como a remoção pela tela de Detalhes: os dados web (inclusive o armazenamento privado OPFS, que passa de centenas de MB
        // numa máquina virtual) saem junto; sem isto, cada app de teste deixava os seus para trás e o aparelho ficava sem espaço
        installed.forEach { id -> instrumentation.runOnMainSync { runCatching { com.santiovox.quilproduction.runtime.WebDataCleaner.clear(context, id) } } }
        installed.clear()
        trusted(false)
    }

    inner class Session(val activity: RunnerActivity, val page: com.santiovox.quilproduction.runtime.PageSession) {
        var openMs = 0L
        val web get() = page.view as WebView

        private fun eval(js: String, done: (String) -> Unit) = instrumentation.runOnMainSync {
            val g = page as? com.santiovox.quilproduction.gecko.GeckoPage
            if (g == null) web.evaluateJavascript(js, done) else kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch { done(g.eval(js)) }
        }

        /** Avalia uma expressão síncrona e devolve o texto JSON que o WebView entrega. */
        fun raw(expression: String): String {
            val latch = CountDownLatch(1)
            val result = AtomicReference("null")
            eval(expression) { result.set(it); latch.countDown() }
            assertTrue("a página não respondeu", latch.await(10, TimeUnit.SECONDS))
            return result.get()
        }

        /** Só para ler: a página que está trocando de endereço naquele instante descarta a pergunta sem responder, e aqui ela é refeita. */
        fun read(expression: String): String {
            repeat(4) {
                val latch = CountDownLatch(1); val result = AtomicReference("null")
                eval(expression) { r -> result.set(r); latch.countDown() }
                if (latch.await(3, TimeUnit.SECONDS)) return result.get()
            }
            throw AssertionError("o WebView não respondeu a 4 leituras")
        }

        /** Roda o corpo de uma função assíncrona (use `return`) e devolve o valor (JSONObject, JSONArray, texto, número...). */
        fun js(body: String, timeoutMs: Long = 60_000): Any? {
            val key = "__teste${++counter}"
            start(key, body)
            return result(key, timeoutMs)
        }

        fun obj(body: String, timeoutMs: Long = 60_000): JSONObject = js(body, timeoutMs) as JSONObject

        /** Dispara sem esperar; depois use [result]. */
        fun start(key: String, body: String) {
            raw(
                "window['$key'] = null; (async () => { $body })().then(" +
                    "v => { window['$key'] = JSON.stringify({ v: v === undefined ? null : v }); }, " +
                    "e => { window['$key'] = JSON.stringify({ e: { code: e.code || null, message: String(e.message || e) } }); }); 0",
            )
        }

        fun result(key: String, timeoutMs: Long = 60_000): Any? {
            var text = "null"
            waitFor(timeoutMs, "resultado de $key") { text = raw("window['$key']"); text != "null" }
            val reply = JSONObject(JSONTokener(text).nextValue() as String)
            reply.optJSONObject("e")?.let { throw JsError(it.optString("code").takeIf { c -> c != "null" }, it.optString("message")) }
            return reply.opt("v").takeIf { it != JSONObject.NULL }
        }

        /**
         * Roda o corpo JS (use `return`) respondendo "sim" a toda confirmação do Quil que aparecer pelo caminho (instalar
         * pacotes, ligar o Linux nativo...), como o usuário faria. Devolve o objeto retornado; [tag] entra no log do teste.
         */
        fun jsConfirming(tag: String, body: String, timeoutMs: Long = 25 * 60_000L): JSONObject {
            val key = "__teste${++counter}"
            start(key, body)
            val started = System.currentTimeMillis()
            val end = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < end) {
                if (raw("window['$key']") != "null") {
                    val r = result(key, 10_000) as JSONObject
                    android.util.Log.i("QuilTeste", "$tag: ${(System.currentTimeMillis() - started) / 1000} s — ${r.toString().take(3500)}")
                    return r
                }
                instrumentation.runOnMainSync { activity.pendingConfirm?.answer?.complete(true) }
                SystemClock.sleep(250)
            }
            throw AssertionError("tempo esgotado em $tag")
        }

        /** Espera o diálogo de confirmação do Quil e responde como o usuário. Devolve o texto mostrado. */
        fun answerConfirm(yes: Boolean, timeoutMs: Long = 30_000): String {
            var text = ""
            waitFor(timeoutMs, "diálogo de confirmação") {
                var open = false
                instrumentation.runOnMainSync { activity.pendingConfirm?.let { text = it.message; open = true } }
                open
            }
            instrumentation.runOnMainSync { activity.pendingConfirm?.answer?.complete(yes) }
            return text
        }

        private var lastToolChoice: com.santiovox.quilproduction.ui.ToolChoiceRequest? = null

        /**
         * Nexus: espera o diálogo "qual app deve atender esta ferramenta?" e devolve o pedido SEM responder (para o teste olhar).
         * Um pedido já respondido por [answerToolChoice] não conta (o Quil leva um instante para tirá-lo da tela).
         */
        fun awaitToolChoice(timeoutMs: Long = 60_000): com.santiovox.quilproduction.ui.ToolChoiceRequest {
            var req: com.santiovox.quilproduction.ui.ToolChoiceRequest? = null
            try {
                waitFor(timeoutMs, "diálogo de escolha de ferramenta do Nexus") {
                    instrumentation.runOnMainSync { req = activity.pendingToolChoice?.takeIf { it !== lastToolChoice } }
                    req != null
                }
            } catch (e: AssertionError) { throw AssertionError("${e.message}; a página diz: " + raw("JSON.stringify(Object.keys(window).filter(k => /^c\\d+$/.test(k)).map(k => k + '=' + window[k]))"), e) }
            return req!!
        }

        /** Nexus: espera o diálogo e responde como o usuário ([provider] null = cancelar). Devolve o que o Quil perguntou. */
        fun answerToolChoice(provider: String?, remember: Boolean = false, acceptNetwork: Boolean = false, timeoutMs: Long = 60_000): com.santiovox.quilproduction.nexus.ChoiceRequest {
            val r = awaitToolChoice(timeoutMs)
            lastToolChoice = r
            instrumentation.runOnMainSync { r.answer.complete(provider?.let { com.santiovox.quilproduction.nexus.Choice(it, remember, acceptNetwork) }) }
            return r.request
        }

        /** Fecha a tela e espera ela ser destruída (senão o Android reaproveita a mesma tela na próxima abertura). */
        fun close() {
            instrumentation.runOnMainSync { activity.finishAndRemoveTask() }
            waitFor(20_000, "tela fechada") { activity.isDestroyed }
            instrumentation.waitForIdleSync()
        }
    }
}

/** A árvore de telas do Android guarda uma cópia que às vezes não recebe a última mudança do Compose: os testes leem sempre a de agora. */
internal fun android.app.UiAutomation.fresh(): android.app.UiAutomation = apply { if (android.os.Build.VERSION.SDK_INT >= 34) clearCache() else serviceInfo = serviceInfo } // antes do 34, gravar a configuração é o que limpa a cópia
