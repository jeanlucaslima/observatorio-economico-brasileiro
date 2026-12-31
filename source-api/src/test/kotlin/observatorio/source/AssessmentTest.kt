package observatorio.source

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Check
import observatorio.knowledge.Freshness
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MissingReason
import observatorio.knowledge.PeriodStatus
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ValueKind

/** A monthly series from January 2026, usually published 5 to 10 days after each month ends. */
class AssessmentTest {
    private val clock = TestClock("2026-03-20T12:00:00Z")
    private val series = Synthetic.descriptor("syn-aaa", Synthetic.api)
        .copy(coverage = HistoricalCoverage(LocalDate.parse("2026-01-01")), revisions = RevisionPolicy.NONE)

    private fun month(text: String) = ReferencePeriod.month(YearMonth.parse(text))

    private fun observed(vararg months: String) = months.associate { month(it) to Held(ValueKind.OBSERVED) }

    private fun check(at: String, from: String = "2026-01-01", to: String = "2026-12-31", except: Set<String> = emptySet()) = Check(
        "syn-aaa", "synthetic-api", LocalDate.parse(from), LocalDate.parse(to), Instant.parse(at), listOf("r"),
        except.mapTo(mutableSetOf(), LocalDate::parse),
    )

    private fun assess(facts: SeriesFacts, series: SeriesDescriptor = this.series, delay: Duration = Duration.ZERO) =
        series.assess(facts, clock.instant(), delay)

    private fun statuses(facts: SeriesFacts, series: SeriesDescriptor = this.series) = assess(facts, series).periods.map { it.status }

    @Test
    fun `nothing held means everything due is needed, and the current month is not`() {
        val result = assess(SeriesFacts())
        assertEquals(listOf(PeriodStatus.UNCHECKED, PeriodStatus.UNCHECKED, PeriodStatus.NOT_YET_DUE), result.periods.map { it.status })
        assertEquals(Freshness.SYNC_REQUIRED, result.freshness)
        assertEquals(false, result.isComplete)
        assertEquals(Instant.parse("2026-04-06T03:00:00Z"), result.nextExpectedAt)
    }

    @Test
    fun `follows one publication from not due to late to held`() {
        val held = observed("2026-01", "2026-02")
        fun at(time: String, vararg checks: Check, held: Map<ReferencePeriod, Held> = observed("2026-01", "2026-02")): Pair<PeriodStatus, Freshness> {
            clock.set(time)
            return assess(SeriesFacts(held, checks.toList())).let { it.periods.single { p -> p.period == month("2026-03") }.status to it.freshness }
        }
        val march = check("2026-03-20T12:00:00Z")
        assertEquals(PeriodStatus.NOT_YET_DUE to Freshness.UP_TO_DATE, at("2026-04-05T12:00:00Z", march))
        assertEquals(PeriodStatus.UNCHECKED to Freshness.SYNC_REQUIRED, at("2026-04-06T12:00:00Z", march))
        val early = check("2026-04-06T12:00:00Z")
        assertEquals(PeriodStatus.AWAITED to Freshness.UP_TO_DATE, at("2026-04-07T12:00:00Z", march, early), "not there, but not late either")
        assertEquals(PeriodStatus.UNCHECKED to Freshness.SYNC_REQUIRED, at("2026-04-12T12:00:00Z", march, early), "we cannot call it late without looking")
        val late = check("2026-04-12T12:00:00Z")
        assertEquals(PeriodStatus.DELAYED to Freshness.UPSTREAM_DELAYED, at("2026-04-12T13:00:00Z", march, early, late))
        assertEquals(PeriodStatus.RECORDED to Freshness.UP_TO_DATE, at("2026-04-13T12:00:00Z", late, held = held + observed("2026-03")))
    }

    @Test
    fun `freshness follows expectations, not elapsed time`() {
        clock.set("2026-04-05T12:00:00Z")
        val monthOld = SeriesFacts(observed("2026-01", "2026-02"), listOf(check("2026-03-06T12:00:00Z")))
        assertEquals(Freshness.UP_TO_DATE, assess(monthOld).freshness, "nothing was due in the meantime")
        val dayOld = SeriesFacts(observed("2026-01", "2026-02"), listOf(check("2026-04-05T12:00:00Z")))
        clock.advance(Duration.ofDays(1))
        assertEquals(Freshness.SYNC_REQUIRED, assess(dayOld).freshness)
    }

    @Test
    fun `weeks offline show up as missing periods, not missed runs`() {
        clock.set("2026-07-20T12:00:00Z")
        val result = assess(SeriesFacts(observed("2026-01", "2026-02"), listOf(check("2026-03-20T12:00:00Z"))))
        assertEquals(listOf("2026-03", "2026-04", "2026-05", "2026-06").map(::month), result.with(PeriodStatus.UNCHECKED))
        assertEquals(listOf(month("2026-07")), result.with(PeriodStatus.NOT_YET_DUE))
    }

