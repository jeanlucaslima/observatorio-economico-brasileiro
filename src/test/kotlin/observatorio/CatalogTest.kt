package observatorio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Methodology
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.memory.KnowledgeData

/** Synthetic data: an indicator produced by one source and republished by another, with revisions. */
class CatalogTest {
    private val runtime = runtimeFor(data)

    private fun observation(asOf: String?) = runtime.data(
        """
        query(${'$'}asOf: Date) { catalog { series(filter: { frequency: DAILY }) {
          observation(periodStart: "2026-01-01", asOf: ${'$'}asOf) {
            value kind stage
            revision { number value }
            revisions { number value kind stage publishedOn sourceModifiedOn knownFrom knownFromBasis
              methodology { title } evidence { claim locator retrieval { contentSha256 dataset { code publisher { code } } } } }
          }
        } } }
        """,
        mapOf("asOf" to asOf),
    ).at("catalog", "series", 0, "observation")

    private fun table(arguments: String) = runtime.data(
        """{ catalog { series(filter: { frequency: DAILY }) { observations$arguments {
          count truncated asOf periodStarts periodEnds startTimes values kinds stages knownFrom } } } }""",
    ).at("catalog", "series", 0, "observations")

    @Test
    fun `keeps an indicator's producer distinct from a dataset's publisher`() {
        val series = runtime.data(
            """{ catalog { indicators(search: "prices") { producer { code } series {
              dataset { publisher { code datasets { code } } } indicator { code } } } } }""",
        ).at("catalog", "indicators", 0)
        assertEquals("PRODUCER", series.at("producer", "code"))
        assertEquals("REPUBLISHER", series.at("series", 0, "dataset", "publisher", "code"))
        assertEquals("REPUB", series.at("series", 0, "dataset", "publisher", "datasets", 0, "code"))
        assertEquals("CPI", series.at("series", 0, "indicator", "code"))
    }

    @Test
    fun `finds series by stable geographic code`() {
        fun find(code: String) = runtime.data(
            """{ catalog { series(filter: { dimensions: [{ dimension: "geography", scheme: "iso-3166-1-alpha-2", code: "$code" }] }) {
              dimensions { scheme code label } } } }""",
        ).at("catalog", "series") as List<*>
        assertEquals(2, find("BR").size)
        assertEquals(0, find("AR").size)
    }

    @Test
    fun `asOf applies to the value, its revision and the whole history`() {
        assertNull(observation("2026-01-04"))

        val first = observation("2026-01-09")
        assertEquals(BigDecimal("1.0"), first.at("value"))
        assertEquals("PROVISIONAL", first.at("stage"))
        assertEquals(1, first.at("revision", "number"))
        assertEquals(1, (first.at("revisions") as List<*>).size)

        val second = observation("2026-01-10")
        assertEquals(BigDecimal("1.5"), second.at("value"))
        assertEquals("FINAL", second.at("stage"))
        assertEquals(first.at("revisions", 0), second.at("revisions", 0))

        assertEquals(second, observation(null))
    }

    @Test
    fun `revisions carry provenance and methodology`() {
        val revision = observation(null).at("revisions", 1)
        assertEquals("2026-01-10", revision.at("publishedOn"))
        assertEquals("PUBLISHED", revision.at("knownFromBasis"))
        assertEquals("Method", revision.at("methodology", "title"))

        val evidence = revision.at("evidence") as List<*>
        assertEquals(
            listOf("OBSERVATION_VALUE" to "/0/v", "VERSION_AVAILABILITY" to "page=1", "METHODOLOGY" to null),
            evidence.map { it.at("claim") to it.at("locator") },
        )
        assertEquals("abc", evidence.at(0, "retrieval", "contentSha256"))
        assertEquals("REPUBLISHER", evidence.at(0, "retrieval", "dataset", "publisher", "code"))
        assertEquals("PRODUCER", evidence.at(1, "retrieval", "dataset", "publisher", "code"))
    }

    @Test
    fun `a publication date without version evidence is shown but not used for availability`() {
        fun january4(asOf: String) = runtime.data(
            """{ catalog { series(filter: { frequency: DAILY }) { observation(periodStart: "2026-01-04", asOf: "$asOf") {
              value revision { publishedOn knownFrom knownFromBasis } } } } }""",
        ).at("catalog", "series", 0, "observation")
        assertNull(january4("2026-01-19"))
        val revision = january4("2026-01-20").at("revision")
        assertEquals("2026-01-05", revision.at("publishedOn"))
        assertEquals("2026-01-20", revision.at("knownFrom"))
        assertEquals("RETRIEVED", revision.at("knownFromBasis"))
    }

    @Test
    fun `an unverified modification date is shown but not used for availability`() {
        val table = table("""(from: "2026-01-02", to: "2026-01-02")""")
        assertEquals(listOf("2026-01-20"), table.at("knownFrom"))
        assertEquals(0, table("""(from: "2026-01-02", to: "2026-01-02", asOf: "2026-01-19")""").at("count"))
    }

