package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Dimension
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

/** A sheet whose first row is [header] and whose following rows are [rows]: text for `TIPO`, years, months and codes, numbers for the rest. */
private fun book(table: ComexTable, rows: List<List<String?>>, header: List<String> = table.header): ByteArray {
    val values = table.header.filter { it.startsWith("US$") || it.startsWith("KG") || it.startsWith("SALDO") || it.startsWith("CORRENTE") || it == "DIAS ÚTEIS" }
    fun ref(column: Int, row: Int) = Xlsx.columnLetters(column + 1) + row
    val xml = StringBuilder("""<row r="1">${header.mapIndexed { i, label -> text(ref(i, 1), label) }.joinToString("")}</row>""")
    rows.forEachIndexed { r, cells ->
        val row = r + 2
        val written = cells.mapIndexed { i, value ->
            when {
                value == null -> ""
                table.header.getOrNull(i) in values && value.toBigDecimalOrNull() != null -> number(ref(i, row), value)
                else -> text(ref(i, row), value)
            }
        }
        xml.append("""<row r="$row">${written.joinToString("")}</row>""")
    }
    return sheetWorkbook(table.sheet, xml.toString())
}

private fun total(year: String, month: String, vararg values: String?) = listOf(year, month, null) + values + listOf("1", "1", "2", "2")

/** Newest first, as the MDIC's sheet is. */
private val TOTAL_ROWS = listOf(
    total("1989", "03", "300", "3000", "30", "33"),
    total("1989", "02", "35035848145.000000000001", null, "20", "22"),
    total("1989", "01", "100", "1000", "10", "11"),
)

private fun state(type: String, month: String, code: String, name: String, fob: String = "5", kg: String = "6") = listOf(type, "1997", month, code, name, fob, kg)

private val STATE_ROWS = listOf(
    state("EXP", "01", "31", "SERGIPE", "1498604", "938835"),
    state("EXP", "02", "41", "SAO PAULO"),
    state("EXP", "02", "93", "EXTERIOR"),
    state("EXP", "02", "99", "ZONA NAO DECLARADA"),
    state("IMP", "01", "33", "MINAS GERAIS"),
    state("IMP", "02", "31", "SERGIPE"),
)

private fun category(type: String, code: String, name: String, fob: String, kg: String) =
    listOf(type, "1997", "01", code, name, code.take(2), "n2", code.take(1), "n1", fob, kg)

private val CGCE_ROWS = listOf(
    category("EXP", "410", "Combustíveis e lubrificantes básicos", "7", "8"),
    category("IMP", "420", "Gasolinas para automóvel (motor spirit) – indícios na compatibilização com HS. ", "9", "10"),
)

private fun comex(slug: String) = Portfolio().services.filterIsInstance<ComexService>().single { it.interpreter.serviceId == "mdic-comex-$slug" }

private fun read(slug: String, bytes: ByteArray) = comex(slug).interpret(
    listOf(Artifact(Retrieval("r", "mdic-comex-monthly", "mdic-comex-$slug", Instant.parse("2026-12-30T04:00:00Z"), "https://balanca.mdic.gov.br/x.xlsx", "h"), bytes)),
)

