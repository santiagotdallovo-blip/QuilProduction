package com.santiovox.quilproduction.debug

import android.media.midi.MidiDeviceService
import android.media.midi.MidiReceiver

/**
 * Instrumento MIDI virtual SÓ NA VERSÃO DE TESTE: devolve na saída tudo o que recebe. Serve para testar Quil.midi no
 * emulador sem hardware.
 */
class EchoMidiService : MidiDeviceService() {
    override fun onGetInputPortReceivers(): Array<MidiReceiver> = arrayOf(object : MidiReceiver() {
        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            outputPortReceivers[0].send(msg, offset, count, timestamp)
        }
    })
}
