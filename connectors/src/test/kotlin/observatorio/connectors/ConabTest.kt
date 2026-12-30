package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.Retrieval
import observatorio.knowledge.ValueKind
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

/** Against CONAB's workbooks of soybeans, wheat and cotton, whole, as served on 2026-12-30; and synthetic ones. */
class ConabServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<ConabService>().single()
    override val need = need("conab-soja-production")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T06:00:00Z")

    private fun need(vararg series: String) = SyncNeed(
        "conab-grain-series", "conab-grain-series-files", series.toList(), LocalDate.parse("1977-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
    )

    override fun answer(request: SourceRequest) = recorded(if ("soja" in request.uri.path) "soja" else error("${request.uri}"))

    private fun recorded(name: String): ByteArray = checkNotNull(javaClass.getResource("/recorded/conab-$name.xlsx")).readBytes()

    private fun read(series: String, bytes: ByteArray, at: Instant = retrievedAt): Interpretation {
        val url = service.plan(need(series)).single().requests.single().uri.toString()
        return service.interpret(listOf(Artifact(Retrieval("r", "conab-grain-series", "conab-grain-series-files", at, url, "h"), bytes)))
    }

    private fun Interpretation.of(series: String, year: Int) = candidates.single { it.seriesId == series && it.period.start.year == year }

    @Test
    fun `asks for one workbook per crop, ten in all`() {
        val everything = service.datasets.single().series.map { it.seriesId }
        assertEquals(990, everything.size)
        val groups = service.plan(need(*everything.toTypedArray()))
        assertEquals(10, groups.size)
        assertEquals(everything.toSet(), groups.flatMap { it.seriesIds }.toSet())
        assertEquals(
            "https://www.gov.br/conab/pt-br/atuacao/informacoes-agropecuarias/safras/series-historicas/graos/soja/sojaseriehist.xls",
            service.plan(need).single().requests.single().uri.toString(),
        )
    }

    @Test
    fun `reads a value of a crop year as of its second calendar year, exactly as stored`() {
        val result = read("conab-soja-production", recorded("soja"))
        assertEquals(emptyList(), result.problems)
        val first = result.of("conab-soja-production", 1977)
        assertEquals("12145", first.value!!.toPlainString())
        assertEquals("1977-12-31", "${first.period.end}")
        assertEquals("Produção!B41", first.evidence.single().locator)
        assertEquals("180406.6", result.of("conab-soja-production", 2026).value!!.toPlainString())
        assertEquals("88.40000000000001", result.of("conab-soja-area-uf53", 2025).value!!.toPlainString())
        assertEquals("310", result.of("conab-soja-area-uf51", 1977).value!!.toPlainString())
        // A state without the crop has zeros, as written. But its yield is of nothing planted: no value.
        assertEquals("0", result.of("conab-soja-area-uf32", 2027).value!!.toPlainString())
        assertEquals(ValueKind.MISSING to null, result.of("conab-soja-yield-uf32", 2027).let { it.kind to it.value })
        assertEquals(99, result.covers.size)
        assertEquals(99 * 51, result.candidates.size)
    }

    @Test
    fun `calls the marked year a forecast, and an unfinished one an estimate`() {
        val result = read("conab-soja-production", recorded("soja"))
        fun state(year: Int, of: Interpretation = result) = of.of("conab-soja-production", year).let { it.kind to it.stage }
        assertEquals(ValueKind.OBSERVED to ReleaseStage.UNSPECIFIED, state(2025))
        assertEquals(ValueKind.ESTIMATED to ReleaseStage.PROVISIONAL, state(2026))
        assertEquals(ValueKind.FORECAST to ReleaseStage.PROVISIONAL, state(2027))
        assertEquals("181627.1", result.of("conab-soja-production", 2027).value!!.toPlainString())
        // Once 2026 has ended in Brazil it is still CONAB's estimate, while the year after it is a forecast.
        val later = read("conab-soja-production", recorded("soja"), Instant.parse("2027-01-01T12:00:00Z"))
        assertEquals(ValueKind.ESTIMATED to ReleaseStage.PROVISIONAL, state(2026, later))
    }

    @Test
    fun `wheat is by calendar year, without the column of zeros before the series`() {
        val result = read("conab-trigo-production", recorded("trigo"))
        val production = result.candidates.filter { it.seriesId == "conab-trigo-production" }
        assertEquals(1977 to 2026, production.first().period.start.year to production.last().period.start.year)
        assertEquals("2066", production.first().value!!.toPlainString())
        assertEquals("Produção!C41", production.first().evidence.single().locator)
        assertEquals(ValueKind.FORECAST, production.last().kind)
        assertEquals("7873.4", result.of("conab-trigo-production", 2025).value!!.toPlainString())
        // Some years do not add up in the file. The values stay, with a warning.
        assertEquals(setOf("conab.identity", "conab.states", "conab.region"), result.problems.map { it.ruleId }.toSet())
        // A region is checked against its own states: the file gives the Northeast no wheat in 2003, and its states 2.5.
        assertEquals(
            listOf("conab-trigo-production-region-northeast 2003-01-01 Its states add to 2.5, but Nordeste region says 0"),
            result.problems.filter { it.ruleId == "conab.region" }.map { "${it.seriesId} ${it.periodStart} ${it.message}" },
        )
    }

    @Test
    fun `reads cotton lint, and the crop year its header writes as a single year`() {
        val result = read("conab-algodao-pluma-production", recorded("algodao"))
        assertEquals("586.9", result.of("conab-algodao-pluma-production", 1977).value!!.toPlainString())
        assertEquals("143.3", result.of("conab-algodao-pluma-yield", 1977).value!!.toPlainString())
        assertEquals("1289.2", result.of("conab-algodao-pluma-production", 2016).value!!.toPlainString())
        assertEquals("Produção de Pluma!AO41", result.of("conab-algodao-pluma-production", 2016).evidence.single().locator)
    }

    @Test
    fun `reads a synthetic workbook`() {
        val result = read("conab-soja-area", workbook())
        assertEquals(emptyList(), result.problems)
        assertEquals(198, result.candidates.size)
        // The year before a forecast is the estimate still being revised.
        assertEquals(listOf(ValueKind.ESTIMATED, ValueKind.FORECAST), listOf(1977, 1978).map { result.of("conab-soja-area", it).kind })
    }

    @Test
    fun `refuses another unit, title, year, line or a text for a number`() {
        listOf(
            workbook("A2" to "MILHO - BRASIL"), workbook("A5" to "Em hectares"), workbook("B6" to "1975/76"), workbook("C6" to "1978/79"),
            workbook("C6" to "1977/78 Revisão"), workbook("A7" to "NOROESTE"), workbook("A9" to "RR"), workbook("B7" to "n.d."),
        ).forEach {
            val result = read("conab-soja-area", it)
            assertEquals(listOf("conab.layout"), result.problems.map { p -> p.ruleId })
            assertEquals(0, result.candidates.size + result.covers.size)
        }
        assertEquals(listOf("conab.layout"), read("conab-soja-area", "<html>".toByteArray()).problems.map { it.ruleId })
    }

    @Test
    fun `an empty cell is no value`() {
        // The cell is emptied in each of the three sheets.
        val result = read("conab-soja-area", workbook("B7" to ""))
        assertEquals(195, result.candidates.size)
    }

    /** All zeros, two crop years. [edits] replace the text or number of a cell in every sheet. */
    private fun workbook(vararg edits: Pair<String, String>): ByteArray {
        val changed = edits.toMap()
        val labels = CONAB_PLACES.map { it.label }.sortedBy { if (it == "NORTE") 0 else if (it == "RR") 1 else 2 } + listOf("NORTE/NORDESTE", "CENTRO-SUL")
        val sheets = ConabMeasure.entries.map { measure ->
            fun cell(ref: String, value: String): String {
                val text = changed[ref] ?: value
                return if (text.toBigDecimalOrNull() != null) """<c r="$ref"><v>$text</v></c>""" else """<c r="$ref" t="inlineStr"><is><t>$text</t></is></c>"""
            }
            val rows = mutableListOf(
                2 to cell("A2", "SOJA - BRASIL"), 3 to cell("A3", measure.heading), 5 to cell("A5", measure.stated),
                6 to cell("A6", "REGIÃO/UF") + cell("B6", "1976/77") + cell("C6", "1977/78 Previsão (¹)"),
            )
            labels.forEachIndexed { i, label -> (7 + i).let { row -> rows += row to cell("A$row", label) + cell("B$row", "0") + cell("C$row", "0") } }
            listOf("Área", "Produtividade", "Produção")[measure.ordinal] to rows.joinToString("") { (row, cells) -> """<row r="$row">$cells</row>""" }
        }
        val main = """xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main""""
        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val parts = mapOf(
            "xl/workbook.xml" to """<workbook $main xmlns:r="$office"><sheets>""" +
                sheets.mapIndexed { i, (name, _) -> """<sheet name="$name" sheetId="${i + 1}" r:id="rId${i + 1}"/>""" }.joinToString("") + "</sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                sheets.indices.joinToString("") { """<Relationship Id="rId${it + 1}" Type="$office/worksheet" Target="worksheets/sheet${it + 1}.xml"/>""" } + "</Relationships>",
        ) + sheets.mapIndexed { i, (_, rows) -> "xl/worksheets/sheet${i + 1}.xml" to "<worksheet $main><sheetData>$rows</sheetData></worksheet>" }
        return ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> parts.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()) } }
        }.toByteArray()
    }
}
