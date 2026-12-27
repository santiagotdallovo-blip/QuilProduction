package com.santiovox.quilproduction.data

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

/**
 * As três datas de um app (V5 item 11), com o significado de cada uma:
 *
 *  - **criação declarada**: o que o AUTOR escreveu no manifesto (`created`). Não é prova de nada (qualquer arquivo pode declarar
 *    qualquer data) e não se inventa: app sem a declaração fica "desconhecida" (0). Datas de entrada de um zip também não servem,
 *    porque quem empacota as reescreve.
 *  - **primeira instalação local**: quando ESTE Quil recebeu o app pela primeira vez. Não muda em atualização nem em restauração.
 *  - **última atualização aplicada**: quando o código do app mudou por último (atualização ou volta a uma versão guardada).
 *    Uma atualização que falha não mexe nela.
 *
 * Tudo é guardado em milissegundos UTC (época Unix) e só vira texto na hora de mostrar, no fuso do aparelho naquele momento:
 * trocar o fuso muda o texto, nunca o valor guardado.
 */
object AppDates {
    /** Valor guardado para "não sei": nunca é uma data. */
    const val UNKNOWN = 0L

    /** Não aceita criação declarada antes disto (a web não existia; é erro de digitação ou de formato). */
    private val EARLIEST = Instant.parse("1990-01-01T00:00:00Z").toEpochMilli()

    /** Tolerância para relógios fora de hora: criação declarada no futuro além disso é recusada. */
    private val FUTURE_SLACK = Duration.ofDays(1).toMillis()

    /** Resultado da leitura de `created`: o instante (UTC, ms) ou o motivo de ter sido ignorado. */
    class Declared(val millis: Long, val ignoredReason: String?)

    /**
     * Lê `created` do manifesto. Exige data E hora COM fuso (`2026-03-01T12:00:00Z` ou `…-03:00`): uma data sem hora vira outro dia
     * conforme o fuso de quem olha. O que não servir é ignorado com um motivo (nunca derruba a instalação).
     */
    fun parseDeclared(raw: String, now: Long = System.currentTimeMillis()): Declared {
        val text = raw.trim()
        if (text.isEmpty()) return Declared(UNKNOWN, null)
        if (text.length > 40) return Declared(UNKNOWN, "created longo demais")
        val millis = try {
            java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            return Declared(UNKNOWN, "created deve ser data e hora com fuso, como 2026-03-01T12:00:00Z (recebido \"${text.take(40)}\")")
        }
        if (millis < EARLIEST) return Declared(UNKNOWN, "created antes de 1990: confira o ano")
        if (millis > now + FUTURE_SLACK) return Declared(UNKNOWN, "created no futuro: confira o relógio ou o ano")
        return Declared(millis, null)
    }

    /** ISO-8601 em UTC ("2026-03-01T15:00:00Z") para o SDK; null se desconhecida. */
    fun iso(millis: Long): String? = if (millis <= UNKNOWN) null else Instant.ofEpochMilli(millis).toString()

