package com.santiovox.quilproduction.window

/**
 * O WebView lê a lista de serviços de acessibilidade UMA vez por processo: o observador de mudanças do Chromium (`AccessibilityState`) só é
 * registrado no Chrome. Se essa leitura aconteceu com outro serviço ligado e sem leitor de tela (os toques fora do app do próprio Quil, um
 * gerenciador de senhas), um TalkBack ligado depois não consegue explorar a página com o dedo, e não há como mandar o WebView ler de novo
 * (medido no WebView 145 em 22/12/2026). Só um processo novo resolve.
 */
class ScreenReaderState {
    private var readerAtFirstUse: Boolean? = null

    /** Chame com uma página na tela, depois de a mudança assentar. Devolve true quando o leitor de tela está ligado e a página está muda para ele. */
    fun pageIsMute(accessibilityOn: Boolean, readerOn: Boolean): Boolean {
        if (accessibilityOn && readerAtFirstUse == null) readerAtFirstUse = readerOn
        return accessibilityOn && readerOn && readerAtFirstUse == false
    }

    companion object {
        /** Um por processo, como no WebView. */
        val process = ScreenReaderState()

        /** Os testes ligam a automação do Android, que conta como serviço: os que não tratam deste aviso o desligam. */
        @Volatile var askToReopen = true
    }
}
