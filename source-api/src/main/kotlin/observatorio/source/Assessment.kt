package observatorio.source

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import observatorio.knowledge.Check
import observatorio.knowledge.Freshness
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MissingReason
import observatorio.knowledge.PeriodAssessment
import observatorio.knowledge.PeriodStatus
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.SeriesAssessment
import observatorio.knowledge.ValueKind

/** What we hold for one period. */
data class Held(val kind: ValueKind, val missingReason: MissingReason? = null)

/** Everything the log says about one series that bears on what is missing. */
data class SeriesFacts(
    val held: Map<ReferencePeriod, Held> = emptyMap(),
    val checks: List<Check> = emptyList(),
    val notices: List<PublicationNotice> = emptyList(),
    /** First days of periods whose latest reading was rejected. */
    val quarantined: Set<LocalDate> = emptySet(),
    val lastFailedAt: Instant? = null,
)

/**
 * Compares what the source should have by [now] with what we hold and when we looked.
 *
 * The only place that decides what is missing, late or out of date. It uses no record of past runs, so
 * the answer is the same whether we were running all along or have been offline for weeks. [delay] is
 * that of the distribution.
 */
fun SeriesDescriptor.assess(
    facts: SeriesFacts,
    now: Instant,
    delay: Duration = Duration.ZERO,
    zone: ZoneId = KNOWLEDGE_ZONE,
): SeriesAssessment {
    val today = now.atZone(zone).toLocalDate()
    val checks = facts.checks.filter { it.seriesId == seriesId && it.distributionId == distributionId && it.checkedAt <= now }
    val notices = facts.notices.filter { it.seriesId == seriesId }.groupBy { it.periodStart }
    val lastHeld = facts.held.filterValues { it.kind == ValueKind.OBSERVED || it.kind == ValueKind.ESTIMATED }.keys.maxOrNull()

    val end = listOfNotNull(coverage.through, today).min()
    val calendar = if (end < coverage.from) CalendarSlice(emptyList()) else calendar.periods(coverage.from, end)
    val certain = calendar.periods.associate { it.period to it.certain }

    fun lastCheck(period: ReferencePeriod) = checks.filter { it.covers(period) }.maxOfOrNull { it.checkedAt }
    fun expectation(period: ReferencePeriod): PublicationExpectation.Between? =
        (publication.expectationFor(period) as? PublicationExpectation.Between)
            ?.let { it.copy(earliest = it.earliest + delay, latest = it.latest + delay) }

    fun status(period: ReferencePeriod): PeriodStatus {
        val held = facts.held[period]
        val expected = expectation(period)
        val checked = lastCheck(period)
        val dueUnseen = expected != null && now >= expected.earliest && (checked == null || checked < expected.earliest)
        return when {
            held?.kind == ValueKind.OBSERVED || held?.kind == ValueKind.ESTIMATED -> PeriodStatus.RECORDED
            held?.kind == ValueKind.MISSING ->
                if (held.missingReason == MissingReason.SUPPRESSED) PeriodStatus.SUPPRESSED else PeriodStatus.UNAVAILABLE
            held != null -> if (dueUnseen) PeriodStatus.UNCHECKED else PeriodStatus.ANTICIPATED
            period.start in facts.quarantined -> PeriodStatus.QUARANTINED
            period.start in notices -> PeriodStatus.ANNOUNCED
            certain[period] == false -> PeriodStatus.UNKNOWN
            expected == null -> if (checked != null && lastHeld != null && lastHeld > period) PeriodStatus.ABSENT else PeriodStatus.UNKNOWN
            now < expected.earliest -> PeriodStatus.NOT_YET_DUE
            dueUnseen -> PeriodStatus.UNCHECKED
            lastHeld != null && lastHeld > period -> PeriodStatus.ABSENT
            now <= expected.latest -> PeriodStatus.AWAITED
            checked!! <= expected.latest -> PeriodStatus.UNCHECKED
            else -> PeriodStatus.DELAYED
        }
    }

    val periods = (certain.keys + facts.held.keys).toSortedSet().map {
        PeriodAssessment(it, status(it), lastCheck(it), onCalendar = it in certain || it.start > end || !calendar.complete)
    }
    // A look that gave nothing usable still counts here. Otherwise a value we hold, but whose new reading was
    // missing or rejected, would be due again at once, for ever.
    fun lastLook(period: ReferencePeriod) = checks.filter { period.start in it.from..it.to }.maxOfOrNull { it.checkedAt }
    val revisit = periods.filter { it.status in SETTLED }.let { settled ->
        val due = when (val scope = revisions.scope) {
            RevisionScope.None -> emptyList()
            is RevisionScope.Latest -> settled.takeLast(scope.periods)
            RevisionScope.Everything -> settled
        }.filter { assessed -> lastLook(assessed.period).let { it == null || it + revisions.every <= now } }
        // A modification date is a day, so one on the day of the check may have come after it. Look once more.
        val modified = settled.filter { assessed ->
            val latest = notices[assessed.period.start].orEmpty().mapNotNull { it.modifiedOn }.maxOrNull()
            val checked = lastLook(assessed.period)
            latest != null && (
                checked == null || latest > checked.atZone(zone).toLocalDate() ||
                    latest == checked.atZone(zone).toLocalDate() && checked + recheckEvery <= now
                )
        }
        (due + modified).map { it.period }.distinct().sorted()
    }

    val tail = periods.takeLastWhile { it.status !in SETTLED }.map { it.status }
    val needsLook = revisit.isNotEmpty() || periods.any { it.status in NEEDS_LOOK }
    val lastChecked = checks.maxOfOrNull { it.checkedAt }
    val failed = facts.lastFailedAt != null && (lastChecked == null || facts.lastFailedAt > lastChecked)
    val ended = coverage.through != null && coverage.through < today
    val conditions = buildSet {
        val outstanding = needsLook || tail.any { it in setOf(PeriodStatus.AWAITED, PeriodStatus.DELAYED, PeriodStatus.UNKNOWN) }
        if (failed && outstanding) add(Freshness.SYNC_FAILED)
        if (PeriodStatus.QUARANTINED in tail) add(Freshness.READING_REJECTED)
        if (needsLook) add(Freshness.SYNC_REQUIRED)
        if (PeriodStatus.DELAYED in tail) add(Freshness.UPSTREAM_DELAYED)
        if (PeriodStatus.UNKNOWN in tail || !calendar.complete && !ended) add(Freshness.FRESHNESS_UNKNOWN)
        if (isEmpty()) add(if (facts.held.isEmpty()) Freshness.NOT_YET_DUE else Freshness.UP_TO_DATE)
    }

    val upcoming = periods.filter { it.status == PeriodStatus.NOT_YET_DUE || it.status == PeriodStatus.ANTICIPATED }
        .mapNotNull { expectation(it.period)?.earliest }.filter { it > now }
    return SeriesAssessment(
        seriesId, distributionId, now, periods, conditions.min(), conditions, revisit, upcoming.minOrNull(), calendar.complete,
    )
}

/** Nothing more is expected for these, except a revision. */
private val SETTLED = setOf(PeriodStatus.RECORDED, PeriodStatus.UNAVAILABLE, PeriodStatus.SUPPRESSED)

private val NEEDS_LOOK = setOf(PeriodStatus.UNCHECKED, PeriodStatus.ANNOUNCED)
