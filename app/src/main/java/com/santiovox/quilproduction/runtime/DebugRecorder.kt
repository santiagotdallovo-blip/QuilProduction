package com.santiovox.quilproduction.runtime

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** console | error | call (ponte) | net | load (falha de carregamento). level: info | warn | error. */
class DebugEvent(val t: Long, val kind: String, val level: String, val text: String)

/**
 * O que o depurador mostra: os últimos [LIMIT] eventos de cada app, só na memória (somem quando o Quil fecha). Parâmetros
 * das chamadas NUNCA entram, e o texto passa pela mesma máscara de segredos do registro de atividade.
 */
class DebugRecorder(private val now: () -> Long = System::currentTimeMillis) {
    private val buffers = ConcurrentHashMap<String, ArrayDeque<DebugEvent>>()

    /** Sobe a cada evento: a tela redesenha quando muda. */
    val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)

    fun add(appId: String, kind: String, level: String, text: String) {
        val q = buffers.getOrPut(appId) { ArrayDeque() }
        val clean = AuditLog.redact(text.take(MAX_TEXT * 2)).take(MAX_TEXT)
        synchronized(q) {
            q.addLast(DebugEvent(now(), kind, level, clean))
            while (q.size > LIMIT) q.removeFirst()
        }
        revision.value = revision.value + 1
    }

    fun events(appId: String): List<DebugEvent> {
        val q = buffers[appId] ?: return emptyList()
        return synchronized(q) { q.toList() }
    }

    fun errorCount(appId: String) = events(appId).count { it.level == "error" }

    fun clear(appId: String) {
        buffers.remove(appId)
        revision.value = revision.value + 1
    }

    companion object {
        const val LIMIT = 600
        private const val MAX_TEXT = 2000

        /**
         * Relatório em texto para colar na IA que fez o app: o que é, onde rodou, permissões, erros primeiro e o final
         * do histórico.
         */
        fun report(header: List<Pair<String, String>>, events: List<DebugEvent>, activity: List<String>): String {
            val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
            fun line(e: DebugEvent) = "${clock.format(Date(e.t))} ${e.kind}/${e.level} ${e.text}"
            val errors = events.filter { it.level == "error" }
            return buildString {
                appendLine("Relatório de depuração de um app Quil. Corrija o app usando só APIs documentadas na skill quil-app-builder")
                appendLine("(references/api/quil.d.ts) e devolva o arquivo completo.")
                appendLine()
                header.forEach { appendLine("${it.first}: ${it.second}") }
                appendLine()
                appendLine("## Erros (${errors.size})")
                if (errors.isEmpty()) appendLine("nenhum registrado") else errors.takeLast(60).forEach { appendLine(line(it)) }
                appendLine()
                appendLine("## Histórico recente")
                events.takeLast(150).forEach { appendLine(line(it)) }
                if (activity.isNotEmpty()) {
                    appendLine()
                    appendLine("## Registro de atividade")
                    activity.take(40).forEach { appendLine(it) }
                }
            }
        }
    }
}