    @Test
    fun `an old gap does not make a series out of date, only incomplete`() {
        val result = assess(SeriesFacts(observed("2026-02"), listOf(check("2026-03-20T12:00:00Z"))))
        assertEquals(PeriodStatus.ABSENT, result.periods.first().status)
        assertEquals(Freshness.UP_TO_DATE, result.freshness)
        assertEquals(false, result.isComplete)
        assertEquals(listOf(month("2026-01")), result.gaps)
    }

    @Test
    fun `an expected date is not a publication, but a notice is`() {
        val waiting = SeriesFacts(observed("2026-01"), listOf(check("2026-03-20T12:00:00Z")))
        assertEquals(PeriodStatus.DELAYED, statuses(waiting)[1])
        val notice = PublicationNotice("syn-aaa", LocalDate.parse("2026-02-01"), ArtifactPointer("r"), publishedOn = LocalDate.parse("2026-03-10"))
        val announced = assess(waiting.copy(notices = listOf(notice)))
        assertEquals(PeriodStatus.ANNOUNCED, announced.periods[1].status)
        assertEquals(Freshness.SYNC_REQUIRED, announced.freshness)
    }

    @Test
    fun `without a schedule freshness is unknown, never up to date`() {
        val unscheduled = series.copy(publication = Unscheduled(NoExpectation.IRREGULAR))
        val facts = SeriesFacts(observed("2026-02"), listOf(check("2026-03-20T12:00:00Z")))
        val result = assess(facts, unscheduled)
        assertEquals(listOf(PeriodStatus.ABSENT, PeriodStatus.RECORDED, PeriodStatus.UNKNOWN), result.periods.map { it.status })
        assertEquals(Freshness.FRESHNESS_UNKNOWN, result.freshness)
        assertNull(result.nextExpectedAt)

        val irregular = assess(facts, unscheduled.copy(calendar = IrregularPeriods))
        assertEquals(Freshness.FRESHNESS_UNKNOWN, irregular.freshness)
        assertNull(irregular.isComplete, "we cannot know what is missing")
        assertTrue(irregular.periods.single().onCalendar)
    }

