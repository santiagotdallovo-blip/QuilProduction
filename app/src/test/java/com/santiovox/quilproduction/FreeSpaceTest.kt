package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.freeBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** E75: medir o espaço numa pasta que ainda não existe devolvia 0 e virava "Espaço insuficiente" com o aparelho vazio. */
class FreeSpaceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun aFolderNotCreatedYetHasTheSpaceOfTheDiskItWillBeOn() {
        val missing = File(tmp.root, "ainda/nao/existe/arquivo.part")
        assertEquals(0L, missing.parentFile!!.usableSpace) // o que o Java responde, e por que a medida direta engana
        assertTrue(missing.freeBytes > 0)
        assertTrue(missing.parentFile!!.freeBytes > 0)
        assertTrue(!missing.parentFile!!.exists()) // medir não cria nada
    }
}