class ComexStatServiceTest : SourceServiceContract() {
    override val service: SourceService = comex("total")
    override val need = SyncNeed("mdic-comex-monthly", "mdic-comex-total", listOf("mdic-comex-exports-fob-usd"), LocalDate.parse("1989-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")

    override fun answer(request: SourceRequest) = book(COMEX_TOTAL, TOTAL_ROWS)

    @Test
    fun `asks each workbook once, for every series of it`() {
        listOf("total" to ("TOTAL" to 4), "state" to ("ESTADO" to 108), "cgce" to ("CGCE" to 76)).forEach { (slug, expected) ->
            val group = comex(slug).plan(need.copy(distributionId = "mdic-comex-$slug")).single()
            assertEquals(expected.second, group.seriesIds.size)
            assertEquals("https://balanca.mdic.gov.br/balanca/SH/${expected.first}.xlsx", group.requests.single().uri.toString())
            assertEquals("mdic-comex-$slug", group.requests.single().distributionId)
        }
    }

    @Test
    fun `states have their IBGE code in place of Brazil, and every series its flow`() {
        val series = Portfolio().series.associateBy { it.id }
        val flow = Dimension("trade-flow", "observatorio-trade-flow", "imports", "Imports")
        assertEquals(BRAZIL + flow, series.getValue("mdic-comex-imports-net-kg").dimensions)
        assertEquals(listOf(Dimension.geography(GeographyScheme.STATE, "28", "Sergipe"), flow), series.getValue("mdic-comex-imports-net-kg-uf28").dimensions)
        assertEquals(KILOGRAMS, series.getValue("mdic-comex-imports-net-kg-uf31").unit)
        assertEquals(US_DOLLARS, series.getValue("mdic-comex-exports-fob-usd-cgce-110").unit)
    }

    @Test
    fun `reads each month exactly as stored, and says where`() {
        val result = read("total", book(COMEX_TOTAL, TOTAL_ROWS))
        assertEquals(emptyList(), result.problems)
        val exports = result.candidates.filter { it.seriesId == "mdic-comex-exports-fob-usd" }
        assertEquals(listOf("100", "35035848145.000000000001", "300"), exports.map { it.value!!.toPlainString() })
        assertEquals(listOf("DADOS_SH!D4", "DADOS_SH!D3", "DADOS_SH!D2"), exports.map { it.evidence.single().locator })
        assertEquals("1989-02-01" to "1989-02-28", "${exports[1].period.start}" to "${exports[1].period.end}")
        assertEquals(ReleaseStage.UNSPECIFIED, exports.last().stage)
        // An empty cell is no value.
        assertEquals(listOf("1000", "3000"), result.candidates.filter { it.seriesId == "mdic-comex-exports-net-kg" }.map { it.value!!.toPlainString() })
        assertEquals("DADOS_SH!G4", result.candidates.first { it.seriesId == "mdic-comex-imports-net-kg" }.evidence.single().locator)
        assertEquals(11, result.candidates.size)
        assertEquals(listOf(LocalDate.parse("1989-01-01") to LocalDate.parse("1989-03-01")), result.covers.map { it.from to it.to }.distinct())
    }

    @Test
    fun `reads states by their MDIC code and leaves out the places that are not states`() {
        val result = read("state", book(COMEX_STATE, STATE_ROWS))
        assertEquals(emptyList(), result.problems)
        assertEquals(8, result.candidates.size)
        val sergipe = result.candidates.single { it.seriesId == "mdic-comex-exports-fob-usd-uf28" }
        assertEquals("1498604" to "DADOS_SH_UF!F2", sergipe.value!!.toPlainString() to sergipe.evidence.single().locator)
        assertEquals("DADOS_SH_UF!G6", result.candidates.single { it.seriesId == "mdic-comex-imports-net-kg-uf31" }.evidence.single().locator)
        // February has no row for Sergipe's exports: the month is covered, and has no value.
        assertEquals(LocalDate.parse("1997-02-01"), result.covers.single { it.seriesId == "mdic-comex-exports-fob-usd-uf28" }.to)
        // A state without any row in the sheet claims nothing.
        assertEquals(0, result.covers.count { it.seriesId.endsWith("-uf11") })
    }

    @Test
    fun `reads categories of level 3`() {
        val result = read("cgce", book(COMEX_CGCE, CGCE_ROWS))
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf("mdic-comex-exports-fob-usd-cgce-410" to "DADOS_SH_CGCE!J2", "mdic-comex-exports-net-kg-cgce-410" to "DADOS_SH_CGCE!K2", "mdic-comex-imports-fob-usd-cgce-420" to "DADOS_SH_CGCE!J3", "mdic-comex-imports-net-kg-cgce-420" to "DADOS_SH_CGCE!K3"),
            result.candidates.map { it.seriesId to it.evidence.single().locator },
        )
    }

    @Test
    fun `warns of an unknown code, and does not read a code under another name`() {
        val result = read("state", book(COMEX_STATE, STATE_ROWS + listOf(state("IMP", "02", "98", "NOVA"), state("EXP", "02", "98", "NOVA"), state("IMP", "02", "41", "PARANA"))))
        assertEquals(listOf("mdic-comex.code" to Severity.WARNING, "mdic-comex.name" to Severity.ERROR), result.problems.map { it.ruleId to it.severity })
        assertEquals("DADOS_SH_UF!D8", result.problems.first().evidence.single().locator)
        assertEquals(8, result.candidates.size)
    }

