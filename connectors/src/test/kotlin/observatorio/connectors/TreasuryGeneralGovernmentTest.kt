package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Severity
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val GFS_FILE = "https://thot-arquivos.tesouro.gov.br/publicacao/40185"
private const val STATES_FILE = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/29360"
private const val MUNICIPAL_FILE = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/29361"
private const val COFOG_FILE = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/27169"

private const val GFS_PAGE = """<a target="_blank" class="download" href="$GFS_FILE"><i></i>Download</a>
<a href="https://thot-arquivos.tesouro.gov.br/publicacao-anexo/29359" title="demonstrativos-governo-central-orcamentario.xlsx">x</a>
<a href="$STATES_FILE" title="demonstrativos-governos-estaduais.xlsx">x</a><a class="t" href="$STATES_FILE" title="demonstrativos-governos-estaduais.xlsx">x</a>
<a href="$MUNICIPAL_FILE" title="demonstrativos-governos-municipais.xlsx">x</a>"""

private const val COFOG_PAGE = """<a class="download" href="https://thot-arquivos.tesouro.gov.br/publicacao/53401">Download</a>
<a href="$COFOG_FILE" title="COFOG GG.xlsx">COFOG GG.xlsx</a><a class="t" href="$COFOG_FILE" title="COFOG GG.xlsx"><i></i></a>"""

/** Synthetic amounts, in the order of [GFS_LINES], that satisfy the statement's identities. They claim nothing about Brazil. */
private val SYNTHETIC = mapOf(
    "revenue" to "100", "taxes" to "60", "social-contributions" to "25", "transfers" to "5", "other-revenue" to "10",
    "expenditure" to "130", "expense" to "120", "compensation" to "40", "goods-services" to "20", "interest" to "30",
    "social-benefits" to "25", "net-investment" to "10", "net-lending" to "-30", "primary-net-lending" to "-5.5", "net-operating-balance" to "-20",
)

private fun column(index: Int) = Xlsx.columnLetters(index)

private fun row(index: Int, vararg cells: String) = """<row r="$index">${cells.joinToString("")}</row>"""

/** Code in column A, as a number when it is one, and label in column B with a footnote mark. */
private fun statement(first: Int, columns: List<Int>, label: (GfsLine) -> String, value: (GfsLine) -> String) = GFS_LINES.mapIndexed { i, line ->
    val at = first + i
    val code = if (line.code.toIntOrNull() != null) number("A$at", line.code) else text("A$at", line.code)
    row(at, code, text("B$at", label(line) + if (line.code == "24") " 7/" else ""), *columns.map { c ->
        value(line).let { if (it == "n.d.") text("${column(c)}$at", it) else number("${column(c)}$at", it) }
    }.toTypedArray())
}.joinToString("")

private fun gfsWorkbook(
    years: List<Int> = listOf(2024, 2025), quarters: List<String> = listOf("2010-I", "2010-II"), unit: String = "R\$ Milhões - Valores Correntes ",
    states: String = "Governos Estaduais 3/", label: (GfsLine) -> String = { it.label }, values: Map<String, String> = SYNTHETIC,
    shareUnit: String = "Valores em % do PIB", shareYears: List<Int> = years, shareStates: String = states,
): ByteArray {
    fun head(title: String) = row(1, text("A1", title)) + row(2, text("A2", unit))
    val corner = text("A4", "Resultado de Operações - Governo Geral 1/")
    val starts = years.indices.map { 3 + it * 8 }
    fun bySector(head: String, years: List<Int>, states: String, value: (GfsLine) -> String) = head +
        row(4, corner, *years.mapIndexed { i, year -> number("${column(starts[i])}4", year.toString()) }.toTypedArray()) +
        row(5, *starts.flatMap { at ->
            listOf(0 to "Governo Central", 4 to states, 5 to "Governos Municipais 4/", 6 to "Coluna de Consolidação 2/", 7 to "Governo Geral 5/")
                .map { (offset, name) -> text("${column(at + offset)}5", name) }
        }.toTypedArray()) +
        row(6, *starts.map { text("${column(it + 3)}6", "Governo Central") }.toTypedArray()) +
        statement(7, starts.flatMap { at -> (0..7).map { at + it } }, label, value)
    val yearly = bySector(head("Tabela 2.1. Demonstrativo de Operações do Governo Geral por esfera de governo - Brasil - Anual"), years, states) { values.getValue(it.key) }
    // The same synthetic amounts over a GDP of 1000.
    val shares = bySector(
        row(1, text("A1", "Tabela 2.1.a. Demonstrativo de Operações do Governo Geral por esfera de governo - Brasil - Anual")) + row(2, text("A2", shareUnit)),
        shareYears, shareStates,
    ) { line -> values.getValue(line.key).let { if (it == "n.d.") it else it.toBigDecimal().movePointLeft(3).toPlainString() } }
    val columns = quarters.indices.map { 3 + it }
    val quarterly = head("Tabela 1.2. Demonstrativo de Operações do Governo Geral - Brasil - Série Histórica - Trimestral") +
        row(4, corner, *quarters.mapIndexed { i, quarter -> text("${column(columns[i])}4", quarter) }.toTypedArray()) +
        statement(5, columns, label) { values.getValue(it.key) }
    return sheetsWorkbook(mapOf("2.1" to yearly, "2.1.a" to shares, "1.2" to quarterly))
}

