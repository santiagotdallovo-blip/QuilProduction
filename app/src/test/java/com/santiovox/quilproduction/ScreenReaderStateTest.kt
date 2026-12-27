package com.santiovox.quilproduction

import com.santiovox.quilproduction.window.ScreenReaderState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenReaderStateTest {
    @Test
    fun aReaderTurnedOnFirstNeverFindsAMutePage() {
        val s = ScreenReaderState()
        assertFalse("nada ligado", s.pageIsMute(accessibilityOn = false, readerOn = false))
        assertFalse("o leitor foi o primeiro", s.pageIsMute(accessibilityOn = true, readerOn = true))
        assertFalse(s.pageIsMute(accessibilityOn = false, readerOn = false))
        assertFalse("outro serviço depois", s.pageIsMute(accessibilityOn = true, readerOn = false))
        assertFalse("e o leitor de novo: o WebView já sabia dele", s.pageIsMute(accessibilityOn = true, readerOn = true))
    }

    @Test
    fun aReaderTurnedOnAfterAnotherServiceFindsAMutePageUntilTheProcessRestarts() {
        val s = ScreenReaderState()
        assertFalse(s.pageIsMute(accessibilityOn = true, readerOn = false))
        assertTrue(s.pageIsMute(accessibilityOn = true, readerOn = true))
        assertFalse("desligou: não incomoda", s.pageIsMute(accessibilityOn = false, readerOn = false))
        assertTrue("outro app aberto no mesmo processo", s.pageIsMute(accessibilityOn = true, readerOn = true))
    }
}
