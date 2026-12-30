package observatorio.connectors

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.MissingReason
import observatorio.knowledge.Retrieval
import observatorio.knowledge.ValueKind
import observatorio.source.Artifact
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.NoExpectation
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed
import observatorio.source.Unscheduled

private const val API = "https://apisidra.ibge.gov.br"
private val AT: Instant = Instant.parse("2026-12-30T12:00:00Z")

private fun recorded(name: String): ByteArray = checkNotNull(object {}.javaClass.getResource("/recorded/$name")) { name }.readBytes()

private fun table(number: Int, period: SidraPeriod, vararg variables: Pair<String, SidraVariable>, distribution: String = "api-$number") = SidraTable(
    number, Dataset("t$number", "$number", "Table $number", "ibge"), Distribution(distribution, "t$number", "SIDRA", API),
    variables.map { (id, _) ->
        SeriesDescriptor(
            id, distribution, EveryMonths(period.months), Unscheduled(NoExpectation.IRREGULAR), HistoricalCoverage(LocalDate.parse("2000-01-01")),
            RevisionPolicy(RevisionScope.None, Duration.ofDays(30)), Duration.ofDays(1),
        )
    },
    variables.toMap(), period,
)

private fun need(table: SidraTable, from: String, to: String, series: List<String> = table.variables.keys.toList()) =
    SyncNeed(table.dataset.id, table.distribution.id, series, LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

private fun SidraTable.urls(from: String, to: String, series: List<String> = variables.keys.toList()) =
    SidraService(listOf(this)).plan(need(this, from, to, series)).map { it.requests.single().uri.toString().removePrefix("$API/values") }

/** [path] is what follows `/values` in the request. */
private fun SidraTable.read(path: String, bytes: ByteArray): Interpretation = SidraService(listOf(this)).interpret(
    listOf(Artifact(Retrieval("r", dataset.id, distribution.id, AT, "$API/values$path", "h", httpStatus = 200), bytes)),
)

private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start}..${it.period.end} ${it.value?.toPlainString()}" }

private fun assertRefused(result: Interpretation) {
    assertEquals(Triple(0, 0, 1), Triple(result.candidates.size, result.covers.size, result.problems.size))
    assertEquals("ibge-sidra.layout", result.problems.single().ruleId)
}

private val unemployment = table(4099, SidraPeriod.QUARTER, "br" to SidraVariable(4099, "%"))
private val unemploymentByState = table(
    4099, SidraPeriod.QUARTER,
    "rj" to SidraVariable(4099, "%", state = "33"), "sp" to SidraVariable(4099, "%", state = "35"),
    "sp-under" to SidraVariable(4118, "%", state = "35"), distribution = "api-4099-states",
)
private val population = table(6579, SidraPeriod.YEAR, "people" to SidraVariable(9324, "Pessoas"))
private val retail = table(
    8880, SidraPeriod.MONTH,
    "volume" to SidraVariable(7170, "Número-índice", mapOf(11046 to 56734)),
    "change" to SidraVariable(11708, "%", mapOf(11046 to 56733)),
)
private val crops = table(
    5457, SidraPeriod.YEAR,
    "soy-pb" to SidraVariable(216, "Hectares", mapOf(782 to 40124), "25"),
    "wheat-sp" to SidraVariable(216, "Hectares", mapOf(782 to 40127), "35"),
)

/**
 * Against answers recorded on 2026-12-30. Those not taken from exactly the request in the test:
 *
 * - `sidra-4093-quarterly-n3-classified.json`: /t/4093/n3/all/v/12466/p/last%201/c2/6794
 * - `sidra-8880-monthly-n1-categories.json`: /t/8880/n1/all/v/7170,11708/p/last%202/c11046/56733,56734
 * - `sidra-9514-yearly-n1-three-classifications.json`: /t/9514/n1/all/v/93/p/last%201/c2/6794/c287/100362/c286/113635
 * - `sidra-6381-moving-quarter.json`: /t/6381/n1/all/v/4099/p/last%202
 */
class SidraShapesTest : SourceServiceContract() {
    override val service = SidraService(listOf(unemployment, unemploymentByState, population))
    override val need = need(unemploymentByState, "2026-04-01", "2026-09-30")
    override val retrievedAt = AT

