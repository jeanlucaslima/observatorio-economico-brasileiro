package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Frequency
import observatorio.knowledge.Severity
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val WORKBOOK = "https://thot-arquivos.tesouro.gov.br/publicacao-anexo/30134"
private const val GDP = " PIB Nominal (R\$ Milhões)"
private const val TWELVE = 12

/** A sheet of a made-up workbook. [rows] pairs each label with its value in every period, or with one value per period. */
private class Made(val title: String, val unit: String, val header: List<Int>, val rows: LinkedHashMap<String, List<String?>>) {
    fun xml() = buildString {
        fun column(i: Int) = Xlsx.columnLetters(i + 2)
        append("""<row r="2">${text("A2", title)}</row><row r="3">${text("A3", unit)}</row><row r="5">${text("A5", "Discriminação")}""")
        header.forEachIndexed { i, value -> append(number("${column(i)}5", value.toString(), if (value > 3000) 1 else 0)) }
        append("</row>")
        rows.entries.forEachIndexed { i, (label, values) ->
            append("""<row r="${6 + i}">${text("A${6 + i}", label)}""")
            values.forEachIndexed { c, value -> if (value != null) append(if (value.toBigDecimalOrNull() == null) text("${column(c)}${6 + i}", value) else number("${column(c)}${6 + i}", value)) }
            append("</row>")
        }
        append("""<row r="${8 + rows.size}">${text("A${8 + rows.size}", "Obs.: Dados sujeitos à alteração.")}</row>""")
    }
}

private fun serial(month: String) = ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), YearMonth.parse(month).atDay(1)).toInt()

/**
 * The seven tables, from December 2022 to December 2023, with nothing in them but zeros. The numbers a test needs are then
 * put in place: they are made up, and only their sums matter.
 */
private fun made(): MutableMap<String, Made> {
    val months = (0L..TWELVE).map { serial(YearMonth.of(2022, 12).plusMonths(it).toString()) }
    return RTN_TABLES.associateTo(linkedMapOf()) { table ->
        val yearly = table.kind == RtnKind.YEARLY_SHARE_OF_GDP
        val header = if (yearly) listOf(2023) else months
        val labels = table.sums.map { it.whole } + table.lines.map { it.label } + if (yearly) listOf(GDP) else emptyList()
        table.sheet to Made(
            "Tabela ${table.sheet}. ${table.title.joinToString(" 1/ - Brasil - ")}", table.kind.unit + " ", header,
            labels.distinct().associateWithTo(linkedMapOf()) { header.map { "0" } },
        )
    }
}