    @Test
    fun `columns stay aligned through missing and future values`() {
        val table = table("")
        assertEquals(5, table.at("count"))
        assertEquals(false, table.at("truncated"))
        val columns = listOf("periodStarts", "periodEnds", "startTimes", "values", "kinds", "stages", "knownFrom")
        columns.forEach { assertEquals(5, (table.at(it) as List<*>).size, it) }
        assertEquals(listOf("2026-01-01", "2026-01-02", "2026-01-03", "2026-01-04", "2026-02-01"), table.at("periodStarts"))
        assertEquals(listOf(BigDecimal("1.5"), BigDecimal("2.0"), null, BigDecimal("3.0"), BigDecimal("4.0")), table.at("values"))
        assertEquals(listOf("OBSERVED", "OBSERVED", "MISSING", "OBSERVED", "SCHEDULED"), table.at("kinds"))
    }

    @Test
    fun `truncation keeps the earliest rows and says so`() {
        val table = table("(limit: 3)")
        assertEquals(true, table.at("truncated"))
        assertEquals(listOf("2026-01-01", "2026-01-02", "2026-01-03"), table.at("periodStarts"))
        assertEquals(false, table("(limit: 5)").at("truncated"))
    }

    @Test
    fun `sub-daily periods on one day are ordered by start time`() {
        val table = runtime.data(
            "{ catalog { series(filter: { frequency: HOURLY }) { observations { startTimes values } } } }",
        ).at("catalog", "series", 0, "observations")
        assertEquals(listOf(BigDecimal("10"), BigDecimal("11")), table.at("values"))
    }

    @Test
    fun `rejects limits outside the documented range`() {
        val messages = runtime.errors("{ catalog { series { observations(limit: 0) { count } } } }")
        assertContains(messages.first(), "limit must be between 1 and 10000")
    }

    private companion object {
        val day: LocalDate = LocalDate.parse("2026-01-01")

        fun revision(period: ReferencePeriod, value: String?, kind: ValueKind = ValueKind.OBSERVED, series: String = "daily") =
            RecordedRevision(series, period, value?.let(::BigDecimal), kind, listOf(Evidence("r", EvidenceClaim.OBSERVATION_VALUE, "/0/v")))

        fun release(date: String) = Evidence("release", EvidenceClaim.VERSION_AVAILABILITY, "page=1", LocalDate.parse(date))

        fun hour(hour: Int) = Instant.parse("2026-01-01T%02d:00:00Z".format(hour)).let {
            ReferencePeriod(day, day, it, it.plusSeconds(3600))
        }

        val brazil = Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil")
        val percent = MeasurementUnit("percent", "Percent", "%")

        val data = KnowledgeData(
            sources = listOf(Source("p", "PRODUCER", "Producer"), Source("q", "REPUBLISHER", "Republisher")),
            datasets = listOf(
                Dataset("d", "REPUB", "Republished", publisherId = "q"),
                Dataset("releases", "RELEASES", "Press releases", publisherId = "p"),
            ),
            distributions = listOf(Distribution("api", "d", "API"), Distribution("site", "releases", "Website")),
            indicators = listOf(Indicator("i", "CPI", "Consumer prices", producerId = "p", methodologyIds = listOf("m"))),
            methodologies = listOf(Methodology("m", "Method")),
            series = listOf(
                Series("daily", "1", "Daily", "i", "d", Frequency.DAILY, Transformation.NONE, percent, listOf(brazil)),
                Series("hourly", "2", "Hourly", "i", "d", Frequency.HOURLY, Transformation.NONE, percent, listOf(brazil)),
            ),
            retrievals = listOf(
                Retrieval("r", "d", "api", Instant.parse("2026-01-20T12:00:00Z"), "https://example.org", "abc"),
                Retrieval("release", "releases", "site", Instant.parse("2026-01-20T12:00:00Z"), "https://example.org", "def"),
            ),
            revisions = listOf(
                revision(ReferencePeriod.day(LocalDate.parse("2026-02-01")), "4.0", ValueKind.SCHEDULED),
                revision(ReferencePeriod.day(day.plusDays(2)), null, ValueKind.MISSING),
                revision(ReferencePeriod.day(day.plusDays(3)), "3.0").copy(
                    evidence = listOf(
                        Evidence("r", EvidenceClaim.OBSERVATION_VALUE),
                        Evidence("release", EvidenceClaim.PUBLICATION_TIMING, date = LocalDate.parse("2026-01-05")),
                    ),
                ),
                revision(ReferencePeriod.day(day.plusDays(1)), "2.0").copy(
                    evidence = listOf(
                        Evidence("r", EvidenceClaim.OBSERVATION_VALUE),
                        Evidence("r", EvidenceClaim.MODIFICATION_TIMING, date = LocalDate.parse("2026-01-03")),
                    ),
                ),
                revision(ReferencePeriod.day(day), "1.5").copy(
                    stage = ReleaseStage.FINAL,
                    evidence = listOf(
                        Evidence("r", EvidenceClaim.OBSERVATION_VALUE, "/0/v"),
                        release("2026-01-10"),
                        Evidence("release", EvidenceClaim.METHODOLOGY, refersTo = "m"),
                    ),
                ),
                revision(ReferencePeriod.day(day), "1.0").copy(
                    stage = ReleaseStage.PROVISIONAL,
                    evidence = listOf(Evidence("r", EvidenceClaim.OBSERVATION_VALUE), release("2026-01-05")),
                ),
                revision(hour(11), "11", series = "hourly"),
                revision(hour(10), "10", series = "hourly"),
            ),
        )
    }
}