    // https://apisidra.ibge.gov.br/values/t/4099/n3/all/v/4099,4118/p/202602-202603
    override fun answer(request: SourceRequest) = recorded("sidra-4099-quarterly-n3.json")

    @Test
    fun `reads quarters`() {
        val path = unemployment.urls("2012-01-01", "2026-09-30").single()
        assertEquals("/t/4099/n1/all/v/4099/p/201201-202603", path)
        val result = unemployment.read(path, recorded("sidra-4099-quarterly-n1.json"))
        assertEquals(emptyList(), result.problems)
        assertEquals(59, result.candidates.size)
        assertEquals("br 2012-01-01..2012-03-31 8.0", result.values().first())
        assertEquals("br 2026-07-01..2026-09-30", result.values().last().substringBeforeLast(" "))
        assertEquals("/1/V", result.candidates.first().evidence.single().locator)
        assertEquals(listOf("2012-01-01" to "2026-07-01"), result.covers.map { it.from.toString() to it.to.toString() })
    }

    @Test
    fun `widens a window to whole periods`() {
        assertEquals(listOf("/t/4099/n1/all/v/4099/p/202601-202604"), unemployment.urls("2026-02-10", "2026-10-01"))
        val group = SidraService(listOf(population)).plan(need(population, "2025-05-05", "2026-02-01")).single()
        assertEquals("2025-01-01" to "2026-12-31", group.from.toString() to group.to.toString())
    }

    @Test
    fun `reads years, and claims the ones that are not there`() {
        val path = population.urls("2001-01-01", "2026-12-31").single()
        assertEquals("/t/6579/n1/all/v/9324/p/2001-2026", path)
        val result = population.read(path, recorded("sidra-6579-yearly-n1.json"))
        assertEquals(emptyList(), result.problems)
        assertEquals(22, result.candidates.size)
        assertEquals("people 2001-01-01..2001-12-31 172385826", result.values().first())
        assertTrue(result.candidates.none { it.period.start.year == 2022 })
        assertEquals(listOf("2001-01-01" to "2026-01-01"), result.covers.map { it.from.toString() to it.to.toString() })
        // https://apisidra.ibge.gov.br/values/t/6579/n1/all/v/9324/p/2022-2023
        val empty = population.read("/t/6579/n1/all/v/9324/p/2022-2023", recorded("sidra-6579-yearly-empty.json"))
        assertEquals(Triple(0, 1, 0), Triple(empty.candidates.size, empty.covers.size, empty.problems.size))
    }

