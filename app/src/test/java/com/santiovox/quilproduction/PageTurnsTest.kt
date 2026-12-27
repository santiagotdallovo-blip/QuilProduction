package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.PageTurns
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K146: o que uma página nova abre logo não pode ser fechado pelo aviso atrasado do motor, e o da anterior tem de fechar sempre. */
class PageTurnsTest {
    @Test fun theUsualOrderClosesThePreviousPageOnce() {
        val t = PageTurns()
        assertTrue(t.started()); assertTrue("a primeira chamada ainda não tem nada seu aberto", t.spoke("a")); assertFalse(t.spoke("a"))
        assertTrue("a segunda página fecha o que é da primeira", t.started()); assertFalse("chamada atrasada da página que saiu", t.spoke("a")); assertTrue(t.spoke("b")); assertFalse(t.spoke("b"))
    }

    @Test fun aPageThatSpeaksBeforeTheNoticeKeepsWhatItOpened() {
        val t = PageTurns(); t.started(); t.spoke("a")
        assertTrue("fecha o que é da página a", t.spoke("b")); assertFalse("o aviso é desta mesma página: não fecha", t.started()); assertFalse(t.spoke("b"))
        assertTrue("a página seguinte fecha normalmente", t.started()); assertTrue(t.spoke("c"))
        assertTrue(t.spoke("d")); assertFalse(t.started()); assertTrue(t.spoke("e")); assertFalse(t.started())
    }

    @Test fun pagesThatNeverCallTheSdkStillClose() {
        val t = PageTurns(); t.started(); t.spoke("a"); assertTrue(t.started()); assertTrue(t.started()); assertTrue(t.spoke("b")); assertTrue(t.started())
    }

    @Test fun aLateCallOfThePageThatLeftDoesNotCloseTheNewOne() {
        val t = PageTurns(); t.started(); t.spoke("a"); assertTrue(t.spoke("b")); assertFalse(t.spoke("a")); assertFalse(t.spoke("b")); assertFalse(t.started()); assertFalse(t.spoke("a")); assertTrue(t.started()); assertTrue(t.spoke("c"))
        for (i in 0 until 40) { assertTrue(t.spoke("p$i")); assertFalse(t.started()) }
    }

    @Test fun aCallWithoutTheNumberChangesNothing() {
        val t = PageTurns(); t.started(); assertFalse(t.spoke("")); assertTrue(t.spoke("a")); assertFalse(t.spoke("")); assertTrue(t.started())
    }
}
