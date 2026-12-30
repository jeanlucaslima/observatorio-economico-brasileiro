package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Dimension
import observatorio.knowledge.Frequency
import observatorio.knowledge.Retrieval
import observatorio.source.Artifact
import observatorio.source.EveryMonths
import observatorio.source.NeedReason
import observatorio.source.SyncNeed

private const val SIDRA = "https://apisidra.ibge.gov.br/values"

private fun sample(name: String): ByteArray = checkNotNull(object {}.javaClass.getResource("/recorded/$name")) { name }.readBytes()

private val QUARTERLY_TABLES = setOf(4099, 4093, 5436, 4097, 5606, 1846, 1621, 1620, 5932, 2072, 6612, 6613, 1092, 1093, 1094, 1086, 1088, 7524)
private val MONTHLY_TABLES = setOf(8888, 8880, 8881, 8882, 8883, 5906, 8688, 3065, 6903, 1737, 7060, 1736, 2296, 7063, 8887, 1419, 1100)
private val YEARLY_TABLES = setOf(6579, 5938, 6784, 9509, 9514, 7533, 7435, 5603, 10455, 2715, 1407, 10762, 10653, 1757, 10441, 9510, 9418, 1685, 202, 9923, 9929)

/** The configured tables. Samples were recorded on 2026-12-30 from the requests that the tests expect. */
class IbgeSidraTest {
    private val portfolio = Portfolio()
    private val service = portfolio.services.filterIsInstance<SidraService>().single()
    private val series = portfolio.series.filter { it.datasetId.startsWith("ibge-sidra-") }
    private val descriptors = service.datasets.flatMap { it.series }

    @Test
    fun `every series is described once, placed, and on the calendar of its table`() {
        assertEquals(series.map { it.id }.distinct(), series.map { it.id })
        assertEquals(series.map { it.id }.sorted(), descriptors.map { it.seriesId }.sorted())
        series.forEach {
            assertEquals(1, it.dimensions.count { d -> d.dimension == Dimension.GEOGRAPHY }, it.id)
            val (frequency, calendar) = when (val table = it.datasetId.removePrefix("ibge-sidra-").toInt()) {
                in MONTHLY_TABLES -> Frequency.MONTHLY to EveryMonths.MONTHLY
                in QUARTERLY_TABLES -> Frequency.QUARTERLY to EveryMonths.QUARTERLY
                in YEARLY_TABLES -> Frequency.YEARLY to EveryMonths.YEARLY
                else -> error("Unexpected table $table")
            }
            assertEquals(frequency, it.frequency, it.id)
            assertEquals(calendar, descriptors.single { d -> d.seriesId == it.id }.calendar, it.id)
        }
    }

    @Test
    fun `state series come for all 27 states, or those the industrial survey covers`() {
        val families = series.filter { "-uf" in it.id }.groupBy { it.id.substringBefore("-uf") }
        assertEquals(
            setOf(
                "ibge-sidra-4099-4099", "ibge-sidra-4093-12466", "ibge-sidra-5436-5933", "ibge-sidra-8880-7170-c11046-56734",
                "ibge-sidra-5906-7168-c11046-56726", "ibge-sidra-6579-9324", "ibge-sidra-5938-37", "ibge-sidra-2296-48",
                "ibge-sidra-2296-1196", "ibge-sidra-9514-93", "ibge-sidra-8888-12606", "ibge-sidra-8888-12607",
                "ibge-sidra-4099-4118", "ibge-sidra-4093-4096", "ibge-sidra-4093-4097", "ibge-sidra-4093-4088", "ibge-sidra-4093-4090",
                "ibge-sidra-4093-4092", "ibge-sidra-4093-4723", "ibge-sidra-5436-5935", "ibge-sidra-8880-7169-c11046-56734",
                "ibge-sidra-8881-7169-c11046-56736", "ibge-sidra-8881-7170-c11046-56736", "ibge-sidra-5906-7167-c11046-56726",
                "ibge-sidra-5938-498", "ibge-sidra-5938-513", "ibge-sidra-5938-517", "ibge-sidra-5938-6575", "ibge-sidra-5938-525",
                "ibge-sidra-5938-496", "ibge-sidra-4099-4114", "ibge-sidra-4099-4116", "ibge-sidra-5606-6293", "ibge-sidra-5606-6295",
                "ibge-sidra-7533-10816", "ibge-sidra-7435-10681", "ibge-sidra-5603-811", "ibge-sidra-10455-811", "ibge-sidra-10762-630",
                "ibge-sidra-10762-631", "ibge-sidra-10762-672", "ibge-sidra-10762-857", "ibge-sidra-10653-310", "ibge-sidra-10653-312",
                "ibge-sidra-10653-314", "ibge-sidra-10653-368", "ibge-sidra-10653-503", "ibge-sidra-10653-866",
                "ibge-sidra-1757-410-c319-104030", "ibge-sidra-1757-631-c319-104030", "ibge-sidra-1757-673-c319-104030",
                "ibge-sidra-1757-1241-c319-104030", "ibge-sidra-10441-410-c319-104030", "ibge-sidra-10441-631-c319-104030",
                "ibge-sidra-10441-673-c319-104030", "ibge-sidra-10441-1241-c319-104030",
            ) + roundEightFamilies(),
            families.keys,
        )
        val adjusted = setOf("13", "15", "23", "26", "29", "31", "32", "33", "35", "41", "42", "43", "51", "52")
        val surveyed = mapOf("ibge-sidra-8888-12606" to adjusted + setOf("21", "24", "50"), "ibge-sidra-8888-12607" to adjusted)
        families.forEach { (family, members) ->
            val codes = members.map { it.dimensions.single { d -> d.dimension == Dimension.GEOGRAPHY }.code }
            val expected = surveyed[family] ?: SidraTable.STATES
            assertEquals(expected, codes.toSet(), family)
            assertEquals(expected.size, members.size, family)
        }
    }

