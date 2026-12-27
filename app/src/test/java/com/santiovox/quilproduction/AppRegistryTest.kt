package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A foto geral pode chegar depois do aviso de um app só: a permissão retirada tem que valer já na primeira leitura. */
class AppRegistryTest {
    private fun app(id: String, granted: Set<String>) =
        AppEntity(id, "m.$id", id, "1", "", true, false, setOf("sensors"), granted, "s", 1, true, 0, 0, null)

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!ok()) { check(System.nanoTime() < end) { "tempo esgotado: $what" }; Thread.sleep(5) }
    }

    @Test
    fun aRevocationSeenByTheAppFlowIsVisibleBeforeTheGeneralSnapshotArrives() {
        val all = MutableStateFlow(listOf(app("a", setOf("sensors")), app("b", setOf("sensors"))))
        val bank = java.util.concurrent.ConcurrentHashMap<String, AppEntity>()
        val registry = AppRegistry(all) { bank[it] }
        waitFor("foto inicial") { registry.get("a") != null }
        val revoked = app("a", emptySet()); bank["a"] = revoked
        runBlocking { registry.refresh(revoked) } // a foto geral ainda é a antiga
        assertEquals(PermState.ASK, registry.get("a")!!.stateOf(QuilPermission.SENSORS))
        assertEquals("o outro app não muda", PermState.ALLOW, registry.get("b")!!.stateOf(QuilPermission.SENSORS))
        bank.remove("a"); all.value = listOf(app("b", emptySet())) // a foto geral continua mandando: app removido some, o outro atualiza
        waitFor("foto nova") { registry.get("a") == null }
        assertNull(registry.get("a"))
        assertEquals(PermState.ASK, registry.get("b")!!.stateOf(QuilPermission.SENSORS))
    }

    /** Foi o que aconteceu na TV: a lista lida antes da mudança chegou depois dela e devolvia a permissão retirada. */
    @Test
    fun aGeneralSnapshotReadBeforeTheRevocationButDeliveredAfterDoesNotGiveThePermissionBack() {
        val all = MutableStateFlow(listOf(app("a", setOf("sensors"))))
        val bank = java.util.concurrent.ConcurrentHashMap(mapOf("a" to app("a", setOf("sensors"))))
        val registry = AppRegistry(all) { bank[it] }
        val revoked = app("a", emptySet()); bank["a"] = revoked
        runBlocking { registry.refresh(revoked) }
        repeat(50) { i ->
            all.value = listOf(app("a", setOf("sensors")), app("vizinho$i", emptySet())) // lista atrasada: ainda diz que vale
            waitFor("lista $i") { registry.get("vizinho$i") != null }
            assertEquals(PermState.ASK, registry.get("a")!!.stateOf(QuilPermission.SENSORS))
        }
    }

    /** A ponte e a abertura de um app usam a mesma linha principal: uma não pode segurar a trava que a outra espera. */
    @Test(timeout = 20_000)
    fun openingAnAppWhileTheBridgeIsReadingDoesNotFreezeTheMainThread() {
        val reading = java.util.concurrent.CountDownLatch(1)
        val registry = AppRegistry(MutableStateFlow(emptyList())) { reading.countDown(); kotlinx.coroutines.delay(100); app(it, emptySet()) }
        val main = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val bridge = kotlinx.coroutines.CoroutineScope(main.asCoroutineDispatcher()).launch { registry.refresh(app("a", emptySet())) }
            assertTrue(reading.await(5, java.util.concurrent.TimeUnit.SECONDS)) // a ponte já está com a trava, no meio da leitura
            main.submit { runBlocking { registry.refresh(app("b", emptySet())) } }.get(10, java.util.concurrent.TimeUnit.SECONDS)
            runBlocking { bridge.join() }
            assertEquals("b", registry.get("b")!!.id)
        } finally { main.shutdownNow() }
    }

    @Test
    fun ifTheDatabaseFailsTheChangeThatWasSeenStillCounts() {
        val registry = AppRegistry(MutableStateFlow(listOf(app("a", setOf("sensors"))))) { error("banco fechado") }
        runBlocking { registry.refresh(app("a", emptySet())) }
        assertEquals(PermState.ASK, registry.get("a")!!.stateOf(QuilPermission.SENSORS))
    }
}
