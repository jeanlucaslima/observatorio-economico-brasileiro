package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Severity
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val API = "https://apidatalake.tesouro.gov.br/ords/siconfi/tt/dca"

/** One row as the API writes it. */
private fun row(year: Int, annex: String, column: String, code: String, name: String, value: String, state: Int = 12) =
    """{"exercicio":$year,"instituicao":"Governo do Estado do Acre","cod_ibge":$state,"uf":"AC","anexo":"$annex","rotulo":"Padrão","coluna":"$column",""" +
        """"cod_conta":"$code","conta":"${name.replace("\"", "\\\"")}","valor":$value,"populacao":829780}"""

private fun page(rows: List<String>, offset: Int = 0, more: Boolean = false) =
    """{"items":[${rows.joinToString(",")}],"hasMore":$more,"limit":5000,"offset":$offset,"count":${rows.size},"links":[{"rel":"next","href":"https://host-5hrds-scan.prosubnet.vcndados.oraclevcn.com/ords/cdwhprd/siconfi/tt/dca"}]}"""

/** Every line that [year] can have, under its spelling number [spelling], worth 1000.01, 1001.01 and so on. */
private fun accounts(year: Int, spelling: (DcaLine) -> Int): List<String> = DCA_LINES.filter { year in it.years }.mapIndexed { i, line ->
    val (code, name) = line.accounts[spelling(line)]
    val (annex, column) = if (year == 2013) line.statement.columns.first() else line.statement.columns.last()
    row(year, annex, column, code, name, "${1000 + i}.01")
}

private val LATEST = accounts(2024) { it.accounts.lastIndex }

class SiconfiDcaServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SiconfiDcaService>().single()
    override val need = need("2024-01-01", "2024-12-31", "stn-siconfi-dca-revenue-icms-uf12")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var pages = mapOf("" to page(LATEST))

    private fun need(from: String, to: String, vararg series: String) =
        SyncNeed("stn-siconfi-dca", "stn-siconfi-dca-api", series.toList(), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

    private val everything = service.datasets.single().series.map { it.seriesId }

    override fun answer(request: SourceRequest) = pages.getValue(request.uri.toString().substringAfter("&id_ente=12")).toByteArray()

    private fun read(rows: List<String>, year: Int = 2024, at: Instant = retrievedAt) = pages(mapOf("" to page(rows)), year, at)

    private fun pages(answers: Map<String, String>, year: Int = 2024, at: Instant = retrievedAt) = answers.let {
        pages = it
        service.interpret(fetch(service.plan(need("$year-01-01", "$year-12-31", "stn-siconfi-dca-expenditure-total-uf12")).single(), at))
    }

    @Test
    fun `reads the accounts of Acre exactly as served`() {
        val column = "Receitas Brutas Realizadas"
        val result = read(
            listOf(
                row(2024, "DCA-Anexo I-AB", "31/12/2024", "P1.0.0.0.0.00.00", "1.0.0.0.0.00.00 - Ativo", "11729456593.08"),
                row(2024, "DCA-Anexo I-C", column, "RO1.1.1.2.51.0.0", "1.1.1.2.51.0.0 - Imposto sobre a Propriedade de Veículos Automotores", "392621499193.15"),
                row(2024, "DCA-Anexo I-C", "Deduções - FUNDEB", "RO1.1.1.2.51.0.0", "1.1.1.2.51.0.0 - Imposto sobre a Propriedade de Veículos Automotores", "13788888.1"),
                row(2024, "DCA-Anexo I-D", "Despesas Empenhadas", "DO3.2.00.00.00.00", "3.2.00.00.00 - Juros e Encargos da Dívida", "835030629.50"),
                row(2024, "DCA-Anexo I-D", "Despesas Pagas", "DO3.2.00.00.00.00", "3.2.00.00.00 - Juros e Encargos da Dívida", "5"),
                row(2024, "DCA-Anexo I-E", "Despesas Empenhadas", "TotalDespesas", "Total Geral da Despesa", "7"),
                row(2024, "DCA-Anexo I-D", "Despesas Empenhadas", "DO4.6.00.00.00.00", " 4.6.00.00.00 - Amortização da Dívida ", "-1640625"),
            ),
        )
        assertEquals(
            mapOf(
                "stn-siconfi-dca-revenue-ipva-uf12" to ("392621499193.15" to "/items/1/valor"),
                "stn-siconfi-dca-expenditure-interest-uf12" to ("835030629.50" to "/items/3/valor"),
                "stn-siconfi-dca-expenditure-amortisation-uf12" to ("-1640625" to "/items/6/valor"),
            ),
            result.candidates.associate { it.seriesId to (it.value!!.toPlainString() to it.evidence.single().locator) },
        )
        result.candidates.forEach { assertEquals(LocalDate.parse("2024-01-01") to LocalDate.parse("2024-12-31"), it.period.start to it.period.end) }
        // The other 13 are reported and not claimed to be absent. The balance sheet, which nobody reads, is not.
        assertEquals(result.candidates.map { it.seriesId }.toSet(), result.covers.map { it.seriesId }.toSet())
        assertEquals(13, result.problems.size)
        assertEquals(setOf("stn-siconfi-dca.missing" to Severity.WARNING), result.problems.map { it.ruleId to it.severity }.toSet())
    }

    @Test
    fun `follows accounts through each of their spellings`() {
        val until2017 = accounts(2013) { 0 }
        assertTrue(until2017.any { "\"Receitas Realizadas\"" in it && "\"Anexo I-C\"" in it })
        listOf(
            2013 to until2017, 2014 to accounts(2014) { if (it.slug == "expenditure-total") 1 else 0 },
            2018 to accounts(2018) { if (it.slug == "revenue-total") 0 else if (it.accounts.size == 2) 1 else 0 },
            2021 to accounts(2021) { minOf(1, it.accounts.lastIndex) }, 2024 to LATEST,
        ).forEach { (year, rows) ->
            val result = read(rows, year)
            assertEquals(emptyList(), result.problems, "$year")
            assertEquals(16 to 16, result.candidates.size to result.covers.size)
            assertEquals(5, result.candidates.count { "-2013-2017-" in it.seriesId }.let { if (year < 2018) it else 5 - it })
        }
    }

    @Test
    fun `refuses a known code with another name, a row without a number and two rows for one account`() {
        fun only(rows: List<String>) = read(rows).let { result ->
            assertEquals(15 to 15, result.candidates.size to result.covers.size)
            result.problems.single().also { assertEquals(Severity.ERROR to LocalDate.parse("2024-01-01"), it.severity to it.periodStart) }
        }
        val renamed = only(LATEST.map { it.replace("Transferências Correntes", "Transferências") })
        assertEquals("stn-siconfi-dca.renamed" to "stn-siconfi-dca-revenue-current-transfers-uf12", renamed.ruleId to renamed.seriesId)
        assertEquals("stn-siconfi-dca.value", only(LATEST.map { it.replace("1000.01", "null") }).ruleId)
        val twice = only(LATEST + LATEST.first())
        assertEquals("stn-siconfi-dca.duplicate" to "/items/16", twice.ruleId to twice.evidence.single().locator)
    }

    @Test
    fun `claims nothing about a state that did not declare`() {
        val result = read(emptyList())
        assertEquals(0 to 0, result.candidates.size to result.covers.size)
        assertEquals(Severity.WARNING to "No accounts of Acre (12) for 2024", result.problems.single().let { it.severity to it.message })
        assertEquals(Severity.INFO, read(emptyList(), 2026).problems.single().severity)
        assertEquals(Severity.WARNING, read(emptyList(), 2026, Instant.parse("2027-01-01T12:00:00Z")).problems.single().severity)
    }

    @Test
    fun `asks for further pages at the public address and reads them together`() {
        val split = mapOf("" to page(LATEST.take(10), more = true), "&offset=10" to page(LATEST.drop(10), offset = 10))
        pages = split
        val group = fetch(service.plan(need).single())
        assertEquals(listOf("$API?an_exercicio=2024&id_ente=12", "$API?an_exercicio=2024&id_ente=12&offset=10"), group.map { it.retrieval.requestUrl })
        val result = pages(split)
        assertEquals(16 to 0, result.candidates.size to result.problems.size)
        assertEquals("r2" to "/items/5/valor", result.candidates.last().evidence.single().let { it.retrievalId to it.locator })
        assertEquals("stn-siconfi-dca.pages", service.interpret(group.take(1)).problems.single().ruleId)

        // No more than 25,000 rows, even if the API never stops saying that there are more.
        val full = page(List(5000) { LATEST.first() }, more = true)
        pages = (0..4).associate { (if (it == 0) "" else "&offset=${it * 5000}") to full.replace("\"offset\":0", "\"offset\":${it * 5000}") }
        val endless = fetch(service.plan(need).single())
        assertEquals(5, endless.size)
        assertEquals(0 to "stn-siconfi-dca.pages", service.interpret(endless).let { it.candidates.size to it.problems.single().ruleId })
    }

    @Test
    fun `refuses answers for another state or year and anything that is not a whole page`() {
        listOf(
            page(LATEST.map { it.replace("\"cod_ibge\":12", "\"cod_ibge\":13") }), page(LATEST.map { it.replace("\"exercicio\":2024", "\"exercicio\":2023") }),
            page(LATEST).dropLast(20), page(LATEST).replace("\"count\":16", "\"count\":17"), page(LATEST, offset = 5), "<html>", "{}", "",
        ).forEach {
            val result = pages(mapOf("" to it))
            assertEquals(Triple(0, 0, Severity.ERROR), Triple(result.candidates.size, result.covers.size, result.problems.single().severity))
        }
    }

    @Test
    fun `asks once per state and year`() {
        assertEquals(27 * 21, everything.size)
        fun requests(from: String, to: String, vararg series: String) = service.plan(need(from, to, *series)).flatMap { it.requests }.map { it.uri.toString() }.also { assertEquals(it.distinct(), it) }
        val all = everything.toTypedArray()
        assertEquals(27 * 13, requests("2013-01-01", "2025-12-31", *all).size)
        assertEquals(27 * 7, requests("2013-01-01", "2019-12-31", *all).size)
        assertEquals(27 * 6, requests("2020-01-01", "2025-12-31", *all).size)
        // Without --from, needs are formed per start of coverage. There must be one, or answers would be fetched twice.
        assertEquals(setOf(LocalDate.parse("2013-01-01")), service.datasets.single().series.map { it.coverage.from }.toSet())
        assertEquals(listOf(2016, 2017).map { "$API?an_exercicio=$it&id_ente=35" }, requests("2016-01-01", "2020-12-31", "stn-siconfi-dca-revenue-icms-2013-2017-uf35"))
        assertEquals(16, service.plan(need).single().seriesIds.size)
    }

    @Test
    fun `expects only the years a series has`() {
        fun years(series: String) = service.datasets.single().series.single { it.seriesId == series }.let {
            it.calendar.periods(it.coverage.from, it.coverage.through ?: LocalDate.parse("2025-12-31")).periods.map { period -> period.period.start.year }
        }
        assertEquals((2013..2017).toList(), years("stn-siconfi-dca-revenue-icms-2013-2017-uf12"))
        assertEquals((2018..2025).toList(), years("stn-siconfi-dca-revenue-icms-uf12"))
        assertEquals((2013..2025).toList(), years("stn-siconfi-dca-revenue-total-uf12"))
    }

    @Test
    fun `the states' accounts are ingested by name only, never by a run that names nothing`() {
        val portfolio = Portfolio()
        val accounts = portfolio.series.filter { it.datasetId == "stn-siconfi-dca" }.map { it.id }.toSet()
        assertEquals(567, accounts.size)
        val reports = portfolio.series.filter { it.datasetId == "stn-siconfi-rgf" }.map { it.id }.toSet()
        assertEquals(270, reports.size)
        val capitals = portfolio.series.filter { it.datasetId.startsWith("stn-siconfi-") && it.datasetId.endsWith("-capitals") }.map { it.id }.toSet()
        val union = portfolio.series.filter { it.datasetId.startsWith("stn-siconfi-") && it.datasetId.endsWith("-union") }.map { it.id }.toSet()
        assertEquals(23, union.size)
        assertEquals(accounts + reports + capitals + union, portfolio.onRequest.filter { it.startsWith("stn-siconfi-") }.toSet())
        // Credit by state and by modality, and all but the headlines of the fourth round of SGS series, are asked for by name too, as is
        // all of the fifth to seventh: the public sector by level of government, the detail of the balance of payments and that of new lending,
        // with formal jobs by section of the economy and household disposable income.
        assertEquals(81 + 47 + 131 + 103 + 73 + 63 + 13 + 3, (portfolio.onRequest - accounts - reports).count { it.startsWith("bcb-sgs-") })
        // And the ONS's inflow energy and marginal cost: 50 yearly files in a full run.
        assertEquals(32, portfolio.onRequest.count { it.startsWith("ons-") })
        // The ANP's available gas waits for its meaning to be known.
        assertEquals(22, portfolio.onRequest.count { it.startsWith("anp-gas-available-") })
        // And the SENATRAN's fleet: a page for each year and a workbook for each month.
        assertEquals(252, portfolio.onRequest.count { it.startsWith("senatran-") })
        // And the social security yearbooks, which come out once a year.
        assertEquals(156, portfolio.onRequest.count { it.startsWith("mps-benefits-") })
        // And SIDRA's 144 ended municipal price series, the labour survey of the capitals but for unemployment (81),
        // the parts of the construction cost (4) and the construction survey (232). Then the company register but
        // Brazil's totals (189 by state, 3192 and 560 by section, 196 of 2006 to 2021), the census totals (448) and
        // the capitals' population estimates (27) and the hides and eggs of the livestock surveys (2).
        val sidra = portfolio.onRequest.count { it.startsWith("ibge-sidra-") }
        assertEquals(144 + 81 + 4 + 232 + 189 + 3192 + 560 + 196 + 448 + 27 + 2, sidra)
        // And the MDIC's trade with each partner: a workbook for each flow and partner.
        assertEquals(32, portfolio.onRequest.count { it.startsWith("mdic-comex-") })
        // And Ipeadata's series, Ipea's own and the six of the Novo CAGED: metadata and values of each.
        assertEquals(51, portfolio.onRequest.count { it.startsWith("ipea-") })
        // And the Banco Central's intrabank operations (10) and Pix fraud statistics (21).
        assertEquals(31, portfolio.onRequest.count { it.startsWith("bcb-p") })
        // And IF.data's figures of 87 institutions, eight of each.
        assertEquals(87 * 8, portfolio.onRequest.count { it.startsWith("bcb-ifdata-") })
        assertEquals((10 + 13) * 27, portfolio.onRequest.count { it.startsWith("confaz-") })
        // And the whole Focus survey: 22 target years of eight measures, 11 of unemployment, 27 of three fiscal ones, 20 of gross debt and the two of the next 12 months.
        assertEquals(22 * 8 + 11 + 27 * 3 + 20 + 2, portfolio.onRequest.count { it.startsWith("bcb-focus-") })
        assertEquals(567 + 270 + capitals.size + union.size + 81 + 47 + 131 + 103 + 73 + 63 + 13 + 3 + 32 + 22 + 252 + 156 + sidra + 32 + 51 + 31 + 87 * 8 + 290 + 621, portfolio.onRequest.size)
        // As the run plans it: needs of one distribution that ask for the same addresses are asked for once.
        val nightly = portfolio.services.sumOf { service ->
            service.datasets.sumOf { dataset ->
                dataset.series.filter { it.seriesId !in portfolio.onRequest }.groupBy { it.distributionId to it.coverage.from }.entries.map { (shared, described) ->
                    shared.first to service.plan(SyncNeed(dataset.dataset.id, shared.first, described.map { it.seriesId }, shared.second, LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED)))
                        .map { group -> group.requests.map { it.uri } }
                }.distinct().sumOf { (_, asked) -> asked.sumOf { it.size } }
            }
        }
        // First requests only: pages that lead to a file add a few more. A run may make 500.
        assertTrue(nightly <= 430, "A run that names no series plans $nightly requests")
    }
}
