package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val STATE_HEADER = "DatGeracaoConjuntoDados;AnoReferencia;MesReferencia;NomUF;SigUF;MdaPotenciaInstaladakW"
private const val TYPE_HEADER =
    "\"DatGeracaoConjuntoDados\";\"SigTipoGeracao\";\"QtdUsinasPeriodo\";\"MdaPotenciaInstaladaKW\";\"MesReferencia\";\"AnoReferencia\""
private const val FLAG_HEADER = "\"DatGeracaoConjuntoDados\";\"DatCompetencia\";\"NomBandeiraAcionada\";\"VlrAdicionalBandeira\""

private val AT: Instant = Instant.parse("2026-12-30T04:00:00Z")

private fun lines(vararg lines: String) = lines.joinToString("") { "$it\r\n" }

private fun service(slug: String) = Portfolio().services.filterIsInstance<AneelService>().single { it.interpreter.serviceId == "aneel-$slug" }

private fun read(slug: String, bytes: ByteArray): Interpretation {
    val id = "aneel-$slug"
    return service(slug).interpret(listOf(Artifact(Retrieval("r", id, "$id-csv", AT, "u", "h"), bytes)))
}

private fun state(vararg rows: String) = lines(STATE_HEADER, *rows).toByteArray(Charsets.ISO_8859_1)

private fun flag(vararg rows: String) = lines(FLAG_HEADER, *rows).toByteArray()

private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

/** The lines are excerpts of the files of 2026-12-30. */
class AneelServiceTest : SourceServiceContract() {
    override val service: SourceService = service("tariff-flags")
    override val need = SyncNeed(
        "aneel-tariff-flags", "aneel-tariff-flags-csv", listOf("aneel-tariff-flag-charge"),
        LocalDate.parse("2015-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = AT

    override fun answer(request: SourceRequest) = flag("\"2026-12-28\";\"2015-01-01\";\"Vermelha P1\";\"30,00\"")

    @Test
    fun `describes the states, the types and the flag`() {
        val part = aneel()
        assertEquals(27 + 8 + 1, part.series.size)
        assertEquals("kW", part.series.single { it.id == "aneel-installed-capacity-uf35" }.unit.symbol)
        assertEquals(listOf("BR", "uhe"), part.series.single { it.id == "aneel-installed-capacity-uhe" }.dimensions.map { it.code })
    }

    @Test
    fun `reads the flag's charge, with a zero, and leaves the running month out`() {
        val result = read(
            "tariff-flags",
            flag(
                "\"2026-12-28\";\"2021-09-01\";\"Escassez Hídrica\";\"142,00\"",
                "\"2026-12-28\";\"2026-11-01\";\"Verde\";\",00\"",
                "\"2026-12-28\";\"2026-12-01\";\"Verde\";\",00\"",
                "\"2026-12-28\";\"2015-05-01\";\"Vermelha P1\";\"55,00\"",
            ),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "aneel-tariff-flag-charge 2015-05-01 55.00 line=5&column=VlrAdicionalBandeira",
                "aneel-tariff-flag-charge 2021-09-01 142.00 line=2&column=VlrAdicionalBandeira",
                "aneel-tariff-flag-charge 2026-11-01 0.00 line=3&column=VlrAdicionalBandeira",
            ),
            result.values(),
        )
        assertEquals("2015-05-01..2026-11-01", result.covers.single().let { "${it.from}..${it.to}" })
    }

    @Test
    fun `reads states by their abbreviation, in Latin-1, with a padded month`() {
        val result = read(
            "capacity-by-state",
            state("2026-10-01;2006;12;ACRE;AC;141760,50", "2026-10-01;2013;3 ;MATO GROSS;MT;2643031,00", "2026-10-01;2026;9 ;SÃO PAULO;SP;1,00"),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "aneel-installed-capacity-uf12 2006-12-01 141760.50 line=2&column=MdaPotenciaInstaladakW",
                "aneel-installed-capacity-uf35 2026-09-01 1.00 line=4&column=MdaPotenciaInstaladakW",
                "aneel-installed-capacity-uf51 2013-03-01 2643031.00 line=3&column=MdaPotenciaInstaladakW",
            ),
            result.values(),
        )
    }

    @Test
    fun `reads capacity by type from the quoted file`() {
        val result = read(
            "capacity-by-type",
            lines(
                TYPE_HEADER,
                "\"2026-12-01\";\"UHE\";\"133\";\"61554000,00\";\"12\";\"2001\"",
                "\"2026-12-01\";\"UFV\";\"0\";\",00\";\"12\";\"2001\"",
            ).toByteArray(),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("0.00", "61554000.00"), result.candidates.map { it.value!!.toPlainString() })
    }

    @Test
    fun `reports what it cannot read and refuses other or cut files`() {
        val result = read(
            "capacity-by-state",
            state(
                "d;2020;3 ;X;XX;1,00", "d;2020;3 ;X;XX;1,00", "d;2020;13;X;SP;1,00", "d;2020;3 ;X;SP", "d;2020;3 ;X;RJ;1.000,00",
                "d;2020;3 ;X;PR;1,00", "d;2020;3 ;X;PR;2,00", "d;2020;3 ;X;BA;",
            ),
        )
        assertEquals(listOf("aneel.unknown", "aneel.month", "aneel.columns", "aneel.value", "aneel.duplicate"), result.problems.map { it.ruleId })
        assertEquals(Severity.WARNING, result.problems.first().severity)
        assertTrue(result.candidates.isEmpty())
        val good = state("d;2020;3 ;X;SP;1,00")
        listOf(good.copyOf(good.size - 2), flag(), "<html>".toByteArray()).forEach { bytes ->
            val refused = read("capacity-by-state", bytes)
            assertEquals(listOf("aneel.layout"), refused.problems.map { it.ruleId })
            assertTrue(refused.candidates.isEmpty() && refused.covers.isEmpty())
        }
    }
}
