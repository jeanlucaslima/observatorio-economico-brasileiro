package observatorio.connectors

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.PublicationExpectation
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val COLUMNS = "BCDEFGHIJKLMN"
private val MONTHS = listOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ", "TOTAL")

/** The rows of one year's sheet. All lines are zero, except those in [cells], which are given by key and column. */
private fun year(
    year: Int, cells: Map<String, Map<Char, String?>> = emptyMap(), title: String = "ARRECADAÇÃO DAS RECEITAS FEDERAIS", unit: String = "UNIDADE: R\$ MILHÕES",
    prices: String = "(A PREÇOS CORRENTES)", period: String = "PERÍODO: $year", months: List<String> = MONTHS, label: (RfbLine) -> String = { "  ${it.label} " }, extra: String = "",
): String {
    val head = listOf(title, period, prices, unit).mapIndexed { i, it -> """<row r="${i + 2}">${text("A${i + 2}", it)}</row>""" }.joinToString("")
    val header = """<row r="6">${text("A6", "RECEITAS")}${months.mapIndexed { i, month -> text("${COLUMNS[i]}6", month) }.joinToString("")}</row>"""
    return head + header + RFB_LINES.withIndex().joinToString("") { (i, line) ->
        val row = i + 7
        val values = COLUMNS.map { column ->
            val value = cells[line.key].orEmpty().let { if (column in it) it[column] else "0" }
            when {
                value == null -> """<c r="$column$row" s="2"/>"""
                value.toBigDecimalOrNull() == null -> text("$column$row", value)
                else -> number("$column$row", value)
            }
        }
        """<row r="$row">${text("A$row", label(line))}${values.joinToString("")}</row>"""
    } + extra
}

/** Several sheets, made from the one-sheet workbook of the other tests. */
private fun book(vararg sheets: Pair<String, String>): ByteArray {
    val parts = linkedMapOf<String, String>()
    ZipInputStream(ByteArrayInputStream(sheetWorkbook(sheets[0].first, sheets[0].second))).use { zip ->
        generateSequence { zip.nextEntry }.forEach { parts[it.name] = zip.readBytes().decodeToString() }
    }
    sheets.drop(1).forEachIndexed { i, (name, rows) ->
        val n = i + 2
        parts["xl/worksheets/sheet$n.xml"] = parts.getValue("xl/worksheets/sheet1.xml").replace(Regex("<sheetData>.*</sheetData>", RegexOption.DOT_MATCHES_ALL)) { "<sheetData>$rows</sheetData>" }
        parts.computeIfPresent("xl/workbook.xml") { _, xml -> xml.replace("</sheets>", """<sheet name="$name" sheetId="$n" r:id="sheet$n"/></sheets>""") }
        parts.computeIfPresent("xl/_rels/workbook.xml.rels") { _, xml ->
            xml.replace("</Relationships>", """<Relationship Id="sheet$n" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$n.xml"/></Relationships>""")
        }
    }
    return ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> parts.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()) } }
    }.toByteArray()
}

/** A July whose parts add up: Cofins and CSLL are both split into financial and other companies. */
private val JULY = mapOf(
    "cofins" to mapOf('H' to "775.85832400000004"), "cofins-other" to mapOf('H' to "775.85832400000004"),
    "csll" to mapOf('H' to "30"), "csll-financial" to mapOf('H' to "10"), "csll-other" to mapOf('H' to "20"),
    "subtotal" to mapOf('H' to "805.85832400000004"), "administered-by-rfb" to mapOf('H' to "805.85832400000004"),
    "administered-by-others" to mapOf('H' to "-5"), "total" to mapOf('G' to "99", 'H' to "800.85832400000004", 'N' to "899"),
)

class RfbHistoryServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<RfbHistoryService>().single()
    override val need = SyncNeed("rfb-collection", "rfb-collection-history", listOf("rfb-collection-total"), LocalDate.parse("1994-07-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")

    override fun answer(request: SourceRequest) = book("1994" to year(1994, JULY), "1995" to year(1995))

    private fun read(bytes: ByteArray) =
        service.interpret(listOf(Artifact(Retrieval("r", "rfb-collection", "rfb-collection-history", retrievedAt, service.plan(need).single().requests.single().uri.toString(), "h"), bytes)))

    @Test
    fun `asks for the one workbook, for every line, whatever part of the history is wanted`() {
        val group = service.plan(need.copy(from = LocalDate.parse("2025-11-01"))).single()
        assertEquals(38, group.seriesIds.size)
        assertEquals(
            "https://www.gov.br/receitafederal/pt-br/acesso-a-informacao/dados-abertos/receitadata/arrecadacao/serie-historica/arrecadacao-das-receitas-federais-1994-a-2025.xlsx/@@download/file",
            group.requests.single().uri.toString(),
        )
    }

    @Test
    fun `joins the years, keeps values as stored, and starts with the real`() {
        val result = read(book("1994" to year(1994, JULY), "1995" to year(1995, mapOf("itr" to mapOf('C' to "-3.2714643400000014")) + listOf("subtotal", "administered-by-rfb", "total").associateWith { mapOf('C' to "-3.2714643400000014") })))
        assertEquals(emptyList(), result.problems)
        assertEquals(38 * 18, result.candidates.size)
        val total = result.candidates.filter { it.seriesId == "rfb-collection-total" }
        assertEquals((7..12).map { "1994-%02d-01".format(it) } + (1..12).map { "1995-%02d-01".format(it) }, total.map { it.period.start.toString() })
        assertEquals("800.85832400000004", total.first().value!!.toPlainString())
        assertEquals("1994!H44", total.first().evidence.single().locator)
        assertEquals("1994-07-31", total.first().period.end.toString())
        val itr = result.candidates.single { it.seriesId == "rfb-collection-itr" && it.period.start.toString() == "1995-02-01" }
        assertEquals("-3.2714643400000014" to "1995!C26", itr.value!!.toPlainString() to itr.evidence.single().locator)
        assertEquals(LocalDate.parse("1994-07-01") to LocalDate.parse("1995-12-01"), result.covers.single { it.seriesId == "rfb-collection-total" }.let { it.from to it.to })
    }

    @Test
    fun `tells lines with the same name apart by the tax above them`() {
        val july = read(answer(service.plan(need).single().requests.single())).candidates.filter { it.period.start.toString() == "1994-07-01" }.associate { it.seriesId.removePrefix("rfb-collection-") to it.value!!.toPlainString() }
        assertEquals(listOf("0", "775.85832400000004", "10", "20", "0"), listOf("cofins-financial", "cofins-other", "csll-financial", "csll-other", "pis-pasep-other").map(july::get))
    }

    @Test
    fun `an empty cell is no value, and a dash is not read as zero`() {
        val result = read(book("1994" to year(1994, mapOf("fundaf" to mapOf('I' to null, 'M' to null), "pss" to mapOf('J' to "-")))))
        val fundaf = result.candidates.filter { it.seriesId == "rfb-collection-fundaf" }
        assertEquals(listOf(7, 9, 10, 11), fundaf.map { it.period.start.monthValue })
        assertEquals(LocalDate.parse("1994-11-01"), result.covers.single { it.seriesId == "rfb-collection-fundaf" }.to)
        assertEquals(5, result.candidates.count { it.seriesId == "rfb-collection-pss" })
        val dash = result.problems.single()
        assertEquals(listOf("rfb-collection.value", "rfb-collection-pss", LocalDate.parse("1994-09-01"), "1994!J38"), listOf(dash.ruleId, dash.seriesId, dash.periodStart, dash.evidence.single().locator))
    }

    @Test
    fun `a line renamed in one year is not read there, claims no coverage, and the others are read`() {
        val result = read(book("1994" to year(1994), "1995" to year(1995, label = { if (it.key == "iof") "IOF" else it.label })))
        assertEquals(listOf("rfb-collection.line" to "rfb-collection-iof", "rfb-collection.unknown-line" to null), result.problems.map { it.ruleId to it.seriesId })
        assertEquals(6, result.candidates.count { it.seriesId == "rfb-collection-iof" })
        assertEquals(0, result.covers.count { it.seriesId == "rfb-collection-iof" })
        assertEquals(18, result.candidates.count { it.seriesId == "rfb-collection-itr" })
    }

    @Test
    fun `reports what it does not read, but not a footnote`() {
        val extra = """<row r="46">${text("A46", "(*) Uma nota.")}</row><row r="47">${text("A47", "NOVO IMPOSTO")}${number("B47", "1")}</row>"""
        val result = read(book("1994" to year(1994, extra = extra), "Notas" to """<row r="1">${text("A1", "x")}</row>"""))
        assertEquals(listOf("rfb-collection.unknown-sheet", "rfb-collection.unknown-line"), result.problems.map { it.ruleId })
        assertEquals(setOf(Severity.WARNING), result.problems.map { it.severity }.toSet())
        assertEquals(38 * 6, result.candidates.size)
    }

    @Test
    fun `reports a total that is not the sum of its parts`() {
        val problem = read(book("1994" to year(1994, JULY + mapOf("csll-other" to mapOf('H' to "21"))))).problems.single()
        assertEquals(listOf("rfb-collection.identity", Severity.WARNING, "rfb-collection-csll", LocalDate.parse("1994-07-01")), listOf(problem.ruleId, problem.severity, problem.seriesId, problem.periodStart))
    }

    @Test
    fun `refuses another title, year, unit, prices or header, a missing year, and what is no workbook`() {
        val good = "1994" to year(1994)
        listOf(
            book(good, "1995" to year(1995, title = "ARRECADAÇÃO DAS RECEITAS ADMINISTRADAS PELA RFB")), book(good, "1995" to year(1995, period = "PERÍODO: 1996")),
            book(good, "1995" to year(1995, unit = "UNIDADE: R\$ MIL")), book(good, "1995" to year(1995, prices = "(A PREÇOS DE NOV/26 - IPCA)")),
            book(good, "1995" to year(1995, months = MONTHS.toMutableList().also { it[0] = "FEV"; it[1] = "JAN" })),
            book(good, "1996" to year(1996)), book("1995" to year(1995)), "<html>".toByteArray(),
        ).forEach {
            val result = read(it)
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertEquals("rfb-collection.layout" to Severity.ERROR, result.problems.single().let { p -> p.ruleId to p.severity })
        }
    }

    @Test
    fun `expects a year's months early in the next year`() {
        val policy = service.datasets.single().series.first().publication
        val expected = policy.expectationFor(ReferencePeriod.month(YearMonth.of(2025, 1))) as PublicationExpectation.Between
        assertEquals("2026-02-01T03:00:00Z" to "2026-06-01T03:00:00Z", expected.earliest.toString() to expected.latest.toString())
    }

    /** The whole file as served on 2026-12-30. The expected values were read from its XML with another program. */
    @Test
    fun `reads the real workbook`() {
        val result = read(checkNotNull(javaClass.getResource("/recorded/rfb-collection-1994-2025.xlsx")).readBytes())
        assertEquals(emptyList(), result.problems)
        assertEquals(38 * (6 + 31 * 12), result.candidates.size)
        assertEquals(setOf("1994-07-01" to "2025-12-01"), result.covers.map { "${it.from}" to "${it.to}" }.toSet())
        val values = result.candidates.associate { it.evidence.single().locator to (it.seriesId.removePrefix("rfb-collection-") to it.value!!.toPlainString()) }
        assertEquals("import-tax" to "215.50857199999999", values["1994!H7"])
        assertEquals("export-tax" to "-2.2791035449590007", values["2005!K8"])
        assertEquals("cofins-financial" to "82.725795000000005", values["1999!F28"])
        assertEquals("cide-fuels" to "60.772734", values["2002!B36"])
        assertEquals("cofins-other" to "38073.769750890009", values["2025!M29"])
        assertEquals("total" to "226752.69139645991", values["2025!L44"])
        assertEquals("social-security" to "2278.9650000000001", values["1995!B41"])
    }
}
