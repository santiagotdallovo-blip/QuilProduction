package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.SlotPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android 8 e 9: duas sessões nunca recebem o mesmo processo isolado; sem vaga, recusa. */
class IsolationSlotsTest {
    @Test
    fun eachSessionGetsItsOwnSlotAndTheFullPoolRefuses() {
        val pool = SlotPool<String>()
        val slots = listOf("a", "b", "c")
        assertEquals("a", pool.take(slots))
        assertEquals("b", pool.take(slots))
        assertEquals("c", pool.take(slots))
        assertNull(pool.take(slots))
        pool.free("b")
        assertEquals("b", pool.take(slots))
        assertNull(pool.take(slots))
    }

    @Test
    fun whoWaitsGetsTheSlotThatIsClosing() {
        val pool = SlotPool<String>(); val slots = listOf("a")
        assertEquals("a", pool.take(slots))
        Thread { Thread.sleep(150); pool.free("a") }.start()
        val t = System.nanoTime()
        assertEquals("a", pool.take(slots, 5_000)); assertTrue((System.nanoTime() - t) / 1_000_000 < 2_000)
        assertNull(pool.take(slots, 50)) // ninguém soltou: recusa no prazo
    }

    @Test
    fun poolsOfDifferentServicesDoNotInterfere() {
        val pool = SlotPool<String>()
        assertEquals("shell", pool.take(listOf("shell")))
        assertEquals("gpu", pool.take(listOf("gpu")))
        assertNull(pool.take(listOf("shell")))
    }
}