    @Test
    fun `neither of two rows for one month is used or summed`() {
        val result = read("state", book(COMEX_STATE, STATE_ROWS + listOf(state("EXP", "01", "31", "SERGIPE"))))
        assertEquals(
            listOf("mdic-comex-exports-fob-usd-uf28", "mdic-comex-exports-net-kg-uf28").map { Triple("mdic-comex.duplicate", it, LocalDate.parse("1997-01-01")) },
            result.problems.map { Triple(it.ruleId, it.seriesId, it.periodStart) },
        )
        assertEquals(6, result.candidates.size)
        val months = read("total", book(COMEX_TOTAL, TOTAL_ROWS + listOf(total("1989", "01", "1", "1", "1", "1"))))
        assertEquals(4, months.problems.size)
        assertEquals(7, months.candidates.size)
    }

    @Test
    fun `refuses another header, sheet or layout, and records nothing`() {
        fun header(at: Int, label: String) = COMEX_TOTAL.header.mapIndexed { i, it -> if (i == at) label else it }
        listOf(
            book(COMEX_TOTAL, TOTAL_ROWS, header(3, "US$ MILHÕES FOB_EXP")),
            book(COMEX_TOTAL, TOTAL_ROWS, header(4, "US$ FOB_IMP")),
            book(COMEX_TOTAL, TOTAL_ROWS, COMEX_TOTAL.header + "OUTRA"),
            book(COMEX_TOTAL, listOf(TOTAL_ROWS[0], TOTAL_ROWS[2])),
            book(COMEX_TOTAL, TOTAL_ROWS.take(2)),
            book(COMEX_TOTAL, TOTAL_ROWS + listOf(total("Total", "Geral", "1", "1", "1", "1"))),
            book(COMEX_TOTAL, TOTAL_ROWS.dropLast(1) + listOf(total("1989", "01", "n.d.", "1", "1", "1"))),
            book(COMEX_TOTAL, emptyList()),
            book(COMEX_STATE, STATE_ROWS),
            "<html>".toByteArray(),
        ).forEach {
            val result = read("total", it)
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertEquals(listOf("mdic-comex.layout" to Severity.ERROR), result.problems.map { p -> p.ruleId to p.severity })
        }
        // Imports that stop before exports do are a sheet cut short.
        assertEquals("mdic-comex.layout", read("state", book(COMEX_STATE, STATE_ROWS.dropLast(1))).problems.single().ruleId)
    }
}

private const val CHINA_TITLE = "Exportações Brasileiras - Destino China - Valor em US$ FOB Milhões"
private val PARTNER_HEADER = listOf("Data", "Valor", "Var. (%) Igual Período do Ano Anterior", "Part. (%) no Total Brasil")

/** A partner's sheet: the title in A4, the header in row 6, the months from row 7 and the line of the source after them. */
private fun partnerBook(
    months: List<Pair<String, String?>>,
    title: String = CHINA_TITLE,
    header: List<String> = PARTNER_HEADER,
    footer: String? = "Fonte: Secretaria de Comércio Exterior",
): ByteArray {
    val xml = StringBuilder("""<row r="4">${text("A4", title)}</row>""")
    xml.append("""<row r="6">${header.mapIndexed { i, label -> text(Xlsx.columnLetters(i + 1) + "6", label) }.joinToString("")}</row>""")
    months.forEachIndexed { i, (month, value) ->
        val row = i + 7
        val cell = value?.let { if (it.toBigDecimalOrNull() != null) number("B$row", it) else text("B$row", it) }.orEmpty()
        xml.append("""<row r="$row">${text("A$row", month)}$cell${number("C$row", "0")}</row>""")
    }
    footer?.let { xml.append("""<row r="${months.size + 7}">${text("A${months.size + 7}", it)}</row>""") }
    return sheetWorkbook("Sheet 1", xml.toString())
}

/** Newest first, as the MDIC's sheet is. */
private val PARTNER_MONTHS = listOf("03/1997" to "57.074072", "02/1997" to "38.420366", "01/1997" to "52.695254")

