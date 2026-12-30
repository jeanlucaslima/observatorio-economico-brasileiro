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

private val HEADER = listOf("Ano", "Mês", "UF") + RFB_STATE_TAXES.map { it.column }

/** A file with the columns read and no others. Cells not given are empty. */
private fun file(vararg lines: Pair<String, Map<String, String>>, header: List<String> = HEADER) =
    (listOf(header.joinToString(";")) + lines.map { (key, cells) -> (key.split(' ') + header.drop(3).map { cells[it].orEmpty() }).joinToString(";") })
        .joinToString("\r\n", postfix = "\r\n").toByteArray(charset("windows-1252"))

private fun cells(vararg values: Pair<String, String>) = values.associate { (key, value) -> RFB_STATE_TAXES.single { it.key == key }.column to value }

class RfbStateServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<RfbStateService>().single()
    override val need = SyncNeed(
        "rfb-collection-by-state", "rfb-collection-by-state-csv", listOf("rfb-collection-state-irpf-uf35"),
        LocalDate.parse("2000-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")

    override fun answer(request: SourceRequest) = file("2000 Janeiro SP" to cells("irpf" to "10"))

    private fun read(bytes: ByteArray) = service.interpret(
        listOf(Artifact(Retrieval("r", "rfb-collection-by-state", "rfb-collection-by-state-csv", retrievedAt, "u", "h"), bytes)),
    )

    private fun Interpretation.values() = candidates.map { "${it.seriesId.removePrefix("rfb-collection-state-")} ${it.period.start} ${it.value!!.toPlainString()}" }

    @Test
    fun `describes each column read for each of the 27 states, from the one file`() {
        val part = receitaFederalStates()
        assertEquals(25 * 27, part.series.size)
        assertEquals("R$", part.series.first().unit.symbol)
        assertTrue(part.indicators.all { "fiscal domicile" in it.description.orEmpty() })
        assertEquals("https://www.gov.br/receitafederal/dados/arrecadacao-estado.csv", service.plan(need).single().requests.single().uri.toString())
    }

    @Test
    fun `reads decimal commas and dots between thousands, keeps zeros and negatives, and skips empty cells`() {
        val result = read(
            file(
                "2023 Junho SP" to cells("irpf" to "2.961.876.094", "iof" to "612.411", "import-tax" to "4458141,297"),
                "2024 Maio TO" to cells("irpf" to "226.708.856,85", "iof" to "0", "import-tax" to "-123,42"),
            ),
        )
        assertEquals(
            listOf(
                "import-tax-uf35 2023-06-01 4458141.297", "irpf-uf35 2023-06-01 2961876094", "iof-uf35 2023-06-01 612411",
                "import-tax-uf17 2024-05-01 -123.42", "irpf-uf17 2024-05-01 226708856.85", "iof-uf17 2024-05-01 0",
            ),
            result.values(),
        )
        assertEquals("line 2, column IRPF", result.candidates[1].evidence.single().locator)
        assertEquals(emptyList(), result.problems)
    }

    @Test
    fun `reads of a line with commas between thousands only what can mean one thing`() {
        val result = read(file("2002 Março SP" to cells("irpf" to "66,037,961", "iof" to "216,648", "ipi-other" to "488,14", "irrf-other" to "553", "import-tax" to "0")))
        assertEquals(listOf("import-tax-uf35 2002-03-01 0", "irpf-uf35 2002-03-01 66037961"), result.values())
        val finding = result.problems.single()
        assertEquals(Severity.WARNING, finding.severity)
        assertTrue(finding.message.startsWith("3 cells of 2002"))
    }

    @Test
    fun `reads the taxes on tobacco, beverages, vehicles, exports, rural land and financial movements`() {
        val result = read(
            file(
                "2000 Janeiro AL" to cells("export-tax" to "33873", "ipi-tobacco" to "1329338", "ipi-beverages" to "812470", "ipi-vehicles" to "0", "itr" to "97248", "cpmf" to "-0,01"),
            ),
        )
        assertEquals(
            listOf("export-tax", "ipi-tobacco", "ipi-beverages", "ipi-vehicles", "itr", "cpmf"),
            result.values().map { it.substringBefore("-uf") },
        )
        assertEquals("-0.01", result.candidates.last().value!!.toPlainString())
        assertEquals("line 2, column IPI - AUTOMÓVEIS", result.candidates[3].evidence.single().locator)
        val cpmf = service.datasets.single().series.single { it.seriesId == "rfb-collection-state-cpmf-uf35" }
        assertEquals(LocalDate.parse("2012-04-01"), cpmf.coverage.through)
    }

    @Test
    fun `leaves out the month that is running, a repeated line and what is not a number`() {
        val result = read(
            file(
                "2026 Dezembro SP" to cells("irpf" to "1"),
                "2026 Outubro SP" to cells("irpf" to "n/d", "iof" to "2"),
                "2026 Outubro RJ" to cells("irpf" to "3"),
                "2026 Outubro RJ" to cells("irpf" to "4"),
            ),
        )
        assertEquals(listOf("iof-uf35 2026-10-01 2"), result.values())
        assertEquals(listOf("rfb-collection-state.value", "rfb-collection-state.duplicate"), result.problems.map { it.ruleId }.sortedByDescending { it })
        assertEquals(listOf("rfb-collection-state-iof-uf35"), result.covers.map { it.seriesId })
    }

    @Test
    fun `a month whose cell is stated but not read is not covered, so it is not called absent`() {
        val result = read(
            file(
                "2001 Janeiro SP" to cells("irpf" to "10"),
                "2001 Fevereiro SP" to cells("irpf" to "488,140"),
                "2001 Março SP" to cells("irpf" to "30"),
                "2001 Abril SP" to cells("irpf" to "40"),
            ),
        )
        assertEquals(listOf("irpf-uf35 2001-01-01 10", "irpf-uf35 2001-03-01 30", "irpf-uf35 2001-04-01 40"), result.values())
        assertEquals("rfb-collection-state.ambiguous", result.problems.single().ruleId)
        assertEquals(listOf("2001-01-01..2001-01-01", "2001-03-01..2001-04-01"), result.covers.map { "${it.from}..${it.to}" })
    }

    @Test
    fun `refuses a file without the columns it knows`() {
        for (bytes in listOf(file(header = HEADER.dropLast(1)), "<html>".toByteArray())) {
            val result = read(bytes)
            assertEquals(emptyList(), result.candidates)
            assertEquals("rfb-collection-state.layout", result.problems.single().ruleId)
        }
    }
}
