package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.ManifestScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** V5 item 11: criação declarada, primeira instalação e última atualização; UTC guardado, fuso local só na tela. */
class AppDatesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val now = Instant.parse("2026-12-17T18:00:00Z").toEpochMilli()
    private val day = 24L * 3600 * 1000

    private fun app(id: String, created: Long = 0, installed: Long, updated: Long = installed, version: String = "1.0.0") = AppEntity(
        id = id, manifestId = "m.$id", name = id, version = version, description = "", hasManifest = true, hasIcon = false,
        declaredPermissions = emptySet(), grantedPermissions = emptySet(), sha256 = "s", sizeBytes = 1, utf8 = true,
        installedAt = installed, updatedAt = updated, lastOpenedAt = null, declaredCreatedAt = created,
    )

    // ---------------------------------------------------------------- created do manifesto

    @Test
    fun declaredCreationNeedsDateTimeAndZone() {
        val z = AppDates.parseDeclared("2026-03-01T12:00:00Z", now)
        assertEquals(Instant.parse("2026-03-01T12:00:00Z").toEpochMilli(), z.millis)
        assertNull(z.ignoredReason)
        // o mesmo instante escrito em outro fuso vira o mesmo valor UTC
        val br = AppDates.parseDeclared("2026-03-01T09:00:00-03:00", now)
        assertEquals(z.millis, br.millis)
        // data sem hora ou sem fuso depende de quem olha: ignorada, com o motivo
        for (bad in listOf("2026-03-01", "2026-03-01T12:00:00", "01/03/2026", "ontem", "1710000000")) {
            val d = AppDates.parseDeclared(bad, now)
            assertEquals(bad, AppDates.UNKNOWN, d.millis)
            assertNotNull(bad, d.ignoredReason)
        }
    }

    @Test
    fun implausibleDatesAreIgnoredButNeverInvented() {
        assertEquals(AppDates.UNKNOWN, AppDates.parseDeclared("1969-12-31T23:59:59Z", now).millis)
        assertTrue(AppDates.parseDeclared("1969-12-31T23:59:59Z", now).ignoredReason!!.contains("1990"))
        val future = AppDates.parseDeclared("2027-12-17T18:00:00Z", now)
        assertEquals(AppDates.UNKNOWN, future.millis)
        assertTrue(future.ignoredReason!!.contains("futuro"))
        // folga de um dia para relógio adiantado: ainda vale
        assertEquals(now + day - 1000, AppDates.parseDeclared(Instant.ofEpochMilli(now + day - 1000).toString(), now).millis)
        // vazio é "não declarou", sem aviso
        val empty = AppDates.parseDeclared("   ", now)
        assertEquals(AppDates.UNKNOWN, empty.millis)
        assertNull(empty.ignoredReason)
        assertEquals(AppDates.UNKNOWN, AppDates.parseDeclared("x".repeat(41), now).millis)
    }

    private fun manifest(extra: String) =
        ManifestScanner.scanText("""<script type="quil+json">{"id":"app.datas","name":"Datas","version":"1.0.0"$extra}</script>""", tmp.newFile())

    @Test
    fun manifestCreatedIsReadWithWarningsInsteadOfFailing() {
        val ok = (manifest(""","created":"2026-03-01T12:00:00Z"""") as ManifestScan.Found).manifest
        assertEquals(Instant.parse("2026-03-01T12:00:00Z").toEpochMilli(), ok.createdAt)
        assertTrue(ok.warnings.none { it.contains("created") })

        val none = (manifest("") as ManifestScan.Found).manifest
        assertEquals("sem created fica desconhecida", AppDates.UNKNOWN, none.createdAt)
        assertTrue(none.warnings.none { it.contains("created") })

        for (bad in listOf(""","created":"2026-03-01"""", ""","created":12345""", ""","created":"2999-01-01T00:00:00Z"""", ""","created":{"a":1}""")) {
            val m = (manifest(bad) as ManifestScan.Found).manifest // nunca recusa o app
            assertEquals(bad, AppDates.UNKNOWN, m.createdAt)
            assertTrue("$bad: ${m.warnings}", m.warnings.any { it.contains("created") && it.contains("desconhecida") })
        }
        // null explícito = não declarou
        assertEquals(AppDates.UNKNOWN, (manifest(""","created":null""") as ManifestScan.Found).manifest.createdAt)
    }

    // ---------------------------------------------------------------- mostrar: UTC guardado, fuso na tela

    @Test
    fun theStoredValueNeverChangesWhenTheZoneChanges() {
        val ms = Instant.parse("2026-12-17T01:30:00Z").toEpochMilli()
        val sp = ZoneId.of("America/Sao_Paulo")
        val tokyo = ZoneId.of("Asia/Tokyo")
        val utc = ZoneId.of("UTC")
        val a = AppDates.format(ms, sp, Locale.forLanguageTag("pt-BR"))!!
        val b = AppDates.format(ms, tokyo, Locale.forLanguageTag("pt-BR"))!!
        val c = AppDates.format(ms, utc, Locale.forLanguageTag("pt-BR"))!!
        // mesmo instante, três textos (o dia até muda): o valor guardado é um só
        assertTrue(a, a.contains("16")) // 22:30 do dia 16 em São Paulo (UTC−03)
        assertTrue(b, b.contains("17")) // 10:30 do dia 17 em Tóquio (UTC+09)
        assertTrue(c, c.contains("17"))
        assertTrue(a != b && b != c)
        assertEquals(ms, Instant.parse("2026-12-17T01:30:00Z").toEpochMilli())
        assertEquals("UTC−03:00 · America/Sao_Paulo", AppDates.zoneLabel(ms, sp))
        assertEquals("UTC+09:00 · Asia/Tokyo", AppDates.zoneLabel(ms, tokyo))
        assertTrue(AppDates.zoneLabel(ms, utc).startsWith("UTC"))
    }

    @Test
    fun daylightSavingChangesTheOffsetOfTheInstantNotOfTheZone() {
        val ny = ZoneId.of("America/New_York")
        assertEquals("UTC−05:00 · America/New_York", AppDates.zoneLabel(Instant.parse("2026-01-15T12:00:00Z").toEpochMilli(), ny))
        assertEquals("UTC−04:00 · America/New_York", AppDates.zoneLabel(Instant.parse("2026-07-15T12:00:00Z").toEpochMilli(), ny))
    }

    @Test
    fun unknownDatesAreSaidAsUnknownNeverAsEpoch() {
        assertNull(AppDates.format(0, ZoneId.of("UTC"), Locale.US))
        assertNull(AppDates.iso(0))
        assertEquals("2026-03-01T12:00:00Z", AppDates.iso(Instant.parse("2026-03-01T12:00:00Z").toEpochMilli()))
        val old = app("velho", created = 0, installed = now - 100 * day)
        val lines = AppDates.lines(old, ZoneId.of("UTC"), Locale.US)
        assertEquals(listOf("Criação declarada pelo autor", "Primeira instalação neste Quil", "Última atualização aplicada", "Fuso usado nestes horários"), lines.map { it.label })
        assertTrue(lines[0].value, lines[0].value.startsWith("desconhecida"))
        assertTrue(lines[0].value.contains("não inventa"))
        assertFalse("nenhuma data de 1970", lines.any { it.value.contains("1970") })
        assertTrue(lines[2].value, lines[2].value.startsWith("nenhuma até agora"))
    }

    @Test
    fun linesShowDeclaredCreationInstallAndTheLastAppliedUpdateWithItsVersion() {
        val created = Instant.parse("2026-01-10T10:00:00Z").toEpochMilli()
        val a = app("novo", created = created, installed = now - 30 * day, updated = now - 2 * day, version = "2.1.0")
        val lines = AppDates.lines(a, ZoneId.of("UTC"), Locale.US)
        assertTrue(lines[0].value, lines[0].value.contains("2026") && lines[0].value.contains("não é prova"))
        assertTrue(lines[1].value, lines[1].value.contains("2026"))
        assertTrue(lines[2].value, lines[2].value.contains("versão 2.1.0"))
    }

    // ---------------------------------------------------------------- ordenar e filtrar

    private val apps = listOf(
        app("a", created = now - 300 * day, installed = now - 100 * day, updated = now - 100 * day),
        app("b", created = 0, installed = now - 10 * day, updated = now - 1 * day),
        app("c", created = now - 20 * day, installed = now - 50 * day, updated = now - 50 * day),
        app("d", created = 0, installed = now - 3 * day, updated = now - 3 * day),
    )

    private fun ids(view: AppDates.View) = AppDates.apply(apps, view, now).map { it.id }

    @Test
    fun defaultViewKeepsTheManualOrderUntouched() {
        assertTrue(AppDates.View().isDefault)
        assertEquals(listOf("a", "b", "c", "d"), ids(AppDates.View()))
    }

    @Test
    fun unknownDatesGoLastInBothDirections() {
        assertEquals(listOf("c", "a", "b", "d"), ids(AppDates.View(AppDates.SortBy.CREATED, descending = true)))
        assertEquals(listOf("a", "c", "b", "d"), ids(AppDates.View(AppDates.SortBy.CREATED, descending = false)))
    }

    @Test
    fun sortByInstallAndByLastUpdate() {
        assertEquals(listOf("d", "b", "c", "a"), ids(AppDates.View(AppDates.SortBy.INSTALLED, descending = true)))
        assertEquals(listOf("a", "c", "b", "d"), ids(AppDates.View(AppDates.SortBy.INSTALLED, descending = false)))
        assertEquals(listOf("b", "d", "c", "a"), ids(AppDates.View(AppDates.SortBy.UPDATED, descending = true)))
    }

    @Test
    fun filtersByPeriodAndKeepsOnlyAppsThatHaveThatDate() {
        assertEquals(listOf("b", "d"), ids(AppDates.View(on = AppDates.FilterOn.INSTALLED, period = AppDates.Period.D30)))
        // criação declarada nos últimos 30 dias: só o "c"; quem não declarou NÃO entra (a data não existe)
        assertEquals(listOf("c"), ids(AppDates.View(on = AppDates.FilterOn.CREATED, period = AppDates.Period.D30)))
        assertEquals(listOf("c", "a").sorted(), ids(AppDates.View(on = AppDates.FilterOn.CREATED, period = AppDates.Period.ANY)).sorted())
        assertEquals(listOf("b", "d"), ids(AppDates.View(on = AppDates.FilterOn.CREATED_UNKNOWN)))
        // "atualizado nos últimos 30 dias": só quem teve atualização de verdade (instalação não conta como atualização)
        assertEquals(listOf("b"), ids(AppDates.View(on = AppDates.FilterOn.UPDATED, period = AppDates.Period.D30)))
    }

    @Test
    fun filterAndOrderCombine() {
        assertEquals(listOf("d", "b"), ids(AppDates.View(AppDates.SortBy.INSTALLED, descending = true, on = AppDates.FilterOn.INSTALLED, period = AppDates.Period.D30)))
        assertTrue(ids(AppDates.View(on = AppDates.FilterOn.CREATED, period = AppDates.Period.D7)).isEmpty())
    }
}