private fun levelWorkbook(heading: String, quarters: List<String> = listOf("2010-I", "2010-II"), values: Map<String, String> = SYNTHETIC): ByteArray {
    val columns = quarters.indices.map { 3 + it }
    val rows = row(1, text("A1", "Tabela 1.1. Demonstrativo de Operações dos $heading - Brasil - Série Histórica - Trimestral")) +
        row(2, text("A2", "R\$ Milhões - Valores Correntes ")) +
        row(4, text("A4", "Resultado de Operações - $heading 1/"), *quarters.mapIndexed { i, quarter -> text("${column(columns[i])}4", quarter) }.toTypedArray()) +
        statement(5, columns, { it.label }) { values.getValue(it.key) }
    return sheetWorkbook("1.1", rows)
}

private fun cofogWorkbook(total: String = "55", years: List<Int> = listOf(2010, 2011), sector: String = "Governo Geral 2/"): ByteArray {
    val rows = row(1, text("A1", "Tabela 1.5. Despesa por função de governo1/ - Governo Geral - Brasil - Anual")) +
        row(2, text("A2", "R\$ Milhões - Valores Correntes ")) +
        row(4, text("A4", sector), *years.mapIndexed { i, year -> number("${column(3 + i)}4", year.toString()) }.toTypedArray()) +
        COFOG_FUNCTIONS.mapIndexed { i, function ->
            val at = 5 + i
            val value = if (i == 0) total else i.toString()
            row(at, number("A$at", function.code), text("B$at", function.label + if (i == 0) "3/" else ""), number("C$at", value), number("D$at", value))
        }.joinToString("")
    return sheetWorkbook("1.5", rows)
}

