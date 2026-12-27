package com.santiovox.quilproduction

import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

/** Explicação que o Android abre a partir da tela de permissões do Conexão Saúde. */
class HealthRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            textSize = 16f
            setPadding(pad, pad * 3, pad, pad)
            text = "Como o Quil usa dados de saúde\n\n" +
                "O Quil é um executor de apps que você importa. Um app só lê ou grava dados do Conexão Saúde se você " +
                "autorizar duas vezes: no Android, por tipo de dado, e no Quil, para aquele app (permissões \"Ler dados de " +
                "saúde\" e \"Gravar dados de saúde\").\n\n" +
                "O Quil não envia esses dados a nenhum servidor. Um app importado que também tenha permissão de internet " +
                "pode enviá-los para onde ele quiser: permita as duas coisas apenas a apps em que você confia.\n\n" +
                "Você pode revogar o acesso a qualquer momento nos detalhes do app no Quil ou no Conexão Saúde do Android."
        }
        setContentView(ScrollView(this).apply { addView(text) })
    }
}
