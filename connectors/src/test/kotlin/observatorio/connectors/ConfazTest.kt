package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val SITE = "https://www.confaz.fazenda.gov.br/boletim-arrecadacao"

/** As the pages have it: the same link twice, among others. */
private fun page(file: String) = """<html><a href="https://www.confaz.fazenda.gov.br/legislacao">Legislação</a>
    <a class="internal-link" href="$SITE/$file" target="_self" title=""><img/></a><a class="internal-link" href="$SITE/$file" target="_self" title="">Download</a></html>"""

private fun need(table: String, series: String, from: String, to: String) =
    SyncNeed("confaz-state-taxes", "confaz-state-taxes-by-$table", listOf(series), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

private fun service(table: String) = Portfolio().services.filterIsInstance<ConfazService>().single { it.datasets.single().distributions.single().distribution.id.endsWith(table) }

private fun Interpretation.of(series: String) = candidates.filter { it.seriesId == series }.map { "${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

private fun Interpretation.rules() = problems.map { it.ruleId }.distinct()

private val SECTOR_COLUMNS = listOf("id_arrecadacao", "id_uf", "co_periodo", "ANO2", "MÊS", "id_usuario") + (
    "va_icms_primario va_icms_secundario va_icms_terciario va_icms_terciario_atacadista va_icms_terciario_varejista va_icms_terciario_transportes " +
        "va_icms_terciario_comunicacao va_icms_terciario_outros va_icms_energia va_icms_energia_secundario va_icms_energia_terciario va_icms_combustiveis " +
        "va_icms_combustiveis_secundario va_icms_combustiveis_terciario va_icms_divida_ativa va_icms_outras va_icms_total va_outros_tributos_ipva " +
        "va_outros_tributos_itcd va_outros_tributos_taxas va_outros_tributos_outros va_outros_tributos_total va_receita_tributaria_total Coluna1"
    ).split(" ")

/** The first row of the real file: Rondônia, January 1997. */
private val RONDONIA = listOf(
    0, 2120658, 13802145, 7996, 6463126, 797494, 1377163, 5156363, 248115, 0, 248115, 2097663, 2097663, 0, 19576, 1114972, 19403131,
    713802, 0, 2327166, 260533, 3301502, 22704634,
).map { it.toDouble() }

private class SectorRow(val state: String, val month: Int, val values: List<Double>)

/** [shift] is how far right of the real place the amounts are. */
private fun sectorBook(rows: List<SectorRow>, columns: List<String> = SECTOR_COLUMNS, shift: Int = 0): ByteArray {
    fun ref(column: Int, row: Int) = Xlsx.columnLetters(column) + row
    val records = listOf(xlsText("A1", "Dados de 01/1997 a 12/2023"), xlsNumber("V1", 8170898542131.371)) +
        columns.mapIndexed { i, it -> xlsText(ref(i + 1, 2), it) } +
        rows.flatMapIndexed { i, row ->
            val index = i + 3
            listOf(
                xlsNumber("A$index", i + 1.0), xlsText("B$index", row.state), xlsNumber("C$index", row.month.toDouble()),
                xlsNumber("D$index", (row.month / 100).toDouble()), xlsNumber("E$index", (row.month % 100).toDouble()),
            ) + row.values.mapIndexed { j, value -> xlsNumber(ref(6 + j + shift, index), value) }
        }
    return xls(XlsSheet("arrecadacao por setor ", records))
}

/** Rows of 1997. Each month has its own amounts, or they would look like copies. */
private fun months(count: Int = 12, state: String = "RO", change: (Int, MutableList<Double>) -> Unit = { _, _ -> }) = (1..count).map { month ->
    val values = RONDONIA.toMutableList()
    listOf(1, 16, 22).forEach { values[it] += 1000.0 * month }
    change(month, values)
    SectorRow(state, 199700 + month, values)
}

class ConfazSectorServiceTest : SourceServiceContract() {
    override val service: SourceService = service("sector")
    override val need = need("sector", "confaz-sector-icms-uf11", "1997-01-01", "2023-12-31")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T23:49:23Z")
    private var file = sectorBook(months())

    override fun answer(request: SourceRequest) = if (request.uri.toString().endsWith("setor-economico")) page("20260204_por-setor.xls").toByteArray() else file

    private fun read(bytes: ByteArray): Interpretation {
        file = bytes
        return service.interpret(fetch(service.plan(need).single()))
    }

    @Test
    fun `is ingested on request only, in ten lines for each state, up to 2023`() {
        val part = confaz()
        val sector = part.series.filter { it.id.startsWith("confaz-sector-") }
        assertEquals(10 * 27, sector.size)
        assertTrue(part.onRequest)
        assertEquals(LocalDate.parse("2023-12-01"), service.datasets.single().series.first().coverage.through)
        assertEquals("ibge-uf 35 São Paulo", part.series.single { it.id == "confaz-sector-icms-uf35" }.dimensions.single().let { "${it.scheme} ${it.code} ${it.label}" })
        assertEquals(setOf("brl"), part.series.map { it.unit.code }.toSet())
    }

    @Test
    fun `asks the page and then the one workbook it links`() {
        assertEquals(listOf("$SITE/setor-economico", "$SITE/20260204_por-setor.xls"), fetch(service.plan(need).single()).map { it.retrieval.requestUrl })
    }

    @Test
    fun `reads the amounts one column left of their headings`() {
        val result = read(sectorBook(listOf(SectorRow("RO", 199701, RONDONIA))))
        val sheet = "arrecadacao por setor "
        assertEquals(listOf("1997-01-01 19403131 $sheet!V3"), result.of("confaz-sector-icms-uf11"))
        assertEquals(listOf("1997-01-01 22704634 $sheet!AB3"), result.of("confaz-sector-total-uf11"))
        assertEquals(listOf("1997-01-01 713802 $sheet!W3"), result.of("confaz-sector-ipva-uf11"))
        assertEquals(listOf("1997-01-01 2097663 $sheet!Q3"), result.of("confaz-sector-icms-fuels-uf11"))
        // A state may collect nothing from farms or inheritances.
        assertEquals(listOf("1997-01-01 0 $sheet!F3"), result.of("confaz-sector-icms-primary-uf11"))
        assertEquals(listOf("1997-01-01 0 $sheet!X3"), result.of("confaz-sector-itcd-uf11"))
        assertEquals(emptyList(), result.problems)
    }

    @Test
    fun `refuses the file if the amounts are back under their headings, or the headings change`() {
        listOf(
            sectorBook(months(), shift = 1), sectorBook(months(), columns = SECTOR_COLUMNS - "id_usuario"), xls(XlsSheet("Outra", listOf(xlsNumber("A1", 1.0)))),
        ).forEach {
            val result = read(it)
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
            assertEquals(listOf("confaz.layout"), result.problems.map { problem -> problem.ruleId })
        }
        assertEquals(listOf("confaz.page"), read("<html>Manutenção</html>".toByteArray()).problems.map { it.ruleId })
    }

    @Test
    fun `zeros of what was not reported are no values`() {
        val result = read(
            sectorBook(
                months { month, row ->
                    when (month) {
                        // The other taxes did not come, the sectors did not come, electricity is not told apart.
                        2 -> (17..21).forEach { row[it] = 0.0 }
                        3 -> (0..15).forEach { row[it] = 0.0 }
                        4 -> {
                            row[15] += row[8]
                            row[8] = 0.0
                        }
                    }
                    if (month == 2) row[22] = row[16]
                } + months(state = "AC"),
            ),
        )
        fun read(series: String) = result.of("confaz-sector-$series-uf11").map { it.substring(5, 7).toInt() }
        val all = (1..12).toList()
        listOf("ipva", "itcd", "other-taxes", "total").forEach { assertEquals(all - 2, read(it), it) }
        assertEquals(all, read("icms"))
        listOf("icms-tertiary", "icms-primary", "icms-fuels").forEach { assertEquals(all - 3, read(it), it) }
        assertEquals(all - 3 - 4, read("icms-energy"))
        assertEquals(
            setOf("confaz.not-reported confaz-sector-other-taxes-uf11", "confaz.no-breakdown confaz-sector-icms-uf11", "confaz.unstated confaz-sector-icms-energy-uf11"),
            result.problems.map { "${it.ruleId} ${it.seriesId}" }.toSet(),
        )
        // The window is covered, so the months left out are known to be absent.
        assertEquals("1997-01-01" to "1997-12-01", result.covers.single { it.seriesId == "confaz-sector-ipva-uf11" }.let { "${it.from}" to "${it.to}" })
    }

    @Test
    fun `keeps a total that is not the sum of its parts, and says so`() {
        // As in Rio Grande do Sul, March 2013: a hundredth of the sum.
        val result = read(sectorBook(months { month, row -> if (month == 3) row[22] = 227076.0 }))
        assertEquals("1997-03-01 227076", result.of("confaz-sector-total-uf11")[2].substringBefore(" arr"))
        val finding = result.problems.single()
        assertEquals("confaz.sum" to "confaz-sector-total-uf11", finding.ruleId to finding.seriesId)
        assertContains(finding.message, "1997-03 states 227076, parts give 22707633")
    }

    @Test
    fun `reports months that copy another, negative amounts and rows it cannot place`() {
        val copied = read(sectorBook(months { month, row -> if (month == 8) listOf(1, 16, 22).forEach { row[it] -= 1000.0 } }))
        assertContains(copied.problems.single { it.ruleId == "confaz.same-as-another-month" }.message, "1997-07, 1997-08")
        val negative = read(sectorBook(months { month, row -> if (month == 8) row[18] = -5.0 }))
        assertEquals("1997-08-01 -5", negative.of("confaz-sector-itcd-uf11")[7].substringBefore(" arr"))
        assertEquals(listOf("confaz.negative"), negative.rules())
        val unknown = read(sectorBook(months() + SectorRow("BR", 199701, RONDONIA) + SectorRow("SP", 199713, RONDONIA) + SectorRow("SP", 202401, RONDONIA)))
        assertEquals(listOf("confaz.row", "confaz.row", "confaz.row"), unknown.problems.map { it.ruleId })
    }

    @Test
    fun `refuses a month stated twice with other values, and reads a repeated row once`() {
        val twice = read(sectorBook(months() + SectorRow("RO", 199701, RONDONIA)))
        assertEquals(10, twice.problems.count { it.ruleId == "confaz.duplicate" && it.periodStart == LocalDate.parse("1997-01-01") })
        assertEquals(11, twice.of("confaz-sector-icms-uf11").size)
        val repeated = read(sectorBook(months() + months(1)))
        assertEquals(listOf("confaz.repeated-row"), repeated.rules())
        assertEquals(12, repeated.of("confaz-sector-icms-uf11").size)
    }
}

private val SECTIONS = ('A'..'U').map { "$it" } + "ZZ"

/** The columns of the real workbook with one division, which is not read, and its double space. */
private val CNAE_COLUMNS = listOf(
    "id_uf", "Descrição da UF", "co_periodo", "ano", "mes", "IPVA - Total Arrecadado de IPVA", "ITCMD - Total Arrecadado de ITCMD", "TAXA - Total Arrecadado de Taxas",
    "ORTB - Total Arrecadado de Outras Receitas Tributárias", "TOTAL DA ARRECADAÇÃO DE OUTROS TRIBUTOS", "DAIC - Total Arrecadado de Dívida Ativa de ICMS",
) + SECTIONS.map { "Seção: $it - NOME" } + listOf("Divisão: 1 - AGRICULTURA", "TOTAL DO ICMS  TOTAL DA SEÇÃO", "TOTAL DA ARRECADAÇÃO ICMS + OUTROS TRIBUTOS")

private fun line(index: Int, cells: List<String?>) = """<row r="$index">""" + cells.mapIndexed { i, value ->
    val ref = Xlsx.columnLetters(i + 1) + index
    if (value == null) "" else if (value.toBigDecimalOrNull() == null) text(ref, value) else number(ref, value)
}.joinToString("") + "</row>"

/** Made-up amounts: section `A` has [base], `B` one more, and so on. */
private fun cnaeRow(state: String, month: Int, base: Int, totals: Boolean = true, change: (MutableList<Int>) -> Unit = {}): List<String?> {
    val amounts = (listOf(40, 30, 20, 10, 100, 7) + SECTIONS.indices.map { base + it } + 5).toMutableList().also(change)
    val icms = amounts.subList(6, 28).sum()
    return listOf("1", state, "$month", "${month / 100}", "${month % 100}") + amounts.map { "$it" } + if (totals) listOf("$icms", "${icms + amounts[4]}") else listOf(null, null)
}

private fun unreported(state: String, month: Int) = cnaeRow(state, month, 0, change = { it.replaceAll { 0 } })

private fun cnaeBook(rows: List<List<String?>>, columns: List<String> = CNAE_COLUMNS) = sheetsWorkbook(
    mapOf(
        "UF" to line(1, listOf("id_uf", "sg_uf", "no_uf")),
        "arrecadação" to line(1, listOf("Dados de 01/2024 a 06/2026 com pendencias.", null, null, null, null, "59723556680.780014")) + line(2, columns) +
            rows.mapIndexed { i, row -> line(i + 3, row) }.joinToString(""),
    ),
)

class ConfazCnaeServiceTest : SourceServiceContract() {
    override val service: SourceService = service("cnae")
    override val need = need("cnae", "confaz-cnae-icms-uf35", "2024-01-01", "2026-12-30")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T12:00:00Z")
    private var links = page("20260623_cnae-4.xlsx")
    private var file = cnaeBook(listOf(cnaeRow("SP", 202604, 1000), cnaeRow("SP", 202605, 2000), cnaeRow("AC", 202604, 10), cnaeRow("AC", 202605, 20)))

    override fun answer(request: SourceRequest) = if (request.uri.toString().endsWith("/cnae")) links.toByteArray() else file

    private fun read(vararg rows: List<String?>): Interpretation {
        file = cnaeBook(rows.toList())
        return service.interpret(fetch(service.plan(need).single()))
    }

    @Test
    fun `costs a page and a workbook, for thirteen lines a state`() {
        assertEquals(listOf("$SITE/cnae", "$SITE/20260623_cnae-4.xlsx"), fetch(service.plan(need).single()).map { it.retrieval.requestUrl })
        val series = confaz().series.filter { it.id.startsWith("confaz-cnae-") }
        assertEquals(13 * 27, series.size)
    }

    @Test
    fun `reads what the file states and no national figure`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(listOf("2026-04-01 1002 arrecadação!N3", "2026-05-01 2002 arrecadação!N4"), result.of("confaz-cnae-icms-manufacturing-uf35"))
        assertEquals(listOf("2026-04-01 22231 arrecadação!AI3", "2026-05-01 44231 arrecadação!AI4"), result.of("confaz-cnae-icms-uf35"))
        assertEquals("2026-04-01 22331 arrecadação!AJ3", result.of("confaz-cnae-total-uf35").first())
        assertEquals("2026-04-01 100 arrecadação!J3", result.of("confaz-cnae-other-taxes-uf35").first())
        assertEquals(setOf("35", "12"), result.candidates.map { it.seriesId.takeLast(2) }.toSet())
    }

    @Test
    fun `a month a state has not reported has no value, and one to come is no news`() {
        val result = read(
            cnaeRow("SP", 202604, 1000), cnaeRow("SP", 202605, 2000), unreported("SP", 202606), cnaeRow("AC", 202604, 10), cnaeRow("AC", 202605, 20), unreported("AC", 202606),
            cnaeRow("PR", 202604, 30), unreported("PR", 202605), unreported("PR", 202606),
        )
        assertEquals(listOf("2026-04-01"), result.candidates.filter { it.seriesId.endsWith("uf41") }.map { "${it.period.start}" }.distinct())
        assertEquals("2026-05-01", "${result.candidates.maxOf { it.period.start }}")
        assertEquals("2026-04-01", "${result.covers.single { it.seriesId == "confaz-cnae-icms-uf41" }.to}")
        assertEquals(listOf("confaz-cnae-icms-uf41", "confaz-cnae-other-taxes-uf41"), result.problems.map { it.seriesId })
        assertTrue(result.problems.all { it.ruleId == "confaz.not-reported" && "2026-05" in it.message && "2026-06" !in it.message })
    }

    @Test
    fun `a month far from those around it is kept and pointed out`() {
        // As in Santa Catarina, December 2024: most of the ICMS is not there, and the total agrees with what is.
        val result = read(*(1..8).map { cnaeRow("SC", 202400 + it, if (it == 5) 10 else 1000 + it) }.toTypedArray())
        assertEquals(8, result.of("confaz-cnae-icms-uf42").size)
        assertEquals("confaz.far-from-usual confaz-cnae-icms-uf42", result.problems.single().let { "${it.ruleId} ${it.seriesId}" })
        assertContains(result.problems.single().message, "(2024-05 has 451,")
    }

    @Test
    fun `an edition without totals gives the rest and sums nothing`() {
        val result = read(cnaeRow("SP", 202604, 1000, totals = false), cnaeRow("SP", 202605, 2000, totals = false))
        assertEquals(listOf("confaz.no-totals"), result.rules())
        assertEquals(emptyList(), result.of("confaz-cnae-icms-uf35") + result.of("confaz-cnae-total-uf35"))
        assertEquals(2, result.of("confaz-cnae-ipva-uf35").size)
        assertEquals(2, result.of("confaz-cnae-icms-trade-uf35").size)
    }

    @Test
    fun `leaves out a zero that cannot be an amount, but not one that can`() {
        val result = read(
            cnaeRow("ES", 202604, 1000) {
                it[6 + SECTIONS.indexOf("D")] = 0
                it[6 + SECTIONS.indexOf("ZZ")] = 0
            },
            cnaeRow("ES", 202605, 2000),
        )
        assertEquals(listOf("2026-05-01"), result.of("confaz-cnae-icms-electricity-gas-uf32").map { it.take(10) })
        assertEquals("2026-04-01 0", result.of("confaz-cnae-icms-unidentified-uf32").first().substringBefore(" arr"))
        assertEquals(listOf("confaz.unstated"), result.rules())
    }

    @Test
    fun `refuses unknown columns, and a page without one workbook of this site`() {
        val rows = listOf(cnaeRow("SP", 202604, 1000))
        listOf(
            cnaeBook(rows, CNAE_COLUMNS.map { it.replace("ITCMD - ", "ITBI - ") }), cnaeBook(rows, CNAE_COLUMNS.map { if (it.startsWith("Divisão")) "Seção: V - NOVA" else it }),
            cnaeBook(rows, CNAE_COLUMNS.reversed()), cnaeBook(listOf(unreported("SP", 202604))),
        ).forEach {
            file = it
            val result = service.interpret(fetch(service.plan(need).single()))
            assertEquals(listOf("confaz.layout"), result.rules())
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
        listOf("<html>Manutenção</html>", page("a.xlsx") + page("b.xlsx"), """<a href="https://example.org/a.xlsx">x</a>""", page("20260204_por-setor.xls")).forEach {
            links = it
            val artifacts = fetch(service.plan(need).single())
            assertEquals(1, artifacts.size)
            assertEquals(listOf("confaz.page"), service.interpret(artifacts).rules())
        }
    }
}
