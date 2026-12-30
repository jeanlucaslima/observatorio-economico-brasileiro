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

private const val CTB_FILE = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/28024"

/** The links of the publication's page as it was on 2026-12-30. */
private const val CTB_PAGE = """<a target="_blank" class="download" href="https://thot-arquivos.tesouro.gov.br/publicacao/54334">Download</a>
<a href="$CTB_FILE" title="Base CTB GG.xlsx">Base CTB GG.xlsx</a>
<a class="tooltip-toggle" aria-label="Download" href="$CTB_FILE" title="Base CTB GG.xlsx"><i></i></a>"""

/** Values of 2024 and 2025 as the workbook of the 2025 bulletin stores them. */
private val AMOUNTS = listOf(
    listOf("3794740.4365836945", "4127231.5924629066"), listOf("2513702.5191775002", "2750941.1042154902"),
    listOf("998835.28224040999", "1067625.7849584501"), listOf("282202.63516578462", "308664.70328896627"),
)
private val FRACTIONS = listOf(
    listOf("0.32215464604529565", "0.32399499225131828"), listOf("0.21340087915415845", "0.21595375054111193"),
    listOf("8.4796162526837235E-2", "8.3810515638765792E-2"), listOf("2.3957604364299955E-2", "2.4230726071440559E-2"),
)

private fun ctbWorkbook(
    amounts: List<List<String>> = AMOUNTS, fractions: List<List<String>> = FRACTIONS, years: List<String> = listOf("2024", "2025"), unit: String = "R\$ Milhões - Valores Correntes e % do PIB",
    labels: List<String> = CTB_LEVELS.map { it.label },
): ByteArray {
    fun row(index: Int, label: String, values: List<String>) = """<row r="$index">${text("A$index", label)}${values.mapIndexed { i, v -> number("${"BC"[i]}$index", v) }.joinToString("")}</row>"""
    val rows = """<row r="1">${text("A1", "Tabela 1. Carga Tributária Bruta total do Governo Geral por esfera de governo - Brasil - Série Histórica - Anual")}</row>""" +
        """<row r="2">${text("A2", unit)}</row>""" + row(4, "Esfera de governo", years) +
        amounts.mapIndexed { i, v -> row(5 + i, labels[i], v) }.joinToString("") + fractions.mapIndexed { i, v -> row(9 + i, labels[i], v) }.joinToString("") +
        row(13, "PIB", listOf("11779251", "12738566")) + row(18, "Governo Central", listOf("2513702.5191775002", "2750941.1042154902"))
    return sheetWorkbook("Tabela 1", rows)
}

class CtbServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<CtbService>().single()
    override val need = SyncNeed("stn-ctb", "stn-ctb-publication", listOf("stn-ctb-general-government"), LocalDate.parse("2010-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var book = ctbWorkbook()

    override fun answer(request: SourceRequest) = if (request.uri.toString() == CTB_FILE) book else CTB_PAGE.toByteArray()

    private fun read() = service.interpret(fetch(service.plan(need).single()))

    @Test
    fun `reads amounts and fractions of GDP by level and year, exactly as stored`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(16, result.candidates.size)
        fun value(series: String, year: Int) = result.candidates.single { it.seriesId == series && it.period.start.year == year }
        assertEquals("4127231.5924629066", value("stn-ctb-general-government", 2025).value!!.toPlainString())
        assertEquals("0.083810515638765792", value("stn-ctb-state-governments-gdp", 2025).value!!.toPlainString())
        assertEquals("Tabela 1!C11", value("stn-ctb-state-governments-gdp", 2025).evidence.single().locator)
        assertEquals(LocalDate.parse("2024-01-01") to LocalDate.parse("2024-12-31"), value("stn-ctb-central-government", 2024).period.let { it.start to it.end })
        assertEquals(LocalDate.parse("2025-01-01"), result.covers.single { it.seriesId == "stn-ctb-municipal-governments" }.to)
    }

    @Test
    fun `refuses blocks in another order, other labels, a gap in the years or another unit`() {
        listOf(
            ctbWorkbook(amounts = FRACTIONS, fractions = AMOUNTS), ctbWorkbook(labels = listOf("Governo Geral", "Governo Federal", "Governos Estaduais", "Governos Municipais")),
            ctbWorkbook(years = listOf("2023", "2025")), ctbWorkbook(unit = "R\$ Milhões - Valores Constantes"),
        ).forEach {
            book = it
            val result = read()
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertEquals(Severity.ERROR, result.problems.single().severity)
        }
    }

    @Test
    fun `reports levels that do not add up`() {
        book = ctbWorkbook(amounts = AMOUNTS.mapIndexed { i, v -> if (i == 3) listOf("282202.63516578462", "308764.70328896627") else v }, fractions = FRACTIONS.mapIndexed { i, v -> if (i == 3) listOf(v[0], "0.024238576") else v })
        assertEquals(listOf("stn-ctb.identity", "stn-ctb.identity"), read().problems.map { it.ruleId })
    }
}