    @Test
    fun `days outside the calendar are not gaps, and possible holidays are unknown`() {
        clock.set("2026-12-29T23:00:00Z")
        val daily = series.copy(
            calendar = BusinessDays(setOf(LocalDate.parse("2026-12-25")), LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-27")),
            publication = AfterPeriodEnds(Duration.ZERO, Duration.ofHours(12), KNOWLEDGE_ZONE),
            coverage = HistoricalCoverage(LocalDate.parse("2026-12-24")),
        )
        val held = mapOf(ReferencePeriod.day(LocalDate.parse("2026-12-24")) to Held(ValueKind.OBSERVED))
        val result = assess(SeriesFacts(held, listOf(check("2026-12-29T22:00:00Z"))), daily)
        assertEquals(listOf("2026-12-24", "2026-12-28", "2026-12-29"), result.periods.map { it.period.start.toString() })
        assertEquals(listOf(PeriodStatus.RECORDED, PeriodStatus.UNKNOWN, PeriodStatus.UNKNOWN), result.periods.map { it.status })
        assertNull(result.isComplete)
    }

    @Test
    fun `explicit absence and suppression are settled, not gaps`() {
        val held = mapOf(
            month("2026-01") to Held(ValueKind.MISSING, MissingReason.SUPPRESSED),
            month("2026-02") to Held(ValueKind.MISSING, MissingReason.NOT_STATED),
        )
        val result = assess(SeriesFacts(held, listOf(check("2026-03-20T12:00:00Z"))))
        assertEquals(listOf(PeriodStatus.SUPPRESSED, PeriodStatus.UNAVAILABLE, PeriodStatus.NOT_YET_DUE), result.periods.map { it.status })
        assertEquals(true, result.isComplete)
        assertEquals(Freshness.UP_TO_DATE, result.freshness)
    }

    @Test
    fun `scheduled values need confirming once their time has come`() {
        val held = observed("2026-01") + listOf("2026-02", "2026-05").associate { month(it) to Held(ValueKind.SCHEDULED) }
        val before = SeriesFacts(held, listOf(check("2026-02-20T12:00:00Z")))
        val result = assess(before)
        assertEquals(PeriodStatus.UNCHECKED, result.periods[1].status)
        assertEquals(PeriodStatus.ANTICIPATED, result.periods.last().status, "a future value is fine as it is")
        assertTrue(result.periods.last().onCalendar)
        assertEquals(PeriodStatus.ANTICIPATED, statuses(before.copy(checks = listOf(check("2026-03-20T12:00:00Z"))))[1])
    }

    @Test
    fun `rejected readings are visible unless an earlier value stands`() {
        val facts = SeriesFacts(observed("2026-01"), listOf(check("2026-03-20T12:00:00Z")), quarantined = setOf(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-01")))
        val result = assess(facts)
        assertEquals(listOf(PeriodStatus.RECORDED, PeriodStatus.QUARANTINED), result.periods.take(2).map { it.status })
        assertEquals(Freshness.READING_REJECTED, result.freshness, "the answer came, so nothing failed to be fetched")
    }

    @Test
    fun `a failure matters only while something is outstanding`() {
        val held = observed("2026-01", "2026-02")
        val failed = Instant.parse("2026-03-20T11:00:00Z")
        val upToDate = SeriesFacts(held, listOf(check("2026-03-15T12:00:00Z")), lastFailedAt = failed)
        assertEquals(Freshness.UP_TO_DATE, assess(upToDate).freshness)
        val behind = assess(upToDate.copy(held = observed("2026-01"), checks = emptyList()))
        assertEquals(setOf(Freshness.SYNC_FAILED, Freshness.SYNC_REQUIRED), behind.conditions)
        assertEquals(Freshness.SYNC_FAILED, behind.freshness)
        val recovered = behind.let { assess(upToDate.copy(held = observed("2026-01"), checks = listOf(check("2026-03-20T11:30:00Z")))) }
        assertEquals(Freshness.UPSTREAM_DELAYED, recovered.freshness)
    }

    @Test
    fun `values are revisited by lookback, and when the source reports a change`() {
        val held = observed("2026-01", "2026-02")
        val lookback = series.copy(revisions = RevisionPolicy(RevisionScope.Latest(1), Duration.ofDays(7)))
        val facts = SeriesFacts(held, listOf(check("2026-03-12T12:00:00Z")))
        assertEquals(listOf(month("2026-02")), assess(facts, lookback).revisit)
        assertEquals(Freshness.SYNC_REQUIRED, assess(facts, lookback).freshness)
        assertEquals(emptyList(), assess(facts.copy(checks = listOf(check("2026-03-14T12:00:00Z"))), lookback).revisit)
        assertEquals(listOf("2026-01", "2026-02").map(::month), assess(facts, lookback.copy(revisions = RevisionPolicy(RevisionScope.Everything, Duration.ofDays(7)))).revisit)

        fun modified(on: String) = facts.copy(
            notices = listOf(PublicationNotice("syn-aaa", LocalDate.parse("2026-01-01"), ArtifactPointer("r"), modifiedOn = LocalDate.parse(on))),
        )
        assertEquals(emptyList(), assess(modified("2026-03-11")).revisit, "already seen")
        assertEquals(listOf(month("2026-01")), assess(modified("2026-03-13")).revisit, "changed after we looked")
        assertEquals(listOf(month("2026-01")), assess(modified("2026-03-12")).revisit, "changed the day we looked, perhaps later")
    }

    @Test
    fun `a held value whose new reading was unusable is not due again at once`() {
        val lookback = series.copy(revisions = RevisionPolicy(RevisionScope.Latest(1), Duration.ofDays(7)))
        val rejected = SeriesFacts(observed("2026-01", "2026-02"), listOf(check("2026-03-20T11:00:00Z", except = setOf("2026-02-01"))))
        assertEquals(emptyList(), assess(rejected, lookback).revisit)
        clock.advance(Duration.ofDays(8))
        assertEquals(listOf(month("2026-02")), assess(rejected, lookback).revisit)
    }

    @Test
    fun `a slower distribution is expected later, and checks of another one do not count`() {
        clock.set("2026-04-06T12:00:00Z")
        val held = observed("2026-01", "2026-02")
        assertEquals(PeriodStatus.NOT_YET_DUE, assess(SeriesFacts(held, listOf(check("2026-03-20T12:00:00Z"))), delay = Duration.ofDays(1)).periods.last { it.period <= month("2026-03") }.status)
        val elsewhere = check("2026-04-06T11:00:00Z").copy(distributionId = "synthetic-file")
        assertEquals(PeriodStatus.UNCHECKED, statuses(SeriesFacts(held, listOf(elsewhere)))[2])
    }

    @Test
    fun `a check says nothing about periods it excluded or did not cover`() {
        val excluded = check("2026-03-20T12:00:00Z", except = setOf("2026-02-01"))
        assertEquals(PeriodStatus.UNCHECKED, statuses(SeriesFacts(observed("2026-01"), listOf(excluded)))[1])
        val partial = check("2026-03-20T12:00:00Z", to = "2026-01-31")
        assertEquals(PeriodStatus.UNCHECKED, statuses(SeriesFacts(observed("2026-01"), listOf(partial)))[1])
    }

    @Test
    fun `a series that ended needs nothing new`() {
        clock.set("2027-01-01T12:00:00Z")
        val ended = series.copy(coverage = HistoricalCoverage(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-28")))
        val result = assess(SeriesFacts(observed("2026-01", "2026-02"), listOf(check("2026-03-20T12:00:00Z"))), ended)
        assertEquals(Freshness.UP_TO_DATE, result.freshness)
        assertEquals(true, result.isComplete)
        assertNull(result.nextExpectedAt)
        val stray = assess(SeriesFacts(observed("2026-01", "2026-02", "2025-12")), ended)
        assertFalse(stray.periods.first().onCalendar, "a value where none should be is worth a finding")
    }

    @Test
    fun `checks from the future are ignored after the clock goes back`() {
        assertEquals(PeriodStatus.UNCHECKED, statuses(SeriesFacts(observed("2026-01"), listOf(check("2026-05-01T12:00:00Z"))))[1])
    }
}