    /** The register and the census totals, each with all 27 states. */
    private fun roundEightFamilies(): Set<String> {
        val sections = listOf(
            116830, 116880, 116910, 117296, 117307, 117329, 117363, 117484, 117543, 117555, 117608, 117666, 117673, 117714, 117774,
            117788, 117810, 117838, 117861,
        )
        val totals = listOf(706, 367, 707, 708, 662, 1606, 10143)
        val tenures = listOf(73554, 73126, 4343, 1055, 73553, 73127, 73128, 73129, 1058)
        return (
            totals.flatMap { listOf("9509-$it", "1685-$it") } +
                (totals - 367).flatMap { variable -> sections.map { "9510-$variable-c12762-$it" } } +
                "9418-2585" + sections.map { "9418-2585-c12762-$it" } +
                listOf("202", "9923").flatMap { listOf("$it-93", "$it-93-c1-1", "$it-93-c1-2") } +
                "9929-381" + tenures.map { "9929-381-c63-$it" }
            ).map { "ibge-sidra-$it" }.toSet()
    }

    @Test
    fun `the register and the census totals are ingested by name only, but Brazil's register totals`() {
        val added = setOf(9509, 9510, 9418, 1685, 202, 9923, 9929).map { "ibge-sidra-$it" }.toSet()
        val nightly = series.filter { it.datasetId in added && it.id !in portfolio.onRequest }.map { it.id }
        assertEquals(listOf(706, 367, 707, 708, 662, 1606, 10143).map { "ibge-sidra-9509-$it" }, nightly)
        val capitals = series.filter { it.datasetId == "ibge-sidra-6579" && "-mun" in it.id }
        assertEquals(CAPITALS.map { "ibge-sidra-6579-9324-mun${it.first}" }, capitals.map { it.id })
        assertEquals(true, capitals.all { it.id in portfolio.onRequest })
    }

    @Test
    fun `reads the 2022 residents by household situation`() {
        val values = read(
            "ibge-sidra-9923-93", "2022-01-01", "2022-12-31",
            "/t/9923/n1/all/v/93/p/2022-2022/c1/6795,1,2", "sidra-9923-yearly-n1-situation.json",
            "ibge-sidra-9923-93-c1-1", "ibge-sidra-9923-93-c1-2",
        )
        assertEquals(
            listOf(
                "ibge-sidra-9923-93 2022-01-01 203080756", "ibge-sidra-9923-93-c1-1 2022-01-01 177508417",
                "ibge-sidra-9923-93-c1-2 2022-01-01 25572339",
            ),
            values,
        )
    }

    @Test
    fun `plans every series over its whole coverage`() {
        descriptors.groupBy { it.distributionId }.forEach { (distribution, described) ->
            val dataset = portfolio.distributions.single { it.id == distribution }.datasetId
            val need = SyncNeed(
                dataset, distribution, described.map { it.seriesId }, described.minOf { it.coverage.from },
                LocalDate.parse("2026-12-31"), setOf(NeedReason.REQUESTED),
            )
            assertEquals(need.seriesIds.toSet(), service.plan(need).flatMap { it.seriesIds }.toSet())
        }
    }