/** All the tables of the workbook but 1.1, which RtnServiceTest covers. */
class RtnTablesTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<RtnService>().single()
    override val need = SyncNeed("stn-rtn", "stn-rtn-publication", listOf("stn-rtn-1.2-1.3.1"), LocalDate.parse("1997-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")
    private val sheets = made()

    private fun put(sheet: String, label: String, value: String?) = sheets.getValue(sheet).let { it.rows[label] = it.header.map { value } }

    override fun answer(request: SourceRequest) =
        if (request.uri.toString() == WORKBOOK) sheetsWorkbook(sheets.mapValues { it.value.xml() }) else """<a href="$WORKBOOK">serie_historica_nov26.xlsx</a>""".toByteArray()

    private fun read() = service.interpret(fetch(service.plan(need).single()))

    private fun sheetOf(series: String) = series.removePrefix("stn-rtn-").let { id -> RTN_TABLES.map { it.sheet }.filter { id.startsWith("$it-") }.maxBy { it.length } }

    @Test
    fun `describes the new series without touching those of table 1_1`() {
        val series = Portfolio().series.filter { it.datasetId == "stn-rtn" }
        assertEquals(mapOf("1.1" to 67, "1.2" to 54, "1.3" to 43, "1.4" to 10, "1.5" to 14, "1.6" to 3, "2.1-A" to 32), series.groupingBy { sheetOf(it.id) }.eachCount())
        val old = series.single { it.id == "stn-rtn-1.1-1.4.1" }
        assertEquals(listOf("1.4.1", "central-government-rtn-1.4.1", "brl-million"), listOf(old.externalCode, old.indicatorId, old.unit.code))
        val new = series.single { it.id == "stn-rtn-1.4-1" }
        assertEquals(listOf("1.4/1", "central-government-rtn-1.4-1", "brl-million"), listOf(new.externalCode, new.indicatorId, new.unit.code))
        val share = series.single { it.id == "stn-rtn-2.1-A-1" }
        assertEquals("fraction-of-gdp" to Frequency.YEARLY, share.unit.code to share.frequency)
        val indicators = Portfolio().indicators.filter { it.id.startsWith("central-government-rtn-") }
        assertEquals(indicators.size, indicators.distinctBy { it.code }.size)
        assertEquals(series.size, series.distinctBy { it.externalCode }.size)
    }

    @Test
    fun `one request for the page and one for the workbook give every table`() {
        val group = service.plan(need).single()
        assertEquals(2, fetch(group).size)
        assertEquals(RTN_TABLES.sumOf { it.lines.size }, group.seriesIds.size)
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals(group.seriesIds.toSet(), result.candidates.map { it.seriesId }.toSet())
    }

    @Test
    fun `reads a detail exactly as stored, and says where`() {
        put("1.2", "1.3.1 Arrecadação Líquida para o RGPS - Urbana", "62720.984803180007")
        put("1.2", "1.3 - Arrecadação Líquida para o RGPS", "62720.984803180007")
        val result = read()
        assertEquals(emptyList(), result.problems)
        val last = result.candidates.last { it.seriesId == "stn-rtn-1.2-1.3.1" }
        assertEquals("62720.984803180007", last.value!!.toPlainString())
        assertEquals("2023-12-01" to "2023-12-31", "${last.period.start}" to "${last.period.end}")
        assertContains(last.evidence.single().locator!!, Regex("""^1\.2!N\d+$"""))
    }

    @Test
    fun `months before a line was separated are not read, though they hold zeros`() {
        sheets["1.2"] = sheets.getValue("1.2").let { Made(it.title, it.unit, (0L..TWELVE).map { m -> serial(YearMonth.of(2000, 6).plusMonths(m).toString()) }, it.rows) }
        val result = read()
        assertEquals(emptyList(), result.problems)
        val urban = result.candidates.filter { it.seriesId == "stn-rtn-1.2-1.3.1" }
        assertEquals(LocalDate.parse("2001-01-01"), urban.first().period.start)
        assertEquals(LocalDate.parse("2001-01-01"), result.covers.single { it.seriesId == "stn-rtn-1.2-1.3.1" }.from)
        assertEquals(LocalDate.parse("2000-06-01"), result.candidates.first { it.seriesId == "stn-rtn-1.2-1.1.02.1" }.period.start)
        assertEquals(0, result.candidates.count { it.seriesId == "stn-rtn-1.2-4.4.2.1" })
    }

    @Test
    fun `a table that fails is dropped whole with a warning, and the others are read`() {
        fun Made.with(title: String = this.title, unit: String = this.unit, header: List<Int> = this.header, rows: Map<String, List<String?>> = this.rows) = Made(title, unit, header, LinkedHashMap(rows))
        val sound = made()
        val damaged = listOf<Pair<String, (Made) -> Made?>>(
            "1.2" to { null },
            "1.3" to { it.with(title = "Tabela 1.3. Investimento do Governo Central 1/ - Brasil - Anual") },
            "1.4" to { it.with(unit = "R\$ Milhões - Valores de Nov/2026 - IPCA") },
            "1.5" to { it.with(header = it.header.dropLast(1) + (it.header.last() + 31)) },
            "1.3" to { it.with(rows = it.rows - "1.1.10 Saúde") },
            "1.5" to { it.with(rows = it.rows - "1.6 Demais") },
            "2.1-A" to { it.with(rows = it.rows - GDP) },
        )
        damaged.forEach { (name, damage) ->
            sheets.clear()
            sheets += sound
            damage(sound.getValue(name))?.let { sheets[name] = it } ?: sheets.remove(name)
            val result = read()
            assertEquals(listOf("stn-rtn.layout" to Severity.WARNING), result.problems.map { it.ruleId to it.severity }, name)
            val expected = RTN_TABLES.map { it.sheet }.toSet() - name
            assertEquals(expected, result.candidates.map { sheetOf(it.seriesId) }.toSet())
            assertEquals(expected, result.covers.map { sheetOf(it.seriesId) }.toSet())
        }
    }

    @Test
    fun `parts that do not add up are reported month by month`() {
        put("1.6", "Receita Líquida Ajustada ( = 3 - 4 + 5)", "7")
        put("1.6", "3. RECEITA LÍQUIDA (1-2)", "7.04")
        assertEquals(emptyList(), read().problems)
        put("1.6", "3. RECEITA LÍQUIDA (1-2)", "7.06")
        assertEquals(List(TWELVE + 1) { "stn-rtn.identity" }, read().problems.map { it.ruleId })
    }

    @Test
    fun `a share of GDP must be the year's amount over GDP`() {
        put("1.1", "1. RECEITA TOTAL", "20")
        put("1.1", "4. DESPESA TOTAL", "20")
        put("2.1-A", GDP, "1000")
        put("2.1-A", "1. RECEITA TOTAL", "0.24")
        put("2.1-A", "4. DESPESA TOTAL", "0.24")
        val result = read()
        assertEquals(emptyList(), result.problems)
        val revenue = result.candidates.single { it.seriesId == "stn-rtn-2.1-A-1" }
        assertEquals("0.24" to "2023-12-31", revenue.value!!.toPlainString() to "${revenue.period.end}")

        // The same shares as percentages, which the unit would not give away.
        put("2.1-A", "1. RECEITA TOTAL", "24")
        put("2.1-A", "4. DESPESA TOTAL", "24")
        val changed = read()
        assertContains(changed.problems.single().message, "is not the year's amount over GDP")
        assertTrue(changed.candidates.none { it.seriesId.startsWith("stn-rtn-2.1-A") })
    }

    @Test
    fun `a year that is not over in table 1_1 has no share yet`() {
        sheets["1.1"] = sheets.getValue("1.1").let { Made(it.title, it.unit, it.header.dropLast(1), LinkedHashMap(it.rows.mapValues { row -> row.value.dropLast(1) })) }
        val result = read()
        assertContains(result.problems.single().message, "not twelve months")
        assertTrue(result.candidates.none { it.seriesId.startsWith("stn-rtn-2.1-A") })
    }

    @Test
    fun `a line that says it is not available is not a zero, and an unknown one is news`() {
        put("1.4", "2. Material de Consumo", "Não Disp")
        put("1.4", "10. Outros Gastos", "1")
        val result = read()
        assertEquals(TWELVE + 1, result.problems.count { it.ruleId == "stn-rtn.value" && it.seriesId == "stn-rtn-1.4-2" })
        assertEquals(listOf("A line this parser does not read: '10. Outros Gastos'"), result.problems.filter { it.ruleId == "stn-rtn.unknown-line" }.map { it.message })
        assertEquals(0, result.candidates.count { it.seriesId == "stn-rtn-1.4-2" })
    }
}