    /** "17/12/2026 14:35:12" no [zone] e no [locale] (o padrão curto-médio do aparelho), ou null se desconhecida. */
    fun format(millis: Long, zone: ZoneId, locale: Locale): String? {
        if (millis <= UNKNOWN) return null
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.MEDIUM).withLocale(locale).withZone(zone).format(Instant.ofEpochMilli(millis))
    }

    /** "UTC−03:00 · America/Sao_Paulo" naquele instante (o deslocamento muda com o horário de verão). */
    fun zoneLabel(millis: Long, zone: ZoneId): String {
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(if (millis <= UNKNOWN) System.currentTimeMillis() else millis))
        val o = offset.id.let { if (it == "Z") "UTC" else "UTC$it" }.replace("-", "−")
        return "$o · ${zone.id}"
    }

    /** Linhas da tela de Detalhes: rótulo e valor, já com "desconhecida" onde for o caso. */
    class Line(val label: String, val value: String)

    fun lines(app: AppEntity, zone: ZoneId, locale: Locale): List<Line> {
        fun at(ms: Long) = format(ms, zone, locale)
        val updated = app.updatedAt != app.installedAt
        return listOf(
            Line("Criação declarada pelo autor", at(app.declaredCreatedAt)?.let { "$it (o que o autor escreveu; não é prova)" }
                ?: "desconhecida (o autor não declarou; o Quil não inventa)"),
            Line("Primeira instalação neste Quil", at(app.installedAt) ?: "desconhecida"),
            Line("Última atualização aplicada", if (updated) "${at(app.updatedAt)} · versão ${app.version}" else "nenhuma até agora (versão ${app.version} desde a instalação)"),
            Line("Fuso usado nestes horários", zoneLabel(app.installedAt, zone)),
        )
    }

    // ------------------------------------------------------------------ ordenar e filtrar

    /** Por onde ordenar a grade. [MANUAL] é a ordem que o usuário montou arrastando (a única que permite mover). */
    enum class SortBy(val label: String) {
        MANUAL("Minha ordem"), NAME("Nome"), OPENED("Último uso"), CREATED("Criação declarada"), INSTALLED("Primeira instalação"), UPDATED("Última atualização"),
    }

    enum class Period(val label: String, val days: Long?) {
        ANY("Qualquer data", null), D7("Últimos 7 dias", 7), D30("Últimos 30 dias", 30), D365("Último ano", 365),
    }

    /** Qual das três datas o filtro olha; [CREATED_UNKNOWN] pega só os apps sem criação declarada. */
    enum class FilterOn(val label: String) {
        NONE("Sem filtro"), CREATED("Criação declarada"), INSTALLED("Primeira instalação"), UPDATED("Última atualização"), CREATED_UNKNOWN("Sem criação declarada"),
    }

    class View(val sortBy: SortBy = SortBy.MANUAL, val descending: Boolean = true, val on: FilterOn = FilterOn.NONE, val period: Period = Period.ANY) {
        val isDefault get() = sortBy == SortBy.MANUAL && on == FilterOn.NONE
    }

    private fun key(app: AppEntity, by: SortBy): Long = when (by) {
        SortBy.CREATED -> app.declaredCreatedAt
        SortBy.INSTALLED -> app.installedAt
        SortBy.UPDATED -> app.updatedAt
        SortBy.OPENED -> app.lastOpenedAt ?: UNKNOWN
        SortBy.MANUAL, SortBy.NAME -> 0
    }

    /**
     * Aplica filtro e ordem. Datas desconhecidas vão SEMPRE para o fim, nos dois sentidos (não são "as mais antigas").
     * Sem ordenação escolhida, a grade já vem na ordem manual do banco.
     */
    fun apply(apps: List<AppEntity>, view: View, now: Long = System.currentTimeMillis()): List<AppEntity> {
        var list = apps
        val since = view.period.days?.let { now - Duration.ofDays(it).toMillis() }
        when (view.on) {
            FilterOn.NONE -> Unit
            FilterOn.CREATED_UNKNOWN -> list = list.filter { it.declaredCreatedAt <= UNKNOWN }
            FilterOn.CREATED, FilterOn.INSTALLED, FilterOn.UPDATED -> {
                val by = when (view.on) { FilterOn.CREATED -> SortBy.CREATED; FilterOn.INSTALLED -> SortBy.INSTALLED; else -> SortBy.UPDATED }
                list = list.filter { a ->
                    val v = key(a, by)
                    v > UNKNOWN && (since == null || v >= since)
                }
                // atualização "nenhuma" (igual à instalação) não conta como "atualizado no período"
                if (view.on == FilterOn.UPDATED) list = list.filter { it.updatedAt != it.installedAt }
            }
        }
        if (view.sortBy == SortBy.MANUAL) return list
        if (view.sortBy == SortBy.NAME) {
            // ordem alfabética do idioma do aparelho ("Á" junto de "A"); aqui "descending" quer dizer de Z a A
            val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
            val byName = list.sortedWith { a, b -> collator.compare(a.name, b.name).takeIf { it != 0 } ?: a.id.compareTo(b.id) }
            return if (view.descending) byName.reversed() else byName
        }
        val known = list.filter { key(it, view.sortBy) > UNKNOWN }
        val unknown = list.filter { key(it, view.sortBy) <= UNKNOWN }
        val ordered = if (view.descending) known.sortedByDescending { key(it, view.sortBy) } else known.sortedBy { key(it, view.sortBy) }
        return ordered + unknown
    }
}