private fun partner(flow: String, slug: String) =
    Portfolio().services.filterIsInstance<ComexPartnerService>().single { it.interpreter.serviceId == "mdic-comex-partner-$flow-$slug" }

private fun readChina(bytes: ByteArray) = partner("exports", "chn").interpret(
    listOf(Artifact(Retrieval("r", "mdic-comex-monthly", "mdic-comex-partner-exports-chn", Instant.parse("2026-12-30T04:00:00Z"), "https://balanca.mdic.gov.br/x.xlsx", "h"), bytes)),
)

class ComexPartnerServiceTest : SourceServiceContract() {
    override val service: SourceService = partner("exports", "chn")
    override val need = SyncNeed("mdic-comex-monthly", "mdic-comex-partner-exports-chn", listOf("mdic-comex-exports-fob-usd-million-partner-chn"), LocalDate.parse("1997-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))
    override val retrievedAt: Instant = Instant.parse("2026-12-30T04:00:00Z")

    override fun answer(request: SourceRequest) = partnerBook(PARTNER_MONTHS)

    @Test
    fun `asks the published address, or our own name in the inbox`() {
        val published = partner("imports", "european-union").plan(need).single().requests.single().uri.toString()
        assertEquals("$COMEX_SERIES_PUBLISHED/IMP_MENSAL_UNI%C3%83O%20EUROPEIA%20-%20UE.xlsx", published)
        val inbox = Portfolio(comexUrl = "file:///home/inbox/mdic-comex").services.filterIsInstance<ComexPartnerService>()
        assertEquals(32, inbox.size)
        assertEquals("file:///home/inbox/mdic-comex/partner-exports-chn.xlsx", inbox.first().plan(need).single().requests.single().uri.toString())
    }

    @Test
    fun `a partner is a dimension of its own, and the unit is the workbook's`() {
        val series = Portfolio().series.associateBy { it.id }.getValue("mdic-comex-imports-fob-usd-million-partner-usa")
        assertEquals(
            BRAZIL + Dimension("trade-partner", "iso-3166-1-alpha-3", "USA", "Estados Unidos") + Dimension("trade-flow", "observatorio-trade-flow", "imports", "Imports"),
            series.dimensions,
        )
        assertEquals("usd-million", series.unit.code)
    }

    @Test
    fun `reads each month exactly as stored, and says where`() {
        val result = readChina(partnerBook(PARTNER_MONTHS))
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("52.695254", "38.420366", "57.074072"), result.candidates.map { it.value!!.toPlainString() })
        assertEquals(listOf("Sheet 1!B9", "Sheet 1!B8", "Sheet 1!B7"), result.candidates.map { it.evidence.single().locator })
        assertEquals(listOf(LocalDate.parse("1997-01-01") to LocalDate.parse("1997-03-01")), result.covers.map { it.from to it.to })
        // An empty cell is no value.
        assertEquals(2, readChina(partnerBook(listOf(PARTNER_MONTHS[0], "02/1997" to null, PARTNER_MONTHS[2]))).candidates.size)
    }

    @Test
    fun `refuses another partner, unit or layout, and records nothing`() {
        listOf(
            partnerBook(PARTNER_MONTHS, title = CHINA_TITLE.replace("China", "Chile")),
            partnerBook(PARTNER_MONTHS, title = CHINA_TITLE.replace("Milhões", "Mil")),
            partnerBook(PARTNER_MONTHS, header = listOf("Data", "Quantidade") + PARTNER_HEADER.drop(2)),
            partnerBook(PARTNER_MONTHS, footer = null),
            partnerBook(listOf(PARTNER_MONTHS[0], PARTNER_MONTHS[2])),
            partnerBook(PARTNER_MONTHS.take(2)),
            partnerBook(PARTNER_MONTHS + PARTNER_MONTHS[2]),
            partnerBook(listOf("Total" to "1") + PARTNER_MONTHS),
            partnerBook(listOf("04/1997" to "n.d.") + PARTNER_MONTHS),
            partnerBook(emptyList()),
            "<?php".toByteArray(),
        ).forEach {
            val result = readChina(it)
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertEquals(listOf("mdic-comex.layout" to Severity.ERROR), result.problems.map { p -> p.ruleId to p.severity })
        }
    }
}
