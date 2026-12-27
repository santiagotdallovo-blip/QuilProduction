package com.santiovox.quilproduction

import com.santiovox.quilproduction.NexusTestKit.contract
import com.santiovox.quilproduction.NexusTestKit.provider
import com.santiovox.quilproduction.NexusTestKit.ref
import com.santiovox.quilproduction.NexusTestKit.snapshot
import com.santiovox.quilproduction.nexus.Choice
import com.santiovox.quilproduction.nexus.CatalogSnapshot
import com.santiovox.quilproduction.nexus.GrantReader
import com.santiovox.quilproduction.nexus.InvokeRequest
import com.santiovox.quilproduction.nexus.NexusBudget
import com.santiovox.quilproduction.nexus.NexusCore
import com.santiovox.quilproduction.nexus.NexusException
import com.santiovox.quilproduction.nexus.NexusState
import com.santiovox.quilproduction.nexus.NexusStore
import com.santiovox.quilproduction.nexus.SelectRequest
import com.santiovox.quilproduction.nexus.ToolStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class NexusCoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ocr = contract()
    private val consumer = ref("consumidor", "Leitor de notas")
    private var snap: CatalogSnapshot = snapshot(provider("provA", ocr, "OCR Rápido"), provider("provB", ocr, "OCR Preciso"))
    private val store by lazy { NexusStore(tmp.newFolder("nexus")) }
    private var runner = FakeRunner { _, _, _ -> JSONObject().put("text", "olá") }
    private var budget = NexusBudget()
    // o runner é trocado dentro de alguns testes depois de o core existir: o core fala com o que estiver em `runner` na hora
    private val core by lazy {
        NexusCore({ snap }, store, object : com.santiovox.quilproduction.nexus.ToolRunner {
            override suspend fun run(call: com.santiovox.quilproduction.nexus.RunningCall, tool: com.santiovox.quilproduction.nexus.ToolEntry, input: JSONObject) = runner.run(call, tool, input)
        }, budget)
    }

    private fun select(toolId: String = "imagem.ocr", provider: String? = null, chain: List<String> = emptyList(), caller: String = "consumidor", session: Any? = null, offline: Boolean = false, sealed: Boolean = false) =
        SelectRequest(ref(caller, "Leitor de notas"), chain, offline, sealed, toolId, provider, session)

    private fun invoke(sel: SelectRequest = select(), input: String = """{"imageHandle":"h"}""", grants: Map<String, GrantReader> = emptyMap(), timeoutMs: Long? = null, id: String? = null) =
        InvokeRequest(sel, JSONObject(input), grants, timeoutMs, id) { _, _ -> }

    private fun code(block: () -> Unit): String = try { block(); "ok" } catch (e: NexusException) { e.code }

    // ---------------------------------------------------------------- escolha explícita

    @Test
    fun twoProvidersAreNeverPickedAutomatically() = runBlocking {
        val chooser = FakeChooser { null } // o usuário fecha o diálogo
        val c = code { runBlocking { core.invoke(invoke(), chooser) } }
        assertEquals("not_chosen", c)
        assertEquals(0, runner.runs.get())
        val ask = chooser.asked.single()
        assertEquals("multiple", ask.reason)
        assertEquals(listOf("provA", "provB"), ask.candidates.map { it.app.id })
    }

    @Test
    fun theChosenProviderRunsAndTheChoiceIsRememberedWithoutAskingAgain() = runBlocking {
        val chooser = FakeChooser { Choice("provB", remember = true, acceptNetwork = false) }
        val r = core.invoke(invoke(), chooser)
        assertEquals("provB", r.provider.id)
        assertEquals("olá", (r.output as JSONObject).getString("text"))
        // segunda chamada: usa a escolha guardada (mesmo com dois provedores) e não pergunta
        val r2 = core.invoke(invoke(), chooser)
        assertEquals("provB", r2.provider.id)
        assertEquals(1, chooser.asked.size)
        assertEquals("persistent", r2.binding)
        assertEquals("provB", store.state().binding("consumidor", "imagem.ocr")!!.provider)
    }

    @Test
    fun aSingleProviderStillNeedsTheUsersFirstConsent() = runBlocking {
        snap = snapshot(provider("provA", ocr, "OCR Rápido"))
        val chooser = FakeChooser()
        core.invoke(invoke(), chooser)
        assertEquals("first_use", chooser.asked.single().reason)
    }

    @Test
    fun anAnswerOutsideTheCandidatesIsRefused() = runBlocking {
        val chooser = FakeChooser { Choice("intruso", true, false) }
        assertEquals("provider_not_found", code { runBlocking { core.invoke(invoke(), chooser) } })
        assertEquals(0, runner.runs.get())
    }

    @Test
    fun onceChoiceLastsOnlyForThatPage() = runBlocking {
        val chooser = FakeChooser { Choice("provA", remember = false, acceptNetwork = false) }
        val page1 = Any()
        val page2 = Any()
        assertEquals("session", core.invoke(invoke(select(session = page1)), chooser).binding)
        core.invoke(invoke(select(session = page1)), chooser)
        assertEquals(1, chooser.asked.size)
        assertNull(store.state().binding("consumidor", "imagem.ocr"))
        core.invoke(invoke(select(session = page2)), chooser)
        assertEquals(2, chooser.asked.size)
    }

    @Test
    fun boundProviderGoneAsksAgainInsteadOfSwitchingSilently() = runBlocking {
        val chooser = FakeChooser { Choice("provB", true, false) }
        core.invoke(invoke(select(provider = "provB")), chooser)
        store.update { it.setBinding(com.santiovox.quilproduction.nexus.Binding("consumidor", "Leitor", "imagem.ocr", "provA", "OCR Rápido", ocr.hash, "1.0.0", false, 1)) }
        snap = snapshot(provider("provB", ocr, "OCR Preciso")) // o vencedor foi desinstalado
        val ask2 = FakeChooser { Choice("provB", true, false) }
        core.invoke(invoke(), ask2)
        assertEquals("provider_gone", ask2.asked.single().reason)
        assertEquals("provB", store.state().binding("consumidor", "imagem.ocr")!!.provider)
    }

    @Test
    fun aChangedContractInvalidatesTheOldChoice() = runBlocking {
        val chooser = FakeChooser { Choice("provA", true, false) }
        core.invoke(invoke(), chooser)
        val changed = contract(json = com.santiovox.quilproduction.NexusTestKit.toolJson(effects = "\"read_granted_image\",\"send_email\""))
        snap = snapshot(provider("provA", changed, "OCR Rápido"), provider("provB", ocr, "OCR Preciso"))
        val again = FakeChooser { Choice("provB", true, false) }
        core.invoke(invoke(), again)
        assertEquals("contract_changed", again.asked.single().reason)
    }

    @Test
    fun aMinorUpdateKeepsTheChoiceAndTheHistory() = runBlocking {
        val chooser = FakeChooser { Choice("provA", true, false) }
        core.invoke(invoke(), chooser)
        val v13 = contract("version" to "1.3.0", "timeoutMs" to 9000)
        snap = snapshot(provider("provA", v13, "OCR Rápido", appVersion = "1.3.0"), provider("provB", ocr, "OCR Preciso"))
        val r = core.invoke(invoke(), chooser)
        assertEquals("provA", r.provider.id)
        assertEquals(1, chooser.asked.size)
        val versions = store.history("consumidor").map { it.version }
        assertEquals(listOf("1.3.0", "1.0.0"), versions) // o histórico do provedor atualizado continua, com a versão de cada chamada
    }

    @Test
    fun theCallerIsNeverItsOwnProvider() = runBlocking {
        snap = snapshot(provider("consumidor", ocr, "Leitor de notas"))
        assertEquals("no_provider", code { runBlocking { core.invoke(invoke(), FakeChooser()) } })
    }

    @Test
    fun unavailableProvidersExplainWhy() = runBlocking {
        snap = snapshot(provider("provA", ocr, "OCR Rápido", ToolStatus.BLOCKED, "falta network.internet"))
        val e = try { core.invoke(invoke(), FakeChooser()); null } catch (e: NexusException) { e }
        assertEquals("provider_unavailable", e!!.code)
        assertTrue(e.message!!.contains("falta network.internet"))
    }

    // ---------------------------------------------------------------- contrato

    @Test
    fun badInputNeverReachesTheProvider() = runBlocking {
        val e = code { runBlocking { core.invoke(invoke(input = """{"imageHandle":3}"""), FakeChooser()) } }
        assertEquals("bad_input", e)
        assertEquals(0, runner.runs.get())
    }

    @Test
    fun outputOutsideTheContractIsNotDelivered() = runBlocking {
        runner = FakeRunner { _, _, _ -> JSONObject().put("texto", "errado") }
        assertEquals("bad_output", code { runBlocking { core.invoke(invoke(), FakeChooser()) } })
        assertEquals(1, runner.runs.get())
        assertEquals("bad_output", store.history().first().code)
    }

    @Test
    fun aFailingToolIsNeverRetriedOrSwappedForAnotherProvider() = runBlocking {
        runner = FakeRunner { _, _, _ -> throw NexusException("tool_failed", "quebrou") }
        assertEquals("tool_failed", code { runBlocking { core.invoke(invoke(), FakeChooser { Choice("provA", true, false) }) } })
        assertEquals(1, runner.runs.get())
    }

    @Test
    fun grantsBecomeTemporaryHandlesThatDieWithTheCall() = runBlocking {
        val closed = AtomicBoolean()
        val reader = object : GrantReader {
            override val name = "foto.png"
            override val size = 4L
            override val mime = "image/png"
            override fun read(offset: Long, length: Int) = byteArrayOf(1, 2, 3, 4)
            override fun materialize(dir: File) = File(dir, "x")
            override fun close() { closed.set(true) }
        }
        var handle = ""
        var resolvedInside: GrantReader? = null
        runner = FakeRunner { call, _, input ->
            handle = input.getString("imageHandle")
            resolvedInside = call.grants.resolve(call.id, handle)
            assertNull(call.grants.resolve("outra-chamada", handle))
            JSONObject().put("text", "ok")
        }
        val r = core.invoke(invoke(grants = mapOf("imageHandle" to reader), input = "{}"), FakeChooser { Choice("provA", true, false) })
        assertTrue(handle.startsWith("nxh_"))
        assertNotNull(resolvedInside)
        assertTrue("o arquivo emprestado é fechado no fim da chamada", closed.get())
        assertEquals("ok", (r.output as JSONObject).getString("text"))
    }

    @Test
    fun aGrantNeedsAStringFieldInTheSchema() = runBlocking {
        val reader = object : GrantReader {
            override val name = "f"; override val size = 1L; override val mime = "x"
            override fun read(offset: Long, length: Int) = ByteArray(0)
            override fun materialize(dir: File) = File(dir, "x")
            override fun close() {}
        }
        assertEquals("grant_invalid", code { runBlocking { core.invoke(invoke(grants = mapOf("naoExiste" to reader)), FakeChooser { Choice("provA", true, false) }) } })
    }

    // ---------------------------------------------------------------- rede

    @Test
    fun aNetworkToolIsBlockedForAStrictOfflineCallerAndNeedsConsentForAnOfflineOne() = runBlocking {
        val net = contract(json = NexusTestKit.toolJson(network = true, extra = ""","locality":"internet","cost":{"kind":"network"}"""))
        snap = snapshot(provider("provA", net, "OCR Nuvem"))
        val chooser = FakeChooser { Choice("provA", true, acceptNetwork = true) }
        assertEquals("network_blocked", code { runBlocking { core.invoke(invoke(select(sealed = true, offline = true)), chooser) } })
        val noAccept = FakeChooser { Choice("provA", true, acceptNetwork = false) }
        assertEquals("network_blocked", code { runBlocking { core.invoke(invoke(select(offline = true)), noAccept) } })
        assertEquals(0, runner.runs.get())
        // com o aceite explícito (e o chamador não sendo estrito), passa; a escolha guarda o aceite
        val ok = core.invoke(invoke(select(offline = true)), chooser)
        assertEquals("provA", ok.provider.id)
        assertTrue(store.state().binding("consumidor", "imagem.ocr")!!.networkAccepted)
    }

    @Test
    fun aToolThatCallsItsOwnProviderIsACycleAtTheFirstLap() = runBlocking {
        snap = snapshot(provider("provA", ocr, "OCR Rápido"))
        // consumidor -> provA (a ferramenta de provA chama "imagem.ocr" de novo): quem chama, provA, já está na corrente
        val e = try { core.invoke(invoke(select(chain = listOf("consumidor"), caller = "provA")), FakeChooser { Choice("provA", true, false) }); null } catch (x: NexusException) { x }
        assertEquals("cycle", e?.code)
        assertTrue(e?.message, e!!.message!!.contains("OCR Rápido"))
        assertEquals(0, runner.runs.get())
        // no primeiro nível (chain vazia) um app não usa as próprias ferramentas pelo Nexus: sem provedor, com o motivo dito
        val own = try { core.invoke(invoke(select(caller = "provA")), FakeChooser { Choice("provA", true, false) }); null } catch (x: NexusException) { x }
        assertEquals("no_provider", own?.code)
        assertTrue(own?.message, own!!.message!!.contains("próprias ferramentas"))
        assertEquals(0, runner.runs.get())
    }

    @Test
    fun aStrictOfflineCallerNeverUsesAStoredOrSessionNetworkChoiceAndIsOnlyOfferedLocalTools() = runBlocking {
        val net = contract(json = NexusTestKit.toolJson(network = true, extra = ""","locality":"internet","cost":{"kind":"network"}"""))
        snap = snapshot(provider("provA", net, "OCR Nuvem"))
        // o app aceitou a rede quando ainda podia; depois passou para o modo estrito
        core.invoke(invoke(select(offline = true)), FakeChooser { Choice("provA", true, acceptNetwork = true) })
        assertEquals(1, runner.runs.get())
        assertEquals("network_blocked", code { runBlocking { core.invoke(invoke(select(sealed = true, offline = true)), FakeChooser { error("não pode nem perguntar") }) } })
        assertEquals("a escolha guardada não pode furar o modo estrito", 1, runner.runs.get())
        // com um provedor local ao lado, só o local é oferecido (e a escolha antiga da rede não vira "provedor que saiu")
        val local = contract()
        snap = snapshot(provider("provA", net, "OCR Nuvem"), provider("provB", local, "OCR Local"))
        var offered: List<String> = emptyList()
        var why = ""
        val r = core.invoke(invoke(select(sealed = true, offline = true)), FakeChooser { req -> offered = req.candidates.map { it.app.id }; why = req.reason; Choice("provB", false, false) })
        assertEquals(listOf("provB"), offered)
        assertEquals("first_use", why)
        assertEquals("provB", r.provider.id)
    }

    // ---------------------------------------------------------------- prazo, cancelamento e revogação

    @Test
    fun theDeadlineKillsTheToolAndReportsATimeout() = runBlocking {
        val killed = AtomicBoolean()
        runner = FakeRunner { _, _, _ -> try { delay(10_000); JSONObject() } catch (e: CancellationException) { killed.set(true); throw e } }
        val t0 = System.currentTimeMillis()
        assertEquals("timeout", code { runBlocking { core.invoke(invoke(timeoutMs = 300), FakeChooser { Choice("provA", true, false) }) } })
        assertTrue(System.currentTimeMillis() - t0 < 5_000)
        assertTrue(killed.get())
        assertEquals(0, core.activeCount())
    }

    @Test
    fun theCallersDeadlineCanOnlyShortenTheContractsDeadline() = runBlocking {
        runner = FakeRunner { call, _, _ -> JSONObject().put("text", call.timeoutMs.toString()) }
        val a = core.invoke(invoke(timeoutMs = 999_999), FakeChooser { Choice("provA", true, false) })
        assertEquals("5000", (a.output as JSONObject).getString("text"))
        val b = core.invoke(invoke(timeoutMs = 700), FakeChooser { Choice("provA", true, false) })
        assertEquals("700", (b.output as JSONObject).getString("text"))
    }

    private fun slowRunner(started: CompletableDeferred<Unit>, cancelled: AtomicBoolean, swallow: Boolean = false) = FakeRunner { _, _, _ ->
        started.complete(Unit)
        try {
            delay(10_000)
        } catch (e: CancellationException) {
            cancelled.set(true)
            if (!swallow) throw e
        }
        JSONObject().put("text", "resultado tardio")
    }

    private fun midCall(mutate: () -> Unit, swallow: Boolean = false): Pair<NexusException, AtomicBoolean> = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean()
        runner = slowRunner(started, cancelled, swallow)
        val job = async(Dispatchers.Default) { runCatching { core.invoke(invoke(), FakeChooser { Choice("provA", true, false) }) } }
        started.await()
        mutate()
        val r = job.await()
        val e = r.exceptionOrNull() ?: fail("a chamada devia ter falhado, devolveu ${r.getOrNull()?.output}")
        assertTrue("erro inesperado: $e", e is NexusException)
        e as NexusException to cancelled
    }

    @Test
    fun removingTheProviderMidCallInterruptsItAndDropsTheLateResult() {
        val (e, cancelled) = midCall({
            snap = snapshot(provider("provB", ocr, "OCR Preciso"))
            assertEquals(1, core.enforce(snap, store.state()) { true })
        })
        assertEquals("provider_gone", e.code)
        assertTrue("o processo da ferramenta foi encerrado", cancelled.get())
        assertEquals(0, core.activeCount())
        assertEquals("provider_gone", store.history().first().code)
    }

    @Test
    fun aToolThatIgnoresCancellationStillCannotDeliverALateResult() {
        val (e, _) = midCall({
            snap = snapshot(provider("provA", ocr, "OCR Rápido", ToolStatus.DISABLED, "o usuário desligou"), provider("provB", ocr, "OCR Preciso"))
            core.enforce(snap, store.state()) { true }
        }, swallow = true)
        assertEquals("revoked", e.code)
        assertTrue(e.message!!.contains("desligada"))
    }

    @Test
    fun revokingTheProvidersPermissionMidCallInterrupts() {
        val (e, _) = midCall({
            snap = snapshot(provider("provA", ocr, "OCR Rápido", ToolStatus.BLOCKED, "falta storage.files"))
            core.enforce(snap, store.state()) { true }
        })
        assertEquals("revoked", e.code)
        assertTrue(e.message!!.contains("perdeu uma permissão"))
    }

    @Test
    fun revokingTheCallersNexusPermissionMidCallInterrupts() {
        val (e, _) = midCall({ core.enforce(snap, store.state()) { false } })
        assertEquals("revoked", e.code)
        assertTrue(e.message!!.contains("nexus"))
    }

    @Test
    fun aRevocationBetweenTheLastCheckAndTheStartStillStopsTheCall() {
        // a permissão cai quando o núcleo relê o catálogo depois da escolha: a chamada ainda não está na lista que a revogação percorre
        lateinit var late: NexusCore
        var chosen = false
        late = NexusCore({ if (chosen) late.enforce(snap, store.state()) { false }; snap }, store, runner, budget)
        assertEquals("revoked", code { runBlocking { late.invoke(invoke(), FakeChooser { chosen = true; Choice("provA", true, false) }) } })
        assertEquals("a ferramenta nem começou", 0, runner.runs.get())
        assertEquals(0, late.activeCount())
    }

    @Test
    fun undoingTheUsersChoiceMidCallInterrupts() {
        val (e, _) = midCall({
            store.update { it.removeBinding("consumidor", "imagem.ocr") }
            core.enforce(snap, store.state()) { true }
        })
        assertEquals("revoked", e.code)
        assertTrue(e.message!!.contains("desfez a escolha"))
    }

    @Test
    fun theCallerCanCancelItsOwnCallButNobodyElses() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean()
        runner = slowRunner(started, cancelled)
        val job = async(Dispatchers.Default) { runCatching { core.invoke(invoke(id = "chamada-1"), FakeChooser { Choice("provA", true, false) }) } }
        started.await()
        assertFalse("outro app não cancela a chamada", core.cancel("chamada-1", "intruso"))
        assertTrue(core.cancel("chamada-1", "consumidor"))
        val e = job.await().exceptionOrNull() as NexusException
        assertEquals("cancelled", e.code)
        assertTrue(cancelled.get())
    }

    @Test
    fun cancellingTheCallersCoroutineStopsTheTool() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean()
        runner = slowRunner(started, cancelled)
        val job = async(Dispatchers.Default) { core.invoke(invoke(), FakeChooser { Choice("provA", true, false) }) }
        started.await()
        job.cancel() // o QuilBridge cancela a chamada quando a permissão usada é revogada
        try { job.await(); fail() } catch (e: CancellationException) { /* esperado: o QuilBridge é quem responde */ }
        delay(100)
        assertTrue(cancelled.get())
        assertEquals(0, core.activeCount())
    }

    // ---------------------------------------------------------------- ciclos, profundidade, orçamento

    @Test
    fun aCallingBWhichCallsAEndsWithAClearCycleError() = runBlocking {
        val toolA = contract("id" to "texto.resumo")
        snap = snapshot(provider("appA", toolA, "App A"), provider("appB", ocr, "App B"))
        // A chama imagem.ocr de B; a ferramenta de B (rodando no lugar de B) chama texto.resumo de A, que já está na corrente
        runner = FakeRunner { call, tool, _ ->
            if (tool.contract.id == "imagem.ocr") {
                val nested = InvokeRequest(
                    SelectRequest(call.provider, call.chain, false, false, "texto.resumo", null, null),
                    JSONObject().put("imageHandle", "h"), emptyMap(), null, null,
                ) { _, _ -> }
                core.invoke(nested, FakeChooser { Choice("appA", true, false) })
            }
            JSONObject().put("text", "nunca")
        }
        val e = try { core.invoke(InvokeRequest(SelectRequest(ref("appA", "App A"), emptyList(), false, false, "imagem.ocr", "appB", null), JSONObject().put("imageHandle", "h"), emptyMap(), null, null) { _, _ -> }, FakeChooser { Choice("appB", true, false) }); null } catch (e: NexusException) { e }
        assertEquals("cycle", e!!.code)
        assertTrue(e.message!!, e.message!!.contains("App A → App B → App A"))
        assertEquals("o laço não executou uma segunda ferramenta", 1, runner.runs.get())
    }

    @Test
    fun theChainDepthIsLimited() = runBlocking {
        val e = code { runBlocking { core.invoke(invoke(select(chain = listOf("x", "y"))), FakeChooser { Choice("provA", true, false) }) } }
        assertEquals("depth_exceeded", e)
    }

    @Test
    fun theBudgetLimitsConcurrentCallsAndCallsPerMinute() = runBlocking {
        budget = NexusBudget(maxPerConsumer = 1, maxPerMinute = 3)
        val started = CompletableDeferred<Unit>()
        runner = slowRunner(started, AtomicBoolean())
        val first = async(Dispatchers.Default) { runCatching { core.invoke(invoke(timeoutMs = 400), FakeChooser { Choice("provA", true, false) }) } }
        started.await()
        assertEquals("busy", code { runBlocking { core.invoke(invoke(), FakeChooser { Choice("provA", true, false) }) } })
        first.await()
        runner = FakeRunner { _, _, _ -> JSONObject().put("text", "x") }
        core.invoke(invoke(), FakeChooser { Choice("provA", true, false) })
        assertEquals("rate_limited", code { runBlocking { core.invoke(invoke(), FakeChooser { Choice("provA", true, false) }) } })
    }

    @Test
    fun enforceLeavesAuthorizedCallsAlone() {
        val started = CompletableDeferred<Unit>()
        runner = slowRunner(started, AtomicBoolean())
        runBlocking {
            val job = async(Dispatchers.Default) { runCatching { core.invoke(invoke(timeoutMs = 500), FakeChooser { Choice("provA", true, false) }) } }
            started.await()
            assertEquals(0, core.enforce(snap, store.state()) { true })
            assertEquals("timeout", (job.await().exceptionOrNull() as NexusException).code)
        }
    }

    @Test
    fun stateIsEmptyBeforeAnyChoice() {
        assertEquals(0, NexusState.EMPTY.bindings.size)
        assertNull(store.state().binding("a", "b"))
    }
}
