package observatorio.source

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.ReferencePeriod
import observatorio.source.ExpectationBasis.ANNOUNCED_SCHEDULE
import observatorio.source.ExpectationBasis.USUAL_PATTERN
import observatorio.source.PublicationExpectation.Between
import observatorio.source.PublicationExpectation.Unknown

class PoliciesTest {
    private fun date(text: String) = LocalDate.parse(text)

    private fun ObservationCalendar.starts(from: String, to: String) =
        periods(date(from), date(to)).periods.map { it.period.start.toString() }

    private val january = ReferencePeriod.month(YearMonth.of(2026, 1))

    @Test
    fun `regular calendars list the periods that start in a window`() {
        assertEquals(listOf("2026-01-31", "2026-02-01"), EveryDay.starts("2026-01-31", "2026-02-01"))
        assertEquals(listOf("2026-01-05", "2026-01-12"), EveryWeek(DayOfWeek.MONDAY).starts("2026-01-01", "2026-01-12"))
        assertEquals(listOf("2026-01-05"), EveryWeek(DayOfWeek.MONDAY).starts("2026-01-05", "2026-01-11"))
        assertEquals(listOf("2026-02-01", "2026-03-01"), EveryMonths.MONTHLY.starts("2026-01-02", "2026-03-01"))
        assertEquals(listOf("2025-10-01", "2026-01-01"), EveryMonths.QUARTERLY.starts("2025-08-15", "2026-03-31"))
        assertEquals(date("2026-06-30"), EveryMonths.QUARTERLY.periods(date("2026-04-01"), date("2026-04-01")).periods.single().period.end)
        assertEquals(emptyList(), EveryMonths.YEARLY.starts("2026-01-02", "2026-12-31"))
        assertFailsWith<IllegalArgumentException> { EveryMonths(5) }
    }

    @Test
    fun `business days are uncertain where holidays are not known`() {
        val days = BusinessDays(setOf(date("2026-12-25")), date("2026-01-01"), date("2026-12-31"))
        val found = days.periods(date("2026-12-24"), date("2027-01-04")).periods
        assertEquals(
            listOf("2026-12-24", "2026-12-28", "2026-12-29", "2026-12-30", "2026-12-31", "2027-01-01", "2027-01-04"),
            found.map { it.period.start.toString() },
        )
        assertEquals(listOf(false, false), found.takeLast(2).map { it.certain }, "1 January 2027 may be a holiday")
        assertTrue(found.dropLast(2).all { it.certain })
    }

    @Test
    fun `an irregular calendar says it is incomplete`() {
        assertFalse(IrregularPeriods.periods(date("2026-01-01"), date("2026-12-31")).complete)
    }

    @Test
    fun `an announced time leaves only the tolerance, an announced day leaves the day`() {
        val policy = ReleaseCalendar(
            mapOf(
                date("2026-01-01") to ScheduledRelease(date("2026-02-10"), LocalTime.of(9, 0)),
                date("2026-02-01") to ScheduledRelease(date("2026-03-12")),
            ),
            KNOWLEDGE_ZONE, Duration.ofHours(1),
        )
        assertEquals(
            Between(Instant.parse("2026-02-10T12:00:00Z"), Instant.parse("2026-02-10T13:00:00Z"), ANNOUNCED_SCHEDULE),
            policy.expectationFor(january),
        )
        assertEquals(
            Between(Instant.parse("2026-03-12T03:00:00Z"), Instant.parse("2026-03-13T04:00:00Z"), ANNOUNCED_SCHEDULE),
            policy.expectationFor(ReferencePeriod.month(YearMonth.of(2026, 2))),
        )
        assertEquals(Unknown(NoExpectation.NOT_ON_SCHEDULE), policy.expectationFor(ReferencePeriod.month(YearMonth.of(2026, 3))))
    }

    @Test
    fun `usual patterns are marked as such`() {
        assertEquals(
            Between(Instant.parse("2026-02-06T03:00:00Z"), Instant.parse("2026-02-11T03:00:00Z"), USUAL_PATTERN),
            AfterPeriodEnds(Duration.ofDays(5), Duration.ofDays(10), KNOWLEDGE_ZONE).expectationFor(january),
        )
        assertEquals(
            Between(Instant.parse("2026-02-08T03:00:00Z"), Instant.parse("2026-03-01T03:00:00Z"), USUAL_PATTERN),
            DaysOfMonth(8, 31, KNOWLEDGE_ZONE).expectationFor(january),
            "the 31st of February is its last day",
        )
        val hour = Instant.parse("2026-01-01T10:00:00Z")
        val hourly = ReferencePeriod(date("2026-01-01"), date("2026-01-01"), hour, hour.plusSeconds(3600))
        assertEquals(
            Between(hour.plusSeconds(3600), hour.plusSeconds(5400), USUAL_PATTERN),
            AfterPeriodEnds(Duration.ZERO, Duration.ofMinutes(30), KNOWLEDGE_ZONE).expectationFor(hourly),
        )
    }

    @Test
    fun `a pattern can stand in where the announced calendar ends`() {
        val pattern = AfterPeriodEnds(Duration.ofDays(5), Duration.ofDays(10), KNOWLEDGE_ZONE)
        val announced = ReleaseCalendar(mapOf(date("2026-01-01") to ScheduledRelease(date("2026-02-20"))), KNOWLEDGE_ZONE)
        val both = FirstExpectation(announced, pattern)
        assertEquals(ANNOUNCED_SCHEDULE, (both.expectationFor(january) as Between).basis)
        assertEquals(USUAL_PATTERN, (both.expectationFor(ReferencePeriod.month(YearMonth.of(2026, 2))) as Between).basis)
        assertEquals(
            Unknown(NoExpectation.EVENT_DRIVEN),
            FirstExpectation(announced, Unscheduled(NoExpectation.EVENT_DRIVEN)).expectationFor(ReferencePeriod.month(YearMonth.of(2026, 2))),
        )
    }

    @Test
    fun `descriptors reject contradictions`() {
        val other = Distribution("x", "elsewhere", "X")
        assertFailsWith<IllegalArgumentException> {
            DatasetDescriptor(Dataset("d", "D", "D", "p"), listOf(DistributionDescriptor(other)), emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            DatasetDescriptor(
                Synthetic.dataset, listOf(DistributionDescriptor(Synthetic.api)), listOf(Synthetic.descriptor("syn-aaa", Synthetic.file)),
            )
        }
        assertFailsWith<IllegalArgumentException> { HistoricalCoverage(date("2026-01-02"), date("2026-01-01")) }
        assertFailsWith<IllegalArgumentException> { AfterPeriodEnds(Duration.ofDays(2), Duration.ofDays(1), KNOWLEDGE_ZONE) }
    }
}
