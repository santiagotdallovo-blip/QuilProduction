package com.santiovox.quilproduction.ui

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

// As telas do Quil são em português: as palavras das datas também (o Android usaria as do idioma do aparelho no meio da frase). Números e horas seguem o aparelho.

/** "agora", "há 5 min", "há 3 h", "ontem", "há 4 dias" ou a data. Cabe depois de «Aberto», «Visto»… */
internal fun ago(t: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - t) / 60_000
    fun day(x: Long) = Calendar.getInstance().run { timeInMillis = x; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0); timeInMillis }
    val days = Math.round((day(now) - day(t)) / 86_400_000.0).toInt()
    return when {
        minutes < 1 -> "agora"
        minutes < 60 -> "há $minutes min"
        days == 0 || minutes < 6 * 60 -> "há ${minutes / 60} h"
        days == 1 -> "ontem"
        days < 7 -> "há $days dias"
        else -> "em " + DateFormat.getDateInstance(DateFormat.SHORT, PT).format(Date(t))
    }
}

/** "quarta-feira, 23 de dezembro" */
internal fun longDay(d: Date): String = SimpleDateFormat("EEEE, d 'de' MMMM", PT).format(d)
