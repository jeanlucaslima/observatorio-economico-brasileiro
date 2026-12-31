package observatorio

import java.time.Instant
import java.time.InstantSource
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import observatorio.connectors.Portfolio
import observatorio.ingestion.CatalogEntries
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.PublicationBatch
import observatorio.knowledge.Finding
import observatorio.knowledge.Freshness
import observatorio.knowledge.Interpreter
import observatorio.knowledge.PeriodAssessment
import observatorio.knowledge.PeriodStatus
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.SeriesAssessment
import observatorio.knowledge.Severity
import observatorio.memory.InMemoryKnowledgeStore
import observatorio.memory.SampleKnowledge
import observatorio.source.HistoricalCoverage

class SeriesFreshnessTest {
    private val now = Instant.parse("2026-12-30T12:00:00Z")
    private val clock = InstantSource.fixed(now)
    private val freshness = SeriesFreshness(InMemoryKnowledgeStore(SampleKnowledge.data), clock = clock)

    @Test
    fun `follows the calendars of the portfolio, and claims nothing about other series`() = runBlocking {
        val reports = freshness.freshness(setOf("ibge-sidra-1737-63", "nope"))
        val ipca = reports.getValue("ibge-sidra-1737-63")
        assertEquals(now, ipca.assessedAt)
        assertEquals(Freshness.SYNC_REQUIRED, ipca.freshness, "the sample holds one year of a longer series, and no checks")
        assertContains(ipca.reason, "No completed check covers")
        assertContains(ipca.reason, "We expected the series to begin on")
        assertFalse("fetched" in ipca.reason, "nothing here says that we did not look")
        assertEquals(Freshness.FRESHNESS_UNKNOWN, reports.getValue("nope").freshness)
        assertContains(reports.getValue("nope").reason, "no calendar is known")
    }

    @Test
    fun `says what was noted when we looked, for the series or for its place`() = runBlocking {
        val id = "stn-siconfi-rgf-debt-consolidated-net-mun1400100"
        val dataset = Portfolio().series.single { it.id == id }.datasetId
        val store = InMemoryKnowledgeStore().apply { register(Portfolio().run { CatalogEntries(sources, datasets, distributions, indicators, methodologies, series) }) }
        fun finding(message: String, series: String?, year: Int) =
            Finding("rule", QualityDimension.COMPLETENESS, Severity.WARNING, dataset, message, series, LocalDate.of(year, 1, 1))
        suspend fun note(vararg findings: Finding) =
            store.commit(PublicationBatch("b${store.head(dataset)}", dataset, Interpreter("t", "1"), findings = findings.toList()), store.head(dataset), now)
        suspend fun reason() = SeriesFreshness(store, clock = clock).freshness(setOf(id)).getValue(id).reason

        note(finding("No report of Rio Branco (1200401) for 2017", null, 2017))
        assertFalse("We did look" in reason(), "about another place")
        note(finding("No report of Boa Vista (1400100) for 2016", null, 2016))
        assertContains(reason(), "We did look at the period starting 2016-01-01, and noted: \"No report of Boa Vista (1400100) for 2016\"")
        note(finding("No account", id, 2017))
        assertContains(reason(), "We did look at 2 of these periods, last for the one starting 2017-01-01, and noted: \"No account\"")
    }

    @Test
    fun `does not judge facts that were read across a commit`() = runBlocking {
        val id = "ibge-sidra-1737-63"
        /** Moves on before each of the first [moves] times that the attempts are read, which is in the middle. */
        class Moving(private val inner: InMemoryKnowledgeStore, private var moves: Int) : IngestionStore by inner {
            var reads = 0
            override suspend fun attempts(datasetId: String) = inner.attempts(datasetId).also {
                reads++
                if (moves-- > 0) inner.commit(PublicationBatch("move$moves", datasetId, Interpreter("t", "1")), inner.head(datasetId), now)
            }
        }
        val once = Moving(InMemoryKnowledgeStore(SampleKnowledge.data), 1)
        assertEquals(Freshness.SYNC_REQUIRED, SeriesFreshness(once, clock = clock).freshness(setOf(id)).getValue(id).freshness)
        assertEquals(2, once.reads)
        val always = SeriesFreshness(Moving(InMemoryKnowledgeStore(SampleKnowledge.data), 100), clock = clock).freshness(setOf(id)).getValue(id)
        assertEquals(Freshness.FRESHNESS_UNKNOWN, always.freshness)
        assertContains(always.reason, "kept being recorded")
    }

    @Test
    fun `reasons mention older gaps and the end of a series`() {
        fun assessed(freshness: Freshness, vararg status: PeriodStatus) = SeriesAssessment(
            "s", "d", now, status.mapIndexed { i, it -> PeriodAssessment(ReferencePeriod.month(YearMonth.of(2026, i + 1)), it) }, freshness, setOf(freshness), emptyList(), null, true,
        )
        val open = HistoricalCoverage(LocalDate.of(2026, 1, 1))
        assertEquals("Nothing is overdue at the end of the series", assessed(Freshness.UP_TO_DATE, PeriodStatus.RECORDED).reason(open))
        val gaps = assessed(Freshness.UP_TO_DATE, PeriodStatus.RECORDED, PeriodStatus.ABSENT, PeriodStatus.QUARANTINED, PeriodStatus.ABSENT, PeriodStatus.RECORDED, PeriodStatus.AWAITED)
        assertEquals(
            "Nothing is overdue at the end of the series. " +
                "We looked for the period starting 2026-06-01, which the source did not have yet and which is not late. " +
                "Further back, when we looked, the source did not have 2 periods, the first starting 2026-02-01. " +
                "Further back, validation rejected what we retrieved for the period starting 2026-03-01. " +
                "By our description, the series ended on 2026-05-31",
            gaps.reason(open.copy(through = LocalDate.of(2026, 5, 31))),
        )
        assertFalse("ended" in gaps.reason(open.copy(through = LocalDate.of(2026, 12, 31))))
    }
}
