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
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

/** Synthetic sheets laid out as the EPE's workbook of 2026-12-23: a block per year, here 2005 (preliminary, January and February) and 2004. */
class EpeConsumptionServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<EpeConsumptionService>().single()
    override val need = SyncNeed("epe-electricity-consumption", "epe-electricity-consumption-files", listOf("epe-consumption-total"), LocalDate.parse("2004-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")
    private var book = epeWorkbook()

    override fun answer(request: SourceRequest) = book

    private fun read(bytes: ByteArray) = service.interpret(listOf(Artifact(Retrieval("r", "epe-electricity-consumption", "epe-electricity-consumption-files", retrievedAt, "https://www.epe.gov.br/x.xlsx", "h"), bytes)))

    @Test
    fun `asks for the one workbook, for every series`() {
        val group = service.plan(need).single()
        assertEquals(285, group.seriesIds.size)
        assertEquals(
            "https://www.epe.gov.br/sites-pt/publicacoes-dados-abertos/publicacoes/Documents/CONSUMO%20MENSAL%20DE%20ENERGIA%20EL%c3%89TRICA%20POR%20CLASSE.xlsx",
            group.requests.single().uri.toString(),
        )
    }

    @Test
    fun `reads each month exactly as stored, and says where`() {
        val result = read(book)
        assertEquals(emptyList(), result.problems)
        val total = result.candidates.filter { it.seriesId == "epe-consumption-total" }
        assertEquals(listOf("2004-01-01", "2004-02-01", "2004-03-01", "2005-01-01", "2005-02-01"), total.map { "${it.period.start}" })
        assertEquals("2005-02-28", "${total.last().period.end}")
        // The national row of 2004 is row 23.
        assertEquals("10092.000000000000001", total.first().value!!.toPlainString())
        assertEquals("TOTAL!B23", total.first().evidence.single().locator)
        assertEquals("TOTAL!C7", total.last().evidence.single().locator)
        assertEquals(listOf(ReleaseStage.UNSPECIFIED, ReleaseStage.PROVISIONAL), listOf(total.first().stage, total.last().stage))
        val south = result.candidates.first { it.seriesId == "epe-consumption-residential-subsystem-south" }
        assertEquals("RESIDENCIAL!B35", south.evidence.single().locator)
        assertEquals("1035", south.value!!.toPlainString())
        assertEquals("CONSUMIDORES TOTAIS!B9", result.candidates.first { it.seriesId == "epe-consumption-consumers-region-north" && it.period.start.year == 2005 }.evidence.single().locator)
        assertEquals(285, result.covers.size)
    }

    @Test
    fun `reads the captive and free markets, where the free one may lack two lines`() {
        val result = read(book)
        val free = result.candidates.filter { it.seriesId == "epe-consumption-free-residential" }
        // The block of 2004 has no row for them.
        assertEquals(listOf("2005-01-01", "2005-02-01"), free.map { "${it.period.start}" })
        assertEquals("LIVRE!B21", free.first().evidence.single().locator)
        assertEquals("1000", free.first().value!!.toPlainString())
        assertEquals("CATIVO!B31", result.candidates.first { it.seriesId == "epe-consumption-captive-region-north" }.evidence.single().locator)
        val lacking = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "CATIVO" && ref == "A21") "" else xml }))
        assertEquals(listOf("epe.layout"), lacking.problems.map { it.ruleId })
        assertEquals(true, lacking.candidates.none { it.seriesId.startsWith("epe-consumption-captive") && "-uf" !in it.seriesId })
    }

    @Test
    fun `reads each state from its own row and column, and not their sum`() {
        val result = read(book)
        val acre = result.candidates.filter { it.seriesId == "epe-consumption-residential-uf12" }
        assertEquals(listOf("2004-01-01", "2004-02-01", "2004-03-01", "2005-01-01", "2005-02-01"), acre.map { "${it.period.start}" })
        assertEquals("CONSUMO RESIDENCIAL POR UF!B9", acre.first().evidence.single().locator)
        assertEquals("CONSUMO RESIDENCIAL POR UF!O9", acre.last().evidence.single().locator)
        assertEquals("122", acre.last().value!!.toPlainString())
        assertEquals(listOf(ReleaseStage.UNSPECIFIED, ReleaseStage.PROVISIONAL), listOf(acre.first().stage, acre.last().stage))
        assertEquals(189, result.covers.count { "-uf" in it.seriesId })
    }

    @Test
    fun `reads the markets by state, where an empty cell of the free one is no value`() {
        val result = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "CONSUMO LIVRE POR UF" && ref == "B9") text(ref, "") else xml }))
        val free = result.candidates.filter { it.seriesId == "epe-consumption-free-uf12" }
        assertEquals(listOf("2004-02-01", "2004-03-01", "2005-01-01", "2005-02-01"), free.map { "${it.period.start}" })
        assertEquals("CONSUMO LIVRE POR UF!C9", free.first().evidence.single().locator)
        assertEquals("10", free.first().value!!.toPlainString())
        val captive = result.candidates.first { it.seriesId == "epe-consumption-captive-uf12" }
        assertEquals("CONSUMO CATIVO POR UF!B9", captive.evidence.single().locator)
        // The total of January 2004 is in B9, 1000 + 4 * 9, and the free market's is 10.
        assertEquals("1026", captive.value!!.toPlainString())
        assertEquals(emptyList(), result.problems)
        val wrong = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "CONSUMO LIVRE POR UF" && ref == "B9") number(ref, "9999") else xml }))
        assertEquals(listOf("epe-consumption-total-uf12"), wrong.problems.map { it.seriesId })
    }

    @Test
    fun `refuses a sheet by state with another title, month, year or state, and reads the others`() {
        fun change(at: String, to: String) = epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "CONSUMO OUTROS POR UF" && ref == at) to else xml })
        listOf(
            change("A2", text("A2", "Número de consumidores")),
            change("C6", text("C6", "MAR")),
            change("N5", text("N5", "2004")),
            change("O5", text("O5", "2005")),
            change("A7", text("A7", "TOTAL")),
            change("A9", text("A9", "Acri")),
            change("A9", text("A9", "Rondonia")),
            change("A9", ""),
            change("B9", text("B9", "n.d.")),
        ).forEach {
            val result = read(it)
            assertEquals(listOf("epe.layout" to Severity.ERROR), result.problems.map { p -> p.ruleId to p.severity })
            assertEquals(258, result.covers.size)
        }
    }

    @Test
    fun `an empty text or a missing cell is no value`() {
        // March 2005 is empty text everywhere. February 2004 of one line is not there at all.
        val result = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "TOTAL" && ref == "C25") "" else xml }))
        val north = result.candidates.filter { it.seriesId == "epe-consumption-total-region-north" }
        assertEquals(listOf("2004-01-01", "2004-03-01", "2005-01-01", "2005-02-01"), north.map { "${it.period.start}" })
        assertEquals(LocalDate.parse("2005-02-01"), result.covers.single { it.seriesId == "epe-consumption-total-region-north" }.to)
    }

    @Test
    fun `refuses a sheet with another unit, title or layout, and reads the others`() {
        fun change(at: String, to: String) = epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "COMERCIAL" && ref == at) to else xml })
        listOf(
            change("A2", text("A2", "Consumo de energia elétrica na rede (GWh)")),
            change("A1", text("A1", "Outra empresa")),
            change("C6", text("C6", "MAR")),
            change("B6", text("B6", "Jan")),
            change("B21", text("B21", "2003")),
            change("C21", text("C21", "2005")),
            change("A9", text("A9", "Noroeste")),
            change("A10", text("A10", "Norte")),
            change("A14", text("A14", "OUTRA DIVISÃO")),
            change("B9", text("B9", "n.d.")),
            change("B9", """<c r="B9"><v>1</v></c><c r="O9"><v>1</v></c>"""),
        ).forEach {
            val result = read(it)
            assertEquals(listOf("epe.layout" to Severity.ERROR), result.problems.map { p -> p.ruleId to p.severity })
            assertEquals(0, result.candidates.count { c -> c.seriesId.startsWith("epe-consumption-commercial") && "-uf" !in c.seriesId })
            assertEquals(274, result.covers.size)
        }
        assertEquals(listOf(Severity.ERROR), read("<html>".toByteArray()).problems.map { it.severity })
    }

    @Test
    fun `warns when the classes do not add to the total`() {
        val result = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "OUTROS" && ref == "B7") number(ref, "9999") else xml }))
        assertEquals(listOf(Triple("epe.identity", Severity.WARNING, "epe-consumption-total")), result.problems.map { Triple(it.ruleId, it.severity, it.seriesId) })
        assertEquals(LocalDate.parse("2005-01-01"), result.problems.single().periodStart)
        assertEquals(true, result.candidates.any { it.seriesId == "epe-consumption-total" })

        val market = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "LIVRE" && ref == "B7") number(ref, "9999") else xml }))
        assertEquals(listOf("epe-consumption-total"), market.problems.map { it.seriesId })
        val state = read(epeWorkbook(edit = { sheet, ref, xml -> if (sheet == "CONSUMO OUTROS POR UF" && ref == "B9") number(ref, "9999") else xml }))
        assertEquals(listOf("epe-consumption-total-uf12"), state.problems.map { it.seriesId })
    }
}

