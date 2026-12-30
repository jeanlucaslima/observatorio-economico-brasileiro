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

/** 2013-01-01 and 2026-11-01 as the workbooks store them. */
private const val JAN_2013 = "41275"
private const val NOV_2026 = "46327"

/** A workbook with a line of notes, the header on row 3 and then [rows]. Style 1 makes the month a date. */
private fun book(table: AnpPriceTable, vararg rows: List<String?>, header: List<String> = table.header): ByteArray {
    fun ref(column: Int, row: Int) = Xlsx.columnLetters(column + 1) + row
    val xml = StringBuilder("""<row r="1">${text("A1", "AGÊNCIA NACIONAL DO PETRÓLEO")}</row>""")
    xml.append("""<row r="3">${header.mapIndexed { i, label -> text(ref(i, 3), label) }.joinToString("")}</row>""")
    rows.forEachIndexed { r, cells ->
        val row = r + 4
        val written = cells.mapIndexed { i, value ->
            when {
                value == null -> ""
                value.toBigDecimalOrNull() == null -> text(ref(i, row), value)
                else -> number(ref(i, row), value, if (i == 0) 1 else 0)
            }
        }
        xml.append("""<row r="$row">${written.joinToString("")}</row>""")
    }
    return sheetWorkbook(table.sheet, xml.toString())
}

private fun brazil(month: String, product: String, unit: String, price: String?) = listOf(month, product, "100", unit, price) + List(10) { "-" }

private fun inState(month: String, product: String, state: String, price: String, unit: String = "R$/l") =
    listOf(month, product, "SUL", state, "100", unit, price) + List(10) { "-" }

private fun service(slug: String) = Portfolio().services.filterIsInstance<AnpPriceService>().single { it.interpreter.serviceId == "anp-fuel-prices-$slug" }

private fun read(slug: String, bytes: ByteArray) = service(slug).interpret(
    listOf(Artifact(Retrieval("r", "anp-fuel-prices", "anp-fuel-prices-$slug-xlsx", Instant.parse("2026-12-30T04:00:00Z"), "u", "h"), bytes)),
)

private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

class AnpPriceServiceTest : SourceServiceContract() {
    override val service: SourceService = service("brazil")
    override val need = SyncNeed(
        "anp-fuel-prices", "anp-fuel-prices-brazil-xlsx", listOf("anp-price-glp-br"),
        LocalDate.parse("2013-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")

    override fun answer(request: SourceRequest) = book(ANP_PRICES_BRAZIL, brazil(JAN_2013, "GLP", "R$/13kg", "40.164000000000001"))

    @Test
    fun `describes seven products for Brazil and for each state`() {
        val part = anpPrices("https://example.org")
        assertEquals(7 * 28, part.series.size)
        assertEquals("R$/13 kg", part.series.single { it.id == "anp-price-glp-br" }.unit.symbol)
        assertEquals(listOf("35", "gnv"), part.series.single { it.id == "anp-price-gnv-uf35" }.dimensions.map { it.code })
    }

    @Test
    fun `reads Brazil's average retail price exactly as stored, with either spelling of the cubic metre`() {
        val result = read(
            "brazil",
            book(
                ANP_PRICES_BRAZIL,
                brazil(JAN_2013, "GLP", "R$/13kg", "40.164000000000001"),
                brazil(JAN_2013, "GNV", "R$/m3", "1.764"),
                brazil(NOV_2026, "GNV", "R$/m³", "4.84"),
                brazil(NOV_2026, "OLEO DIESEL S10", "R$/l", "7.27"),
            ),
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "anp-price-glp-br 2013-01-01 40.164000000000001 BRASIL - DESDE JANEIRO DE 2013!E4",
                "anp-price-gnv-br 2013-01-01 1.764 BRASIL - DESDE JANEIRO DE 2013!E5",
                "anp-price-gnv-br 2026-11-01 4.84 BRASIL - DESDE JANEIRO DE 2013!E6",
                "anp-price-oleo-diesel-s10-br 2026-11-01 7.27 BRASIL - DESDE JANEIRO DE 2013!E7",
            ),
            result.values(),
        )
        assertEquals("2013-01-01..2026-11-01", result.covers.single { it.seriesId == "anp-price-gnv-br" }.let { "${it.from}..${it.to}" })
    }

    @Test
    fun `reads states written without accents, and a month stated twice has no value`() {
        val result = read(
            "states",
            book(
                ANP_PRICES_STATES,
                inState(NOV_2026, "GASOLINA COMUM", "SAO PAULO", "6.11"),
                inState(NOV_2026, "GASOLINA COMUM", "ESPIRITO SANTO", "6.22"),
                inState(NOV_2026, "GNV", "PARANA", "1.863", "R$/m3"),
                inState(NOV_2026, "GNV", "PARANA", "1.799", "R$/m3"),
                inState(NOV_2026, "QUEROSENE", "PARANA", "1"),
                inState(NOV_2026, "GLP", "EXTERIOR", "1", "R$/13kg"),
            ),
        )
        assertEquals(listOf("anp-price.product", "anp-price.state", "anp-price.duplicate"), result.problems.map { it.ruleId })
        assertEquals(listOf(Severity.WARNING, Severity.WARNING, Severity.ERROR), result.problems.map { it.severity })
        assertEquals(listOf("anp-price-gasolina-comum-uf32", "anp-price-gasolina-comum-uf35"), result.candidates.map { it.seriesId })
    }

    @Test
    fun `refuses a wrong unit, a price that is none and other columns`() {
        listOf(
            brazil(NOV_2026, "GLP", "R$/l", "1") to "anp-price.unit",
            brazil(NOV_2026, "GLP", "R$/13kg", "-") to "anp-price.value",
            brazil(NOV_2026, "GLP", "R$/13kg", "0") to "anp-price.value",
            brazil("46328", "GLP", "R$/13kg", "1") to "anp-price.month",
            brazil("nov/26", "GLP", "R$/13kg", "1") to "anp-price.month",
        ).forEach { (row, rule) ->
            val result = read("brazil", book(ANP_PRICES_BRAZIL, row))
            assertEquals(listOf(rule), result.problems.map { it.ruleId }, "$row")
            assertTrue(result.candidates.isEmpty())
        }
        val good = brazil(NOV_2026, "GLP", "R$/13kg", "1")
        listOf(
            book(ANP_PRICES_BRAZIL, good, header = ANP_PRICES_BRAZIL.header.map { it.replace("PREÇO MÉDIO REVENDA", "PREÇO REVENDA") }),
            book(ANP_PRICES_STATES, good),
            "<html>".toByteArray(),
        ).forEach { bytes ->
            val result = read("brazil", bytes)
            assertEquals(listOf("anp-price.layout"), result.problems.map { it.ruleId })
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }
}
