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

private const val API = "https://apidatalake.tesouro.gov.br/ords/siconfi/tt/rgf"
private const val PREFIX = "stn-siconfi-rgf-"

/**
 * The recorded answers are the API's of 2026-12-30, cut down to the rows of debt, net debt, revenue, their ratios and total personnel
 * expenditure, with `count` set to match and without `links`. The rows are as served.
 */
class SiconfiRgfServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<SiconfiRgfService>().single()
    override val need = need("2025-01-01", "2025-12-31", "${PREFIX}debt-consolidated-uf12")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:30:00Z")
    private var text = recorded("ac-2025")

    private fun recorded(name: String) = checkNotNull(javaClass.getResource("/recorded/siconfi-rgf-$name.json")) { name }.readText()

    private fun need(from: String, to: String, vararg series: String) =
        SyncNeed("stn-siconfi-rgf", "stn-siconfi-rgf-api", series.toList(), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

    override fun answer(request: SourceRequest) = text.toByteArray()

    private fun read(answer: String, year: Int = 2025, state: String = "12") = answer.let {
        text = it
        service.interpret(fetch(service.plan(need("$year-01-01", "$year-12-31", "${PREFIX}debt-consolidated-uf$state")).single()))
    }

    private fun values(name: String, year: Int, state: String) = read(recorded(name), year, state).also { result ->
        result.candidates.forEach { assertEquals(LocalDate.of(year, 1, 1) to LocalDate.of(year, 12, 31), it.period.start to it.period.end) }
        assertEquals(result.candidates.map { it.seriesId }, result.covers.map { it.seriesId })
    }.let { result -> result.candidates.associate { it.seriesId.removePrefix(PREFIX).removeSuffix("-uf$state") to it.value!!.toPlainString() } to result.problems }

    @Test
    fun `reads the position at the end of the year from each layout of the report`() {
        // Until 2016 both ratios are over net current revenue.
        assertEquals(
            mapOf(
                "debt-consolidated" to "269025604839.88", "debt-consolidated-net" to "235645413306.23", "net-current-revenue" to "140398953319.01",
                "debt-consolidated-net-ratio-2015-2019" to "167.84", "personnel-executive" to "64974618721.82", "personnel-executive-ratio-2015-2016" to "46.28",
            ) to emptyList(),
            values("sp-2015", 2015, "35"),
        )
        // From 2020 each is over a revenue of its own. In this year alone the name of one says "PARA PARA".
        assertEquals(
            mapOf(
                "debt-consolidated" to "328439772752.97", "debt-consolidated-net" to "274907386935.5", "net-current-revenue" to "165229897154.96",
                "net-current-revenue-adjusted-debt" to "165117514742.53", "debt-consolidated-net-ratio" to "166.49",
                "net-current-revenue-adjusted-personnel" to "164892618275.53", "personnel-executive" to "74992612397.39", "personnel-executive-ratio" to "45.48",
            ) to emptyList(),
            values("sp-2020", 2020, "35"),
        )
        values("ac-2025", 2025, "12").let { (values, problems) ->
            assertEquals(8 to 0, values.size to problems.size)
            assertEquals(listOf("13.23", "47.99"), listOf("debt-consolidated-net-ratio", "personnel-executive-ratio").map { values[it] })
        }
    }

    @Test
    fun `keeps a net debt below zero and leaves out one that the state did not fill in`() {
        val (cash, none) = values("mt-2022", 2022, "51")
        assertEquals(emptyList(), none)
        assertEquals(listOf("-7186553063.55", "-24.48"), listOf("debt-consolidated-net", "debt-consolidated-net-ratio").map { cash[it] })

        // The report has these of Amapá for the first eight months only, and those must not pass for the year's.
        val (values, problems) = values("ap-2017", 2017, "16")
        assertEquals(setOf("debt-consolidated", "net-current-revenue", "net-current-revenue-adjusted-personnel", "personnel-executive", "personnel-executive-ratio"), values.keys)
        assertEquals(
            listOf("debt-consolidated-net", "debt-consolidated-net-ratio-2015-2019").map { Triple("stn-siconfi-rgf.missing", Severity.WARNING, "$PREFIX$it-uf16") },
            problems.map { Triple(it.ruleId, it.severity, it.seriesId) },
        )
    }

    @Test
    fun `refuses names, labels and values it does not know`() {
        val answer = recorded("ac-2025")
        fun only(changed: String) = read(changed).let { result ->
            assertTrue(changed != answer)
            assertEquals(7 to 7, result.candidates.size to result.covers.size)
            result.problems.single().also { assertEquals(Severity.ERROR, it.severity) }.let { it.ruleId.removePrefix("stn-siconfi-rgf.") to it.seriesId!!.removePrefix(PREFIX) }
        }
        val row = answer.lines().single { "\"PercentualDaDCLSobreARCL\"" in it && "3º" in it }.substringBefore("}") + "}"
        // The name of until 2019: a share of another revenue.
        assertEquals("renamed" to "debt-consolidated-net-ratio-uf12", only(answer.replace("% da DCL sobre a RCL AJUSTADA (III/VI)", "% da DCL sobre a RCL (III/RCL)")))
        assertEquals("unknown" to "debt-consolidated-net-ratio-uf12", only(answer.replace(row, row.replace("\"Padrão\"", "\"Outro\""))))
        assertEquals("value" to "debt-consolidated-net-ratio-uf12", only(answer.replace(row, row.replace(Regex("\"valor\":[^,}]+"), "\"valor\":null"))))
        val count = Regex("\"count\":(\\d+)").find(answer)!!.groupValues[1].toInt()
        assertEquals("duplicate" to "debt-consolidated-net-ratio-uf12", only(answer.replace(row, "$row,$row").replace("\"count\":$count", "\"count\":${count + 1}")))
    }

    @Test
    fun `refuses another period, branch, state or year`() {
        val answer = recorded("ac-2025")
        listOf("\"periodo\":3" to "\"periodo\":2", "\"periodicidade\":\"Q\"" to "\"periodicidade\":\"S\"", "\"co_poder\":\"E\"" to "\"co_poder\":\"L\"", "\"cod_ibge\":12" to "\"cod_ibge\":13", "\"exercicio\":2025" to "\"exercicio\":2024")
            .forEach { (from, to) ->
                assertTrue(from in answer, from)
                val result = read(answer.replaceFirst(from, to))
                assertEquals(Triple(0, 0, "stn-siconfi-rgf.layout"), Triple(result.candidates.size, result.covers.size, result.problems.single().ruleId))
            }
    }

    @Test
    fun `claims nothing about a report that is not there`() {
        val empty = """{"items":[],"hasMore":false,"limit":5000,"offset":0,"count":0}"""
        assertEquals(Severity.INFO to "No fiscal management report of Acre (12) for 2026", read(empty, 2026).problems.single().let { it.severity to it.message })
        assertEquals(Severity.WARNING, read(empty, 2024).also { assertEquals(0 to 0, it.candidates.size to it.covers.size) }.problems.single().severity)
    }

    @Test
    fun `asks once per state and year, for both annexes`() {
        val series = service.datasets.single().series
        assertEquals(27 * 10, series.size)
        fun requests(from: String, to: String, vararg wanted: String) = service.plan(need(from, to, *wanted)).flatMap { it.requests }.map { it.uri.toString() }
        val all = requests("2015-01-01", "2025-12-31", *series.map { it.seriesId }.toTypedArray())
        assertEquals(27 * 11, all.distinct().size)
        assertEquals(all.distinct(), all)
        assertEquals(setOf(LocalDate.parse("2015-01-01")), series.map { it.coverage.from }.toSet())
        assertEquals(
            listOf("$API?an_exercicio=2016&in_periodicidade=Q&nr_periodo=3&co_tipo_demonstrativo=RGF&co_poder=E&id_ente=35"),
            requests("2016-01-01", "2020-12-31", "${PREFIX}personnel-executive-ratio-2015-2016-uf35"),
        )
        fun years(slug: String) = series.single { it.seriesId == "$PREFIX$slug-uf12" }.let {
            it.calendar.periods(it.coverage.from, it.coverage.through ?: LocalDate.parse("2025-12-31")).periods.map { period -> period.period.start.year }
        }
        assertEquals((2015..2019).toList() to (2020..2025).toList(), years("debt-consolidated-net-ratio-2015-2019") to years("debt-consolidated-net-ratio"))
        assertEquals((2015..2016).toList() to (2017..2025).toList(), years("personnel-executive-ratio-2015-2016") to years("personnel-executive-ratio"))
    }
}
