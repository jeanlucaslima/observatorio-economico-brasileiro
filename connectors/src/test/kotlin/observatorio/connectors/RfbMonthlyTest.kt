package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val REPORTS = "https://www.gov.br/receitafederal/pt-br/centrais-de-conteudo/publicacoes/relatorios/arrecadacao-federal"
private val HEADER = listOf(
    "MÊS", "I. Renda", "IPI\n(Exceto\nIPI-Vinculado)", "I. Importação\ne\nIPI-Vinculado", "Contribuições\n(*)", "Receita\nPrevidenciária", "Outros",
    "Receitas\nAdministradas\npela RFB", "Receitas Administradas por Outros Órgãos", "Total\nGeral\n(**)",
)
private val NAMES = listOf("JANEIRO", "FEVEREIRO", "MARÇO", "ABRIL", "MAIO", "JUNHO", "JULHO", "AGOSTO", "SETEMBRO", "OUTUBRO", "NOVEMBRO", "DEZEMBRO")
private val SHORT = listOf("JAN", "FEV", "MAR", "ABR", "MAIO", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")

/** The links of a year's page as they were on 2026-12-30, each report followed by its annex, without the rest of the page. */
private fun page(vararg reports: String, year: Int = 2026) = """<html><body><a href="$REPORTS/$year">$year</a><a href="https://www.gov.br/receitafederal/pt-br/acesso-a-informacao/licitacoes-e-contratos/anexos">Anexos</a>""" +
    reports.joinToString("") { """<a href="$REPORTS/$year/$it.pdf/view" class="state-published" title="">Análise</a> <a href="$REPORTS/$year/$it-anexo.xlsx/view" class="state-published" title="">Análise - Anexo</a>""" } +
    """<a href="$REPORTS/$year?b_start:int=20">2</a></body></html>"""

/** The table by month from January 2025 to [end], as the annex lays it out. Each value is 1, RFB 6 and the total 7, except [cells]. */
private fun annex(
    end: YearMonth = YearMonth.of(2026, 5), cells: Map<String, String?> = emptyMap(), sheet: String = "Tabela III", unit: String = "UNIDADE: R\$ MILHÕES", prices: String = "(A PREÇOS CORRENTES)",
    header: List<String> = HEADER, relabel: Map<Int, String> = emptyMap(), extra: String = "",
): ByteArray {
    val rows = StringBuilder()
    listOf(sheet.uppercase(), "ARRECADAÇÃO DAS RECEITAS FEDERAIS", "PERÍODO: JANEIRO DE 2025 A ${NAMES[end.monthValue - 1]} DE ${end.year}", prices, unit)
        .forEachIndexed { i, it -> rows.append("""<row r="${i + 2}">${text("A${i + 2}", it)}</row>""") }
    rows.append("""<row r="7">${header.mapIndexed { i, it -> text("${"ABCDEFGHIJ"[i]}7", it) }.joinToString("")}</row>""")
    var at = 8
    fun row(label: String) {
        val values = "BCDEFGHIJ".map { column ->
            val ref = "$column$at"
            val value = if (ref in cells) cells[ref] else when (column) { 'H' -> "6"; 'J' -> "7"; else -> "1" }
            if (value == null) """<c r="$ref" s="2"/>""" else if (value.toBigDecimalOrNull() == null) text(ref, value) else number(ref, value)
        }
        rows.append("""<row r="$at">${text("A$at", relabel[at] ?: label)}${values.joinToString("")}</row>""")
        at++
    }
    generateSequence(YearMonth.of(2025, 1)) { it.plusMonths(1) }.takeWhile { it <= end }.forEach {
        val short = SHORT[it.monthValue - 1]
        row(if (it == end && it.monthValue == 1) "$short\n${it.year}" else short)
        if (it.monthValue == 12 || it == end && it.monthValue > 1) row("JAN-$short\n${it.year}")
    }
    rows.append("""<row r="$at">${text("A$at", "(*) CPMF, COFINS, PIS/PASEP, CSLL e  CIDE-COMBUSTÍVEIS.")}</row>$extra""")
    return sheetWorkbook(sheet, rows.toString())
}

class RfbMonthlyServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<RfbMonthlyService>().single()
    override val need = SyncNeed("rfb-collection", "rfb-collection-monthly", listOf("rfb-collection-monthly-total"), LocalDate.parse("2021-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")
    private var html = page("analise-mensal-mai-2026", "analise-mensal-abr-2026")

    override fun answer(request: SourceRequest) = if (request.uri.path.endsWith("/@@download/file")) annex() else html.toByteArray()

    private fun artifact(bytes: ByteArray, status: Int = 200) = Artifact(Retrieval("r", "rfb-collection", "rfb-collection-monthly", retrievedAt, "$REPORTS/2026", "h", httpStatus = status), bytes)

    private fun read(bytes: ByteArray, status: Int = 200): Interpretation = service.interpret(listOf(artifact(bytes, status)))

    private fun followed(html: String) = service.followUps(artifact(html.toByteArray())).map { it.uri.toString() }

    private fun refused(result: Interpretation, rule: String): String {
        assertEquals(0 to 0, result.candidates.size to result.covers.size)
        return result.problems.single().also { assertEquals(rule to Severity.ERROR, it.ruleId to it.severity) }.message
    }

    @Test
    fun `asks the page of the year the need ends in, then its newest annex`() {
        val group = service.plan(need).single()
        assertEquals(RFB_MONTHLY_COLUMNS.map { it.seriesId }, group.seriesIds)
        assertEquals(listOf("$REPORTS/2026", "$REPORTS/2026/analise-mensal-mai-2026-anexo.xlsx/@@download/file"), fetch(group).map { it.retrieval.requestUrl })
        assertEquals("$REPORTS/2025", service.plan(need.copy(to = LocalDate.parse("2025-12-31"))).single().requests.single().uri.toString())
    }

    @Test
    fun `reads the ways the names have been typed`() {
        assertEquals(
            listOf("$REPORTS/2025/analisemensal-dez-2025-anexo.xlsx/@@download/file"),
            followed(page("analisemensal-dez-2025", "analise-mensal-nov2025", "analise-mensal-out-2025", year = 2025)),
        )
    }

    @Test
    fun `follows nothing when the newest annex cannot be told, and says why`() {
        mapOf(
            page("analise-mensal-dezembro-2026", "analise-mensal-nov-2026") to "names no month", page("analise-mensal-dez-2025", "analise-mensal-nov-2026") to "folder of 2026",
            page("analise-mensal-abr-2026", "analise-mensal-mai-2026") to "newest first", page("analise-mensal-nov-2026", "analise-mensal-nov2026") to "newest first",
        ).forEach { (html, reason) ->
            assertEquals(emptyList(), followed(html))
            assertContains(refused(read(html.toByteArray()), "rfb-collection-monthly.annex"), reason)
        }
    }

    @Test
    fun `early in a year the page is missing or lists no annex, and that is said`() {
        assertEquals(setOf(200, 404), service.plan(need.copy(to = LocalDate.parse("2027-01-10"))).single().requests.single().answers)
        val missing = """{"error_type": "NotFound"}""".toByteArray()
        assertEquals(emptyList(), service.followUps(artifact(missing, 404)))
        assertContains(refused(read(missing, 404), "rfb-collection-monthly.annex"), "no page of reports")
        assertEquals(emptyList(), followed(page(year = 2027)))
        assertContains(refused(read(page(year = 2027).toByteArray()), "rfb-collection-monthly.annex"), "lists no annex")
    }

    @Test
    fun `reads every month of the table, exactly as stored, and leaves out the years' totals`() {
        val result = read(annex(cells = mapOf("H24" to "285027.91386284999", "I24" to "16136.470480139998", "J24" to "301164.38434299", "B20" to "999")))
        assertEquals(emptyList(), result.problems)
        assertEquals(5 * 17, result.candidates.size)
        val total = result.candidates.filter { it.seriesId == "rfb-collection-monthly-total" }
        assertEquals((1..12).map { YearMonth.of(2025, it) } + (1..5).map { YearMonth.of(2026, it) }, total.map { YearMonth.from(it.period.start) })
        val april = total.single { it.period.start.toString() == "2026-04-01" }
        assertEquals(listOf("301164.38434299", "Tabela III!J24", "2026-04-30"), listOf(april.value!!.toPlainString(), april.evidence.single().locator, april.period.end.toString()))
        assertEquals(LocalDate.parse("2025-01-01") to LocalDate.parse("2026-05-01"), result.covers.first().let { it.from to it.to })
    }

    @Test
    fun `finds the table under its January number, where the last row names its year`() {
        val result = read(annex(end = YearMonth.of(2026, 1), sheet = "Tabela II"))
        assertEquals(emptyList(), result.problems)
        assertEquals(5 * 13, result.candidates.size)
        assertEquals("Tabela II!J21", result.candidates.last().evidence.single().locator)
    }

    @Test
    fun `an empty cell is no value, a dash is not zero, and a total that does not add up is reported`() {
        val result = read(annex(cells = mapOf("F25" to null, "B8" to "-", "J9" to "8")))
        assertEquals(16, result.candidates.count { it.seriesId == "rfb-collection-monthly-social-security" })
        assertEquals(LocalDate.parse("2026-04-01"), result.covers.single { it.seriesId == "rfb-collection-monthly-social-security" }.to)
        assertEquals(
            listOf(Triple("rfb-collection-monthly.value", "rfb-collection-monthly-income-tax", LocalDate.parse("2025-01-01")), Triple("rfb-collection-monthly.identity", "rfb-collection-monthly-total", LocalDate.parse("2025-02-01"))),
            result.problems.map { Triple(it.ruleId, it.seriesId, it.periodStart) },
        )
    }

    @Test
    fun `refuses another unit, prices, header, row or end, and what is no workbook`() {
        listOf(
            annex(unit = "UNIDADE: R\$ MIL"), annex(prices = "(A PREÇOS DE NOVEMBRO/2026 - IPCA)"), annex(header = HEADER.toMutableList().also { it[1] = "I. Renda (*)" }),
            annex(relabel = mapOf(10 to "ABR")), annex(relabel = mapOf(20 to "JAN-DEZ\n2024")), annex(extra = """<row r="40">${number("B40", "1")}</row>"""), "PK not a workbook".toByteArray(),
        ).forEach { refused(read(it), "rfb-collection-monthly.layout") }
    }

    /** The whole annex as served on 2026-12-30. The expected values were read from its XML with another program. */
    @Test
    fun `reads the real annex`() {
        val result = read(checkNotNull(javaClass.getResource("/recorded/rfb-monthly-annex-2026-11.xlsx")).readBytes())
        assertEquals(emptyList(), result.problems)
        assertEquals(5 * 71, result.candidates.size)
        assertEquals(setOf("2021-01-01" to "2026-11-01"), result.covers.map { "${it.from}" to "${it.to}" }.toSet())
        val values = result.candidates.associate { it.evidence.single().locator to Triple(it.seriesId.removePrefix("rfb-collection-monthly-"), it.period.start.toString(), it.value!!.toPlainString()) }
        assertEquals(Triple("income-tax", "2021-01-01", "66599.118175999989"), values["Tabela III!B8"])
        assertEquals(Triple("social-security", "2025-12-01", "93500.528716300003"), values["Tabela III!F71"])
        assertEquals(Triple("total", "2026-01-01", "325751.25055313995"), values["Tabela III!J73"])
        assertEquals(Triple("administered-by-rfb", "2026-11-01", "242634.27988644002"), values["Tabela III!H83"])
        assertEquals(Triple("administered-by-others", "2026-11-01", "11288.751183400002"), values["Tabela III!I83"])
        assertEquals(Triple("total", "2026-11-01", "253923.03106984001"), values["Tabela III!J83"])
    }
}