private fun gfsNeed(dataset: String, series: String) =
    SyncNeed(dataset, "$dataset-publication", listOf(series), LocalDate.parse("2010-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))

class GfsServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<GfsService>().single()
    override val need = gfsNeed("stn-efgg", "stn-gfs-revenue-general-government")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var book = gfsWorkbook()
    private var page = GFS_PAGE
    private var states = levelWorkbook("Governos Estaduais")
    private var municipal = levelWorkbook("Governos Municipais")

    override fun answer(request: SourceRequest) = when (request.uri.toString()) {
        GFS_FILE -> book
        STATES_FILE -> states
        MUNICIPAL_FILE -> municipal
        else -> page.toByteArray()
    }

    private fun read() = service.interpret(fetch(service.plan(need).single()))

    @Test
    fun `reads the yearly statement by sector, its shares of GDP and the quarterly ones`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        // Two years of four sectors, without the consolidated transfers, in reais and over GDP, and two quarters of three.
        assertEquals(2 * 2 * (4 * 15 - 1) + 2 * (14 + 2 * 15), result.candidates.size)
        fun value(series: String, start: String) = result.candidates.single { it.seriesId == series && it.period.start.toString() == start }
        // 2025's block starts at column K: central government at N, states O, municipalities P, general government R.
        assertEquals("2.1!N7", value("stn-gfs-revenue-central-government", "2025-01-01").evidence.single().locator)
        assertEquals("2.1!O7", value("stn-gfs-revenue-state-governments", "2025-01-01").evidence.single().locator)
        assertEquals("2.1!R7", value("stn-gfs-revenue-general-government", "2025-01-01").evidence.single().locator)
        val share = value("stn-gfs-revenue-general-government-gdp", "2025-01-01")
        assertEquals("0.100" to "2.1.a!R7", share.value!!.toPlainString() to share.evidence.single().locator)
        val municipalQuarter = value("stn-gfs-transfers-municipal-governments-quarterly", "2010-04-01")
        assertEquals("1.1!D8", municipalQuarter.evidence.single().locator)
        val quarter = value("stn-gfs-primary-net-lending-general-government-quarterly", "2010-04-01")
        assertEquals("-5.5" to "1.2!D18", quarter.value!!.toPlainString() to quarter.evidence.single().locator)
        assertEquals(LocalDate.parse("2010-06-30"), quarter.period.end)
        assertEquals(LocalDate.parse("2025-01-01"), result.covers.single { it.seriesId == "stn-gfs-interest-municipal-governments" }.to)
    }

    @Test
    fun `refuses another unit, other sectors, a gap in the periods or a renamed line`() {
        listOf(
            gfsWorkbook(unit = "Valores em % do PIB"), gfsWorkbook(states = "Governos Regionais"), gfsWorkbook(years = listOf(2023, 2025)),
            gfsWorkbook(quarters = listOf("2010-I", "2010-III")), gfsWorkbook(label = { if (it.key == "expense") "Despesa" else it.label }),
            gfsWorkbook(shareUnit = "R\$ Milhões - Valores Correntes"), gfsWorkbook(shareYears = listOf(2023, 2024)),
            gfsWorkbook(shareStates = "Governos Regionais"),
        ).forEach {
            book = it
            val result = read()
            // The attachments are read all the same.
            assertEquals(2 * 2 * 15, result.candidates.size)
            assertEquals(true, result.candidates.all { c -> c.evidence.single().locator!!.startsWith("1.1!") })
            assertEquals(Severity.ERROR to "stn-gfs.layout", result.problems.single().let { it.severity to it.ruleId })
        }
    }

    @Test
    fun `an attachment of another level or not linked is reported and the rest is read`() {
        states = levelWorkbook("Governos Municipais")
        val other = read()
        assertEquals("stn-gfs.layout", other.problems.single().ruleId)
        assertEquals(0, other.candidates.count { it.seriesId.endsWith("state-governments-quarterly") })
        assertEquals(30, other.candidates.count { it.seriesId.endsWith("municipal-governments-quarterly") })
        states = levelWorkbook("Governos Estaduais")
        page = GFS_PAGE.replace("governos-municipais", "outro")
        val missing = read()
        assertEquals("stn-gfs.workbook", missing.problems.single().ruleId)
        assertEquals(0, missing.candidates.count { it.seriesId.endsWith("municipal-governments-quarterly") })
        assertEquals(30, missing.candidates.count { it.seriesId.endsWith("state-governments-quarterly") })
    }

    @Test
    fun `a value the source says it does not have is no value, and a broken identity is reported`() {
        book = gfsWorkbook(values = SYNTHETIC + ("goods-services" to "n.d."))
        states = levelWorkbook("Governos Estaduais", values = SYNTHETIC + ("goods-services" to "n.d."))
        municipal = levelWorkbook("Governos Municipais", values = SYNTHETIC + ("goods-services" to "n.d."))
        val without = read()
        assertEquals(emptyList(), without.problems)
        assertEquals(0, without.candidates.count { "goods-services" in it.seriesId })
        book = gfsWorkbook(values = SYNTHETIC + ("expense" to "121"))
        assertEquals(setOf("stn-gfs.identity" to Severity.WARNING), read().problems.map { it.ruleId to it.severity }.toSet())
    }

    @Test
    fun `reads nothing when the page links no workbook or two`() {
        listOf("<html></html>", GFS_PAGE + """<a href="https://thot-arquivos.tesouro.gov.br/publicacao/1">x</a>""").forEach {
            page = it
            val result = read()
            assertEquals(0 to "stn-gfs.workbook", result.candidates.size to result.problems.single().ruleId)
        }
    }
}

class CofogServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<CofogService>().single()
    override val need = gfsNeed("stn-cofog-gg", "stn-gfs-function-total-general-government")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var book = cofogWorkbook()

    override fun answer(request: SourceRequest) = if (request.uri.toString() == COFOG_FILE) book else COFOG_PAGE.toByteArray()

    private fun read() = service.interpret(fetch(service.plan(need).single()))

    @Test
    fun `reads the total and the ten functions by year`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(22, result.candidates.size)
        val health = result.candidates.single { it.seriesId == "stn-gfs-function-health-general-government" && it.period.start.year == 2011 }
        assertEquals("7" to "1.5!D12", health.value!!.toPlainString() to health.evidence.single().locator)
    }

    @Test
    fun `reports functions that do not add up and refuses another sector or other years`() {
        book = cofogWorkbook(total = "56")
        assertEquals(listOf("stn-cofog-gg.identity", "stn-cofog-gg.identity"), read().problems.map { it.ruleId })
        listOf(cofogWorkbook(sector = "Governo Central 2/"), cofogWorkbook(years = listOf(2011, 2012))).forEach {
            book = it
            val result = read()
            assertEquals(0 to "stn-cofog-gg.layout", result.candidates.size to result.problems.single().ruleId)
        }
    }
}
