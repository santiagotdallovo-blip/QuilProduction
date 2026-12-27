package com.santiovox.quilproduction.games

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Transmitir do PC (AD-14): o jogo roda no computador e a imagem chega aqui. É feito por apps de outras empresas, que a pessoa instala e pareia; o Quil
 * só os abre, diz que são externos e nunca conta isso como compatibilidade deste aparelho.
 */
object Streaming {
    class Client(val name: String, val pkg: String, val needs: String)

    val clients = listOf(
        Client("Steam Link", "com.valvesoftware.steamlink", "Precisa do PC ligado com a Steam aberta."),
        Client("Moonlight", "com.limelight", "Precisa do PC ligado com o Sunshine."),
    )

    fun installed(c: Context, s: Client): Boolean = c.packageManager.getLaunchIntentForPackage(s.pkg) != null

    /** Abre o app; se não está instalado, a página dele na loja do Android. */
    fun open(c: Context, s: Client): Boolean {
        val tries = buildList {
            if (installed(c, s)) {
                c.packageManager.getLaunchIntentForPackage(s.pkg)?.let(::add)
            } else { add(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${s.pkg}"))); add(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${s.pkg}"))) }
        }
        return tries.any { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }
}