/**
 * The sheets read. A class's value is 1000 (2000, 3000, 4000) plus its row and, after January, month - 1.
 * The total's is their sum. The free market's is 1000 and the captive one's the rest of the total.
 * A state class's value is 100 times the class plus its row and the months before it; its total is their sum.
 * The free market of a state is 10 and the captive one the rest of the total.
 * [edit] may replace the XML of any cell.
 */
private fun epeWorkbook(edit: (String, String, String) -> String = { _, _, xml -> xml }): ByteArray {
    val months = listOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")
    val columns = ('B'..'M').map { it.toString() }
    val sheets = EPE_SHEETS.map { sheet ->
        val rows = sortedMapOf<Int, MutableList<String>>()
        fun put(column: String, row: Int, xml: (String) -> String) {
            val ref = "$column$row"
            rows.getOrPut(row) { mutableListOf() } += edit(sheet.name, ref, xml(ref))
        }
        fun label(row: Int, value: String) = put("A", row) { text(it, value) }
        label(1, "Empresa de Pesquisa Energética - EPE")
        label(2, if (sheet.consumers) "Número de consumidores de energia elétrica atendidos pela rede" else "Consumo de energia elétrica na rede (MWh)")
        listOf(6 to "2005*", 22 to "2004").forEach { (header, year) ->
            val filled = if (year == "2004") 3 else 2
            columns.forEach { column -> put(column, header - 1) { text(it, year) } }
            columns.forEachIndexed { i, column -> put(column, header) { text(it, months[i]) } }
            if (!sheet.consumers) put("N", header) { text(it, "ANO") }
            val lines = listOf(sheet.total, "REGIÃO GEOGRÁFICA", "Norte", "Nordeste", "Sudeste", "Sul", "Centro-Oeste", "SUBSISTEMA ELÉTRICO", "Sistemas isolados", "Norte", "Nordeste", "Sudeste/C. Oeste", "Sul")
            lines.forEachIndexed { i, line ->
                val row = header + 1 + i
                label(row, line)
                if (line == "REGIÃO GEOGRÁFICA" || line == "SUBSISTEMA ELÉTRICO") return@forEachIndexed
                columns.forEachIndexed { m, column ->
                    val index = EPE_SHEETS.indexOf(sheet)
                    val value = when {
                        index in 1..4 -> "${1000 * index + row + m}"
                        // A total with more digits than a double holds, to see that none is lost.
                        index == 0 -> "${10000 + 4 * (row + m)}" + if (row == 23 && m == 0) ".000000000000001" else ""
                        else -> "${90000 + row + m}"
                    }
                    put(column, row) { if (m < filled) number(it, value) else text(it, "") }
                }
            }
        }
        label(20, "*Dados preliminares (última atualização: 2005-03-18)")
        sheet.name to rows.entries.joinToString("") { (row, cells) -> """<row r="$row">${cells.joinToString("")}</row>""" }
    }
    val markets = EPE_MARKET_SHEETS.map { sheet ->
        val rows = sortedMapOf<Int, MutableList<String>>()
        fun put(column: String, row: Int, xml: (String) -> String) {
            val ref = "$column$row"
            rows.getOrPut(row) { mutableListOf() } += edit(sheet.name, ref, xml(ref))
        }
        fun label(row: Int, value: String) = put("A", row) { text(it, value) }
        label(1, "Empresa de Pesquisa Energética - EPE")
        label(2, "Consumo de energia elétrica na rede (MWh)")
        // Each block is 19 rows here and 13 in the other sheets, whose values these follow.
        listOf(Triple(6, 6, "2005*"), Triple(28, 22, "2004")).forEach { (header, other, year) ->
            val filled = if (year == "2004") 3 else 2
            columns.forEach { column -> put(column, header - 1) { text(it, year) } }
            columns.forEachIndexed { i, column -> put(column, header) { text(it, months[i]) } }
            put("N", header) { text(it, "ANO") }
            val lines = listOf(sheet.total, "REGIÃO GEOGRÁFICA", "Norte", "Nordeste", "Sudeste", "Sul", "Centro-Oeste", "SUBSISTEMA ELÉTRICO", "Sistemas isolados", "Norte", "Nordeste", "Sudeste/C. Oeste", "Sul", "CLASSE", "Residencial", "Industrial", "Comercial", "Outros")
            lines.forEachIndexed { i, line ->
                val row = header + 1 + i
                if (sheet.slug == "free" && year == "2004" && (line == "Sistemas isolados" || line == "Residencial")) return@forEachIndexed
                label(row, line)
                if (line == "REGIÃO GEOGRÁFICA" || line == "SUBSISTEMA ELÉTRICO" || line == "CLASSE") return@forEachIndexed
                columns.forEachIndexed { m, column ->
                    val total = 10000 + 4 * (other + 1 + i + m)
                    put(column, row) { if (m < filled) number(it, "${if (sheet.slug == "free") 1000 else total - 1000}") else text(it, "") }
                }
            }
        }
        sheet.name to rows.entries.joinToString("") { (row, cells) -> """<row r="$row">${cells.joinToString("")}</row>""" }
    }
    // Columns B to M are 2004, with three months, and N to Y are 2005, with two.
    val across = ('B'..'Y').map { it.toString() }
    val states = (EPE_STATE_SHEETS + EPE_MARKET_STATE_SHEETS).mapIndexed { index, sheet ->
        val rows = sortedMapOf<Int, MutableList<String>>()
        fun put(column: String, row: Int, xml: (String) -> String) {
            val ref = "$column$row"
            rows.getOrPut(row) { mutableListOf() } += edit(sheet.name, ref, xml(ref))
        }
        fun label(row: Int, value: String) = put("A", row) { text(it, value) }
        label(1, "Empresa de Pesquisa Energética - EPE")
        label(2, "Consumo de energia elétrica na rede (MWh)")
        across.forEachIndexed { i, column ->
            put(column, 5) { text(it, if (i < 12) "2004" else "2005*") }
            put(column, 6) { text(it, months[i % 12]) }
        }
        val names = listOf("TOTAL POR UF", "Rondonia", "Acre", "Amazonas", "Roraima", "Para", "Amapa", "Tocantins", "Maranhao", "Piaui", "Ceara", "Rio Grande do Norte", "Paraiba", "Pernambuco", "Alagoas", "Sergipe", "Bahia", "Minas Gerais", "Espirito Santo", "Rio de Janeiro", "Sao Paulo", "Parana", "Santa Catarina", "Rio Grande do Sul", "Mato Grosso do Sul", "Mato Grosso", "Goias", "Distrito Federal")
        names.forEachIndexed { i, name ->
            val row = 7 + i
            label(row, name)
            across.forEachIndexed { m, column ->
                // The free market's is 10 and the captive one's the rest of the total.
                val total = 1000 + 4 * (row + m)
                val value = when (index) {
                    0 -> total
                    5 -> total - 10
                    6 -> 10
                    else -> 100 * index + row + m
                }
                put(column, row) { if (m < 3 || m in 12..13) number(it, "$value") else text(it, "") }
            }
        }
        label(35, "Nota: texto de teste")
        sheet.name to rows.entries.joinToString("") { (row, cells) -> """<row r="$row">${cells.joinToString("")}</row>""" }
    }
    return sheetsWorkbook(sheets + markets + states)
}