    @Test
    fun `reads the configured states and ignores the others`() {
        val path = unemploymentByState.urls("2026-04-01", "2026-09-30").single()
        assertEquals("/t/4099/n3/all/v/4099,4118/p/202602-202603", path)
        val result = unemploymentByState.read(path, recorded("sidra-4099-quarterly-n3.json"))
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "rj 2026-04-01..2026-06-30 7.1", "rj 2026-07-01..2026-09-30 6.9", "sp 2026-04-01..2026-06-30 5.4",
                "sp 2026-07-01..2026-09-30 5.4", "sp-under 2026-04-01..2026-06-30 10.3", "sp-under 2026-07-01..2026-09-30 11.0",
            ),
            result.values(),
        )
        assertEquals("/73/V", result.candidates.first().evidence.single().locator)
        assertEquals(setOf("rj", "sp", "sp-under"), result.covers.map { it.seriesId }.toSet())
    }

    @Test
    fun `a group names every series its answer will be read for`() {
        val group = SidraService(listOf(unemploymentByState)).plan(need(unemploymentByState, "2026-04-01", "2026-09-30", listOf("sp"))).single()
        assertEquals(listOf("sp", "rj"), group.seriesIds)
        val path = group.requests.single().uri.toString().removePrefix("$API/values")
        assertEquals("/t/4099/n3/all/v/4099/p/202602-202603", path)
        assertEquals(setOf("sp", "rj"), unemploymentByState.read(path, "[${header("Trimestre", state = true)}]".toByteArray()).covers.map { it.seriesId }.toSet())
    }

    @Test
    fun `keeps to the series among all combinations of categories`() {
        val path = retail.urls("2026-09-01", "2026-10-31").single()
        assertEquals("/t/8880/n1/all/v/7170,11708/p/202609-202610/c11046/56734,56733", path)
        val result = retail.read(path, recorded("sidra-8880-monthly-n1-categories.json"))
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "volume 2026-09-01..2026-09-30 108.91595", "volume 2026-10-01..2026-10-31 109.00657",
                "change 2026-09-01..2026-09-30 1.0", "change 2026-10-01..2026-10-31 0.6",
            ),
            result.values(),
        )
        assertEquals(listOf("/2/V", "/4/V", "/5/V", "/7/V"), result.candidates.map { it.evidence.single().locator })
    }

    @Test
    fun `reads several classifications in the order of the request`() {
        val census = table(9514, SidraPeriod.YEAR, "all" to SidraVariable(93, "Pessoas", mapOf(287 to 100362, 2 to 6794, 286 to 113635)))
        assertEquals("/t/9514/n1/all/v/93/p/2022-2022/c2/6794/c286/113635/c287/100362", census.urls("2022-01-01", "2022-12-31").single())
        val bytes = recorded("sidra-9514-yearly-n1-three-classifications.json")
        val result = census.read("/t/9514/n1/all/v/93/p/2022-2022/c2/6794/c287/100362/c286/113635", bytes)
        assertEquals(listOf("all 2022-01-01..2022-12-31 203080756"), result.values())
        // Read in another order than they were asked for, the categories do not match.
        val swapped = census.read("/t/9514/n1/all/v/93/p/2022-2022/c2/6794/c286/113635/c287/100362", bytes)
        assertEquals(0 to listOf("ibge-sidra.coordinate"), swapped.candidates.size to swapped.problems.map { it.ruleId })
    }

    @Test
    fun `reads states and a classification together`() {
        val informality = table(4093, SidraPeriod.QUARTER, "ro" to SidraVariable(12466, "%", mapOf(2 to 6794), "11"))
        val path = informality.urls("2026-07-01", "2026-09-30").single()
        assertEquals("/t/4093/n3/all/v/12466/p/202603-202603/c2/6794", path)
        val result = informality.read(path, recorded("sidra-4093-quarterly-n3-classified.json"))
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("ro 2026-07-01..2026-09-30 42.8"), result.values())
    }

    @Test
    fun `a dash is missing, not zero`() {
        val path = crops.urls("2024-01-01", "2024-12-31").single()
        // https://apisidra.ibge.gov.br/values/t/5457/n3/all/v/216/p/2024-2024/c782/40124,40127
        assertEquals("/t/5457/n3/all/v/216/p/2024-2024/c782/40124,40127", path)
        val result = crops.read(path, recorded("sidra-5457-yearly-n3-classified.json"))
        assertEquals(emptyList(), result.problems)
        val (soy, wheat) = result.candidates
        assertEquals(Triple("soy-pb", ValueKind.MISSING, MissingReason.UNAVAILABLE), Triple(soy.seriesId, soy.kind, soy.missingReason))
        assertNull(soy.value)
        assertEquals("wheat-sp" to "141894", wheat.seriesId to wheat.value!!.toPlainString())
    }

    @Test
    fun `reads the other symbols, and reports unknown ones by period`() {
        val informality = table(4093, SidraPeriod.QUARTER, "informal" to SidraVariable(12466, "%", mapOf(2 to 6794)))
        val path = "/t/4093/n1/all/v/12466/p/201501-201601/c2/6794"
        val text = recorded("sidra-4093-quarterly-n1-start.json").decodeToString()
        val result = informality.read(path, text.toByteArray())
        assertEquals(emptyList(), result.problems)
        assertEquals(3, result.candidates.count { it.missingReason == MissingReason.UNAVAILABLE })
        assertEquals("informal 2015-10-01..2015-12-31 38.3", result.values()[3])

        fun first(symbol: String) = informality.read(path, text.replaceFirst("\"...\"", "\"$symbol\"").toByteArray())
        assertEquals(MissingReason.UNAVAILABLE, first("..").candidates.first().missingReason)
        assertEquals(MissingReason.SUPPRESSED, first("X").candidates.first().missingReason)
        listOf("--", "x", "1,5", "").map(::first).forEach {
            assertEquals(listOf("ibge-sidra.value" to LocalDate.parse("2015-01-01")), it.problems.map { p -> p.ruleId to p.periodStart })
            assertEquals(4, it.candidates.size)
        }
    }

    @Test
    fun `anything that was not asked for is a problem`() {
        val asked = "/t/8880/n1/all/v/7170,11708/p/202609-202610/c11046/56734,56733"
        val text = recorded("sidra-8880-monthly-n1-categories.json").decodeToString()
        fun rules(result: Interpretation) = result.problems.map { it.ruleId }.distinct()
        assertEquals(listOf("ibge-sidra.coordinate"), rules(retail.read(asked, text.replace("\"56734\"", "\"56735\"").toByteArray())))
        assertEquals(listOf("ibge-sidra.variable"), rules(retail.read(asked, text.replace("\"7170\"", "\"7171\"").toByteArray())))
        assertEquals(listOf("ibge-sidra.month"), rules(retail.read(asked, text.replace("\"202610\"", "\"202611\"").toByteArray())))

        val states = recorded("sidra-4099-quarterly-n3.json").decodeToString().replace("\"D1C\": \"53\"", "\"D1C\": \"54\"")
        val result = unemploymentByState.read("/t/4099/n3/all/v/4099,4118/p/202602-202603", states.toByteArray())
        assertEquals(List(4) { "ibge-sidra.coordinate" }, result.problems.map { it.ruleId })
        assertEquals(6, result.candidates.size)
    }

    @Test
    fun `refuses another unit`() {
        val text = recorded("sidra-6579-yearly-n1.json").decodeToString().replaceFirst("\"MN\": \"Pessoas\"", "\"MN\": \"Mil pessoas\"")
        val result = population.read("/t/6579/n1/all/v/9324/p/2001-2026", text.toByteArray())
        assertEquals(listOf("ibge-sidra.unit" to LocalDate.parse("2001-01-01")), result.problems.map { it.ruleId to it.periodStart })
        assertEquals(21, result.candidates.size)
    }

    @Test
    fun `refuses periods of another kind, above all moving quarters`() {
        val moving = recorded("sidra-6381-moving-quarter.json")
        SidraPeriod.entries.forEach { period ->
            val codes = if (period == SidraPeriod.YEAR) "2026-2026" else "202601-202604"
            fun read(bytes: ByteArray) = table(4099, period, "s" to SidraVariable(4099, "%")).read("/t/4099/n1/all/v/4099/p/$codes", bytes)
            assertRefused(read(moving))
            listOf("Mês", "Trimestre", "Ano").forEach { label ->
                val result = read("[${header(label)}]".toByteArray())
                if ("$label (Código)" == period.label) assertEquals(1, result.covers.size) else assertRefused(result)
            }
        }
    }

    @Test
    fun `refuses another territorial level or number of classifications`() {
        assertRefused(unemployment.read("/t/4099/n1/all/v/4099/p/202602-202603", recorded("sidra-4099-quarterly-n3.json")))
        assertRefused(unemploymentByState.read("/t/4099/n3/all/v/4099,4118/p/202602-202603", recorded("sidra-4099-quarterly-n1.json")))
        assertRefused(unemployment.read("/t/4099/n1/all/v/4099/p/202602-202603", recorded("sidra-4093-quarterly-n1-start.json")))
    }

    @Test
    fun `refuses malformed period codes`() {
        listOf("202600", "202605", "202613", "2026", "20263", "2026-3", "").forEach { assertNull(SidraPeriod.QUARTER.parse(it), it) }
        listOf("202600", "202613", "2026", "").forEach { assertNull(SidraPeriod.MONTH.parse(it), it) }
        listOf("202601", "26", "").forEach { assertNull(SidraPeriod.YEAR.parse(it), it) }
        val text = recorded("sidra-4099-quarterly-n1.json").decodeToString().replace("\"202603\"", "\"202613\"")
        val result = unemployment.read("/t/4099/n1/all/v/4099/p/201201-202603", text.toByteArray())
        assertEquals(listOf("ibge-sidra.quarter" to null), result.problems.map { it.ruleId to it.periodStart })
        assertEquals(58, result.candidates.size)
    }

    @Test
    fun `splits windows that would give too many values`() {
        // 27 states and 10 variables are 270 values a month, so 74 months fit into 20,000.
        val wide = table(1, SidraPeriod.MONTH, *(1..10).map { "s$it" to SidraVariable(it, "%", state = "35") }.toTypedArray())
        val groups = SidraService(listOf(wide)).plan(need(wide, "2012-01-01", "2026-11-30"))
        assertEquals(
            listOf("2012-01-01" to "2018-02-28", "2018-03-01" to "2024-04-30", "2024-05-01" to "2026-11-30"),
            groups.map { it.from.toString() to it.to.toString() },
        )
        assertEquals(listOf("201201-201802", "201803-202404", "202405-202611"), groups.map { it.requests.single().uri.toString().substringAfterLast("/") })

        // Categories count too: 2 variables of 2 categories in 27 states are 108 values, so 185 quarters fit.
        val byCategory = table(
            2, SidraPeriod.QUARTER, "a" to SidraVariable(1, "%", mapOf(3 to 1), "35"), "b" to SidraVariable(2, "%", mapOf(3 to 2), "35"),
        )
        assertEquals(listOf("190001-194601", "194602-199202", "199203-202604"), byCategory.urls("1900-01-01", "2026-12-31").map { it.split("/")[8] })

        val tooWide = table(3, SidraPeriod.YEAR, *(1..741).map { "s$it" to SidraVariable(it, "%", state = "35") }.toTypedArray())
        assertFailsWith<IllegalArgumentException> { tooWide.urls("2026-01-01", "2026-12-31") }
    }

    @Test
    fun `asks for and reads table 1737 as before`() {
        val service = Portfolio().services.filterIsInstance<SidraService>().single()
        val need = SyncNeed(
            "ibge-sidra-1737", "ibge-sidra-1737-api", listOf("ibge-sidra-1737-2265"), LocalDate.parse("1979-12-01"), LocalDate.parse("2026-12-31"),
            setOf(NeedReason.REQUESTED),
        )
        val group = service.plan(need).single()
        assertEquals("$API/values/t/1737/n1/all/v/2265/p/197912-202612", group.requests.single().uri.toString())
        assertEquals(need.seriesIds, group.seriesIds)
        assertEquals("1", service.interpreter.version)
    }

    @Test
    fun `serves one table to states and country as two distributions of a dataset`() {
        val both = service.datasets.single { it.dataset.id == "t4099" }
        assertEquals(listOf("api-4099", "api-4099-states"), both.distributions.map { it.distribution.id })
        assertEquals(4, both.series.size)
        // An answer is only read as what its own distribution asks for.
        assertFailsWith<IllegalStateException> { unemployment.read("/t/4099/n3/all/v/4099/p/202602-202603", recorded("sidra-4099-quarterly-n3.json")) }
        assertFailsWith<IllegalStateException> { unemployment.read("/t/6381/n1/all/v/4099/p/202602-202603", recorded("sidra-4099-quarterly-n1.json")) }
        assertFailsWith<IllegalStateException> { unemployment.read("/t/4099/n1/all/v/4099,4118/p/202602-202603", recorded("sidra-4099-quarterly-n1.json")) }
    }

    @Test
    fun `refuses tables whose series cannot share requests`() {
        val national = "a" to SidraVariable(1, "%")
        assertFailsWith<IllegalArgumentException> { table(1, SidraPeriod.YEAR, national, "b" to SidraVariable(1, "%", state = "35")) }
        assertFailsWith<IllegalArgumentException> { table(1, SidraPeriod.YEAR, national, "b" to SidraVariable(2, "%", mapOf(2 to 1))) }
        assertFailsWith<IllegalArgumentException> { table(1, SidraPeriod.YEAR, national, "b" to SidraVariable(1, "Pessoas")) }
        assertFailsWith<IllegalArgumentException> { table(1, SidraPeriod.YEAR, "a" to SidraVariable(1, "%", state = "SP")) }
    }

    private fun header(period: String, state: Boolean = false): String {
        val place = if (state) "Unidade da Federação" else "Brasil"
        return """{"MN":"Unidade de Medida","V":"Valor","D1C":"$place (Código)","D2C":"Variável (Código)","D3C":"$period (Código)"}"""
    }
}