    /** Plans [id] and [others] from [from] to [to], expects [path] and reads [file] as its answer. */
    private fun read(id: String, from: String, to: String, path: String, file: String, vararg others: String): List<String> {
        val descriptor = descriptors.single { it.seriesId == id }
        val dataset = series.single { it.id == id }.datasetId
        val need = SyncNeed(dataset, descriptor.distributionId, listOf(id) + others, LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))
        val url = service.plan(need).single().requests.single().uri.toString()
        assertEquals("$SIDRA$path", url)
        val retrieval = Retrieval("r", dataset, descriptor.distributionId, Instant.parse("2026-12-30T12:00:00Z"), url, "h", httpStatus = 200)
        val result = service.interpret(listOf(Artifact(retrieval, sample(file))))
        assertEquals(emptyList(), result.problems)
        return result.candidates.map { "${it.seriesId} ${it.period.start} ${it.value?.toPlainString()}" }
    }

    @Test
    fun `reads a quarterly national table`() {
        val values = read(
            "ibge-sidra-4099-4099", "2012-01-01", "2026-09-30",
            "/t/4099/n1/all/v/4099/p/201201-202603", "sidra-4099-quarterly-n1.json",
        )
        assertEquals(59, values.size)
        assertEquals("ibge-sidra-4099-4099 2012-01-01 8.0", values.first())
    }

    @Test
    fun `reads a quarterly table of states`() {
        val values = read(
            "ibge-sidra-4099-4099-uf35", "2026-07-01", "2026-09-30",
            "/t/4099/n3/all/v/4099/p/202603-202603", "sidra-4099-quarterly-n3-one-variable.json",
        )
        assertEquals(27, values.size)
        assertEquals(true, "ibge-sidra-4099-4099-uf35 2026-07-01 5.4" in values)
    }

    @Test
    fun `reads a classified quarterly table`() {
        val values = read(
            "ibge-sidra-1846-585", "2026-04-01", "2026-09-30",
            "/t/1846/n1/all/v/585/p/202602-202603/c11255/90707", "sidra-1846-quarterly-n1-gdp.json",
        )
        assertEquals(listOf("ibge-sidra-1846-585 2026-04-01 3442542", "ibge-sidra-1846-585 2026-07-01 3453734"), values)
    }

    @Test
    fun `reads the quarter's total of cattle slaughtered, nightly`() {
        val values = read(
            "ibge-sidra-1092-284", "2026-07-01", "2026-09-30",
            "/t/1092/n1/all/v/284,285/p/202603-202603/c18/992/c12529/118225/c12716/115236", "sidra-1092-quarterly-n1.json",
            "ibge-sidra-1092-285",
        )
        assertEquals(listOf("ibge-sidra-1092-284 2026-07-01", "ibge-sidra-1092-285 2026-07-01"), values.map { it.substringBeforeLast(" ") })
        assertEquals("ibge-sidra-1092-285 2026-07-01 2621410381", values.last())
        val onRequest = series.map { it.id }.filter { id -> listOf(1092, 1093, 1094, 1086, 1088, 7524).any { id.startsWith("ibge-sidra-$it-") } }
            .filter { it in portfolio.onRequest }
        assertEquals(listOf("ibge-sidra-1088-622", "ibge-sidra-7524-29"), onRequest)
    }

    @Test
    fun `reads a classified monthly table`() {
        val values = read(
            "ibge-sidra-8880-7170-c11046-56734", "2026-09-01", "2026-10-31",
            "/t/8880/n1/all/v/7170/p/202609-202610/c11046/56734", "sidra-8880-monthly-n1-volume.json",
        )
        assertEquals(
            listOf("ibge-sidra-8880-7170-c11046-56734 2026-09-01 108.91595", "ibge-sidra-8880-7170-c11046-56734 2026-10-01 109.00657"),
            values,
        )
    }

    @Test
    fun `reads the general index of a classified price table`() {
        val values = read(
            "ibge-sidra-7060-63", "2026-10-01", "2026-11-30",
            "/t/7060/n1/all/v/63/p/202610-202611/c315/7169", "sidra-7060-monthly-n1-general.json",
        )
        assertEquals(listOf("ibge-sidra-7060-63 2026-10-01 0.14", "ibge-sidra-7060-63 2026-11-01 0.36"), values)
    }

    @Test
    fun `reads a yearly national table`() {
        val values = read(
            "ibge-sidra-6579-9324", "2001-01-01", "2026-12-31",
            "/t/6579/n1/all/v/9324/p/2001-2026", "sidra-6579-yearly-n1.json",
        )
        assertEquals(22, values.size)
        assertEquals("ibge-sidra-6579-9324 2001-01-01 172385826", values.first())
    }

    @Test
    fun `reads a yearly table of states`() {
        val values = read(
            "ibge-sidra-5938-37-uf35", "2002-01-01", "2002-12-31",
            "/t/5938/n3/all/v/37/p/2002-2002", "sidra-5938-yearly-n3.json",
        )
        assertEquals(27, values.size)
        assertEquals(true, "ibge-sidra-5938-37-uf35 2002-01-01 518878815" in values)
    }

    @Test
    fun `reads value added that is not yet available as missing`() {
        val values = read(
            "ibge-sidra-5938-513", "2021-01-01", "2022-12-31",
            "/t/5938/n1/all/v/513/p/2021-2022", "sidra-5938-yearly-n1-value-added.json",
        )
        assertEquals(listOf("ibge-sidra-5938-513 2021-01-01 591085000", "ibge-sidra-5938-513 2022-01-01 null"), values)
    }

    @Test
    fun `reads industry by use and skips the adjusted index that two categories lack`() {
        val values = read(
            "ibge-sidra-8887-12606-c543-129306", "2026-10-01", "2026-10-31",
            "/t/8887/n1/all/v/12606,12607/p/202610-202610/c543/129306,129278", "sidra-8887-monthly-n1.json",
            "ibge-sidra-8887-12607-c543-129278",
        )
        assertEquals(
            listOf(
                "ibge-sidra-8887-12606-c543-129278 2026-10-01 94.60755",
                "ibge-sidra-8887-12606-c543-129306 2026-10-01 96.80073",
                "ibge-sidra-8887-12607-c543-129278 2026-10-01 88.02206",
            ),
            values.sorted(),
        )
    }

    @Test
    fun `reads states and a classification together`() {
        val values = read(
            "ibge-sidra-4093-12466-uf11", "2026-07-01", "2026-09-30",
            "/t/4093/n3/all/v/12466/p/202603-202603/c2/6794", "sidra-4093-quarterly-n3-classified.json",
        )
        assertEquals(27, values.size)
        assertEquals(true, "ibge-sidra-4093-12466-uf11 2026-07-01 42.8" in values)
    }

    @Test
    fun `reads two rates of the states from one request`() {
        val values = read(
            "ibge-sidra-4099-4099-uf35", "2026-07-01", "2026-09-30",
            "/t/4099/n3/all/v/4099,4118/p/202603-202603", "sidra-4099-quarterly-n3-two-variables.json",
            "ibge-sidra-4099-4118-uf35",
        )
        assertEquals(54, values.size)
        assertEquals(true, "ibge-sidra-4099-4099-uf35 2026-07-01 5.4" in values)
        assertEquals(true, "ibge-sidra-4099-4118-uf35 2026-07-01 11.0" in values)
    }

    @Test
    fun `reads the extended retail volume of the states`() {
        val values = read(
            "ibge-sidra-8881-7169-c11046-56736-uf35", "2004-01-01", "2004-01-31",
            "/t/8881/n3/all/v/7169,7170/p/200401-200401/c11046/56736", "sidra-8881-monthly-n3-volume.json",
            "ibge-sidra-8881-7170-c11046-56736-uf35",
        )
        assertEquals(54, values.size)
        assertEquals(true, "ibge-sidra-8881-7169-c11046-56736-uf35 2004-01-01 52.53519" in values)
    }

    @Test
    fun `reads the capitals, which the request lists`() {
        val capitals = "1100205,1200401,1302603,1400100,1501402,1600303,1721000,2111300,2211001,2304400,2408102,2507507,2611606," +
            "2704302,2800308,2927408,3106200,3205309,3304557,3550308,4106902,4205407,4314902,5002704,5103403,5208707,5300108"
        val values = read(
            "ibge-sidra-5938-37-mun3550308", "2021-01-01", "2022-12-31",
            "/t/5938/n6/$capitals/v/37,513/p/2021-2022", "sidra-5938-yearly-n6-capitals.json",
            "ibge-sidra-5938-513-mun3550308",
        )
        assertEquals(108, values.size)
        assertEquals(true, "ibge-sidra-5938-37-mun3550308 2021-01-01 828980747" in values)
        assertEquals(true, "ibge-sidra-5938-513-mun3550308 2022-01-01 null" in values)
    }

    @Test
    fun `reads the Gini index`() {
        val values = read(
            "ibge-sidra-7435-10681", "2012-01-01", "2025-12-31",
            "/t/7435/n1/all/v/10681/p/2012-2025", "sidra-7435-yearly-n1.json",
        )
        assertEquals(14, values.size)
        assertEquals("ibge-sidra-7435-10681 2012-01-01 0.540", values.first())
    }

    private val cities = "1200401,2111300,2800308,5002704,5208707,5300108"

    @Test
    fun `reads the general index of the surveyed municipalities`() {
        val values = read(
            "ibge-sidra-7060-63-mun5300108", "2026-11-01", "2026-11-30",
            "/t/7060/n6/$cities/v/63,2265,69/p/202611-202611/c315/7169", "sidra-7060-monthly-n6-general.json",
            "ibge-sidra-7060-2265-mun5300108", "ibge-sidra-7060-69-mun5300108",
        )
        assertEquals(18, values.size)
        assertEquals(true, "ibge-sidra-7060-63-mun5300108 2026-11-01 0.14" in values)
    }

    @Test
    fun `asks a table that has ended for nothing later, and reads a municipality from before it was surveyed as missing`() {
        val values = read(
            "ibge-sidra-1419-63-mun2800308", "2018-04-01", "2018-05-31",
            "/t/1419/n6/$cities/v/63/p/201804-201805/c315/7169,7170", "sidra-1419-monthly-n6-entry.json",
            "ibge-sidra-1419-63-c315-7170-mun2800308",
        )
        assertEquals(true, "ibge-sidra-1419-63-mun2800308 2018-04-01 null" in values)
        assertEquals(24, values.size)
        val general = descriptors.single { it.seriesId == "ibge-sidra-1419-63-mun5300108" }
        val need = SyncNeed(
            "ibge-sidra-1419", general.distributionId, listOf(general.seriesId), general.coverage.from,
            LocalDate.parse("2026-12-31"), setOf(NeedReason.REQUESTED),
        )
        assertEquals("$SIDRA/t/1419/n6/$cities/v/63/p/201201-201912/c315/7169", service.plan(need).single().requests.single().uri.toString())
        assertEquals(true, general.seriesId in portfolio.onRequest)
    }

    private val allCapitals = CAPITALS.joinToString(",") { it.first }

    @Test
    fun `reads unemployment of the capitals, nightly, with the quarters they lack as missing`() {
        val values = read(
            "ibge-sidra-4099-4099-mun3550308", "2022-01-01", "2022-06-30",
            "/t/4099/n6/$allCapitals/v/4099/p/202201-202202", "sidra-4099-quarterly-n6.json",
        )
        assertEquals(54, values.size)
        assertEquals(true, "ibge-sidra-4099-4099-mun3550308 2022-01-01 null" in values)
        assertEquals(true, "ibge-sidra-4099-4099-mun3550308 2022-04-01 8.7" in values)
        assertEquals(false, "ibge-sidra-4099-4099-mun3550308" in portfolio.onRequest)
        assertEquals(true, "ibge-sidra-5436-5933-mun3550308" in portfolio.onRequest)
        assertEquals(
            "Unemployment rate, municipality of São Paulo",
            series.single { it.id == "ibge-sidra-4099-4099-mun3550308" }.title,
        )
    }

    @Test
    fun `reads the construction survey of the states, which counts enterprises with 5 or more people`() {
        val values = read(
            "ibge-sidra-1757-1241-c319-104030-uf35", "2023-01-01", "2026-12-31",
            "/t/1757/n3/all/v/1241/p/2023-2023/c319/104030", "sidra-1757-yearly-n3.json",
        )
        assertEquals(27, values.size)
        assertEquals(true, "ibge-sidra-1757-1241-c319-104030-uf35 2023-01-01 135531141" in values)
    }

    @Test
    fun `reads the parts of the construction cost, which are asked for by name`() {
        val values = read(
            "ibge-sidra-2296-2119", "2012-09-01", "2012-09-30",
            "/t/2296/n1/all/v/2119,2120/p/201209-201209", "sidra-2296-monthly-n1-components.json",
            "ibge-sidra-2296-2120",
        )
        assertEquals(listOf("ibge-sidra-2296-2119 2012-09-01", "ibge-sidra-2296-2120 2012-09-01"), values.map { it.substringBeforeLast(" ") })
        assertEquals(true, "ibge-sidra-2296-2119" in portfolio.onRequest)
        assertEquals(false, "ibge-sidra-2296-48" in portfolio.onRequest)
    }
}