private fun sheetsWorkbook(sheets: List<Pair<String, String>>): ByteArray {
    val head = """<?xml version="1.0" encoding="UTF-8"?>"""
    val main = """xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main""""
    val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    fun relationships(items: List<Pair<String, String>>) = """$head<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
        items.mapIndexed { i, (type, target) -> """<Relationship Id="rId${i + 1}" Type="$office/$type" Target="$target"/>""" }.joinToString("") + "</Relationships>"
    val parts = mapOf(
        "_rels/.rels" to relationships(listOf("officeDocument" to "xl/workbook.xml")),
        "xl/workbook.xml" to """$head<workbook $main xmlns:r="$office"><sheets>""" +
            sheets.mapIndexed { i, (name, _) -> """<sheet name="$name" sheetId="${i + 1}" r:id="rId${i + 1}"/>""" }.joinToString("") + "</sheets></workbook>",
        "xl/_rels/workbook.xml.rels" to relationships(sheets.indices.map { "worksheet" to "worksheets/sheet${it + 1}.xml" }),
    ) + sheets.mapIndexed { i, (_, rows) -> "xl/worksheets/sheet${i + 1}.xml" to "$head<worksheet $main><sheetData>$rows</sheetData></worksheet>" }
    return ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> parts.forEach { (name, content) -> zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()) } }
    }.toByteArray()
}
