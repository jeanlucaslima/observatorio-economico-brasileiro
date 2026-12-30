package observatorio.connectors

import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.URI
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Interpreter
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ValueKind
import observatorio.knowledge.knowledgeDate
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/**
 * Daily series of the Banco Central's time series system (SGS).
 *
 * - One request gives one series and, for daily ones, at most 10 years.
 * - A window without values gets status 404 with "Value(s) not found".
 * - Nothing is said about units, publication or revision dates.
 *
 * [codes] gives the SGS code of each described series. A series named in [monthly] carries one value per
 * month, dated the first of the month; its periods are whole months. A series named in [quarterly] carries one value
 * per quarter, dated the first day of it. Any other series is daily. Some monthly
 * series already list the month that is running (the Selic accumulated in it, say): that month is left out, and
 * nothing is claimed about it, until it has ended.
 *
 * A series named in [scheduled] also lists days that have not come: the Selic target is given up to the next Copom
 * meeting. Those days are asked for too, and a day after the one the answer was retrieved on is `SCHEDULED`, never
 * `OBSERVED`: it is what has been decided, and a later answer may change it.
 */
class SgsService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val codes: Map<String, Int>,
    private val monthly: Set<String> = emptySet(),
    private val scheduled: Set<String> = emptySet(),
    private val quarterly: Set<String> = emptySet(),
) : SourceService {
    // 2: leaves the running month out, reads scheduled days, and one row of a day the reference rate states twice.
    // 3: reads quarterly series.
    override val interpreter = Interpreter("bcb-sgs", "3")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesByCode = codes.entries.associate { it.value to it.key }

    init {
        require(seriesByCode.size == codes.size && codes.keys == series.map { it.seriesId }.toSet()) { "Each series needs its own SGS code" }
        require(monthly.all { it in codes }) { "Monthly series not among the codes: ${monthly - codes.keys}" }
        require(quarterly.all { it in codes && it !in monthly }) { "Quarterly series must be among the codes and not monthly: $quarterly" }
        require(scheduled.all { it in codes && it !in monthly && it !in quarterly }) { "Scheduled series must be daily series among the codes: $scheduled" }
    }

    /**
     * One window per request. Daily series are refused above ten years (HTTP 406), so their history is asked in
     * ten-year windows. Monthly and quarterly series come whole, as tried on 2026-12-30 with windows from 1900.
     */
    override fun plan(need: SyncNeed): List<RequestGroup> = need.seriesIds.flatMap { series ->
        val code = requireNotNull(codes[series]) { "Unknown series '$series'" }
        val years = if (series in monthly || series in quarterly) MONTHLY_MAX_YEARS else MAX_YEARS
        val end = if (series in scheduled) need.to.plusDays(SCHEDULE_HORIZON_DAYS) else need.to
        generateSequence(need.from) { it.plusYears(years) }.takeWhile { it <= end }.map { from ->
            val to = minOf(end, from.plusYears(years).minusDays(1))
            val uri = "${distribution.url}/bcdata.sgs.$code/dados?formato=json&dataInicial=${from.format(DATE)}&dataFinal=${to.format(DATE)}"
            RequestGroup(listOf(series), from, to, listOf(SourceRequest(distribution.id, URI(uri), answers = setOf(200, 404))))
        }.toList()
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val (code, first, last) = checkNotNull(ADDRESS.find(artifact.retrieval.requestUrl)) { "Not an SGS request" }.destructured
        val series = seriesByCode.getValue(code.toInt())
        val monthlySeries = series in monthly
        val quarterlySeries = series in quarterly
        val window = LocalDate.parse(first, DATE)..LocalDate.parse(last, DATE)
        val root = artifact.json()
        val retrievedOn = artifact.retrieval.retrievedAt.knowledgeDate()
        // The first day of the month or quarter that is running, for a series of one value per such period.
        val running = when {
            monthlySeries -> retrievedOn.withDayOfMonth(1)
            quarterlySeries -> LocalDate.of(retrievedOn.year, (retrievedOn.monthValue - 1) / 3 * 3 + 1, 1)
            else -> null
        }
        // An answer says nothing of days to come beyond the last one it lists, nor of a period that has not ended.
        val covered = if (running != null) {
            minOf(window.endInclusive, running.minusDays(1))
        } else if (series in scheduled) {
            val listed = root?.takeIf { it.isArray }?.mapNotNull { row -> runCatching { LocalDate.parse(row.path("data").asText(), DATE) }.getOrNull() }?.maxOrNull()
            minOf(window.endInclusive, maxOf(retrievedOn, listed ?: retrievedOn))
        } else {
            window.endInclusive
        }
        val covers = if (covered < window.start) emptyList() else listOf(StatedCoverage(series, window.start, covered))

        if (artifact.retrieval.httpStatus == 404) {
            val empty = root?.path("erro")?.path("detail")?.asText().orEmpty().endsWith("Value(s) not found")
            return if (empty) Interpretation(emptyList(), covers) else unusable("bcb-sgs.not-found", artifact, "Not the usual answer for an empty window")
        }
        if (root == null || !root.isArray) return unusable("bcb-sgs.layout", artifact, "Not a list of values")

        val problems = root.withIndex().mapNotNull { (i, row) ->
            val date = runCatching { LocalDate.parse(row.path("data").asText(), DATE) }.getOrNull()
            when {
                date == null -> problem("bcb-sgs.date", artifact, "No readable date: ${row.toString().take(200)}", "/$i", series)
                date !in window -> problem("bcb-sgs.window", artifact, "$date was not asked for", "/$i", series, date)
                monthlySeries && date.dayOfMonth != 1 ->
                    problem("bcb-sgs.monthly", artifact, "A monthly value must be dated the first of the month: $date", "/$i", series, date)
                quarterlySeries && (date.dayOfMonth != 1 || date.monthValue % 3 != 1) ->
                    problem("bcb-sgs.quarterly", artifact, "A quarterly value must be dated the first day of a quarter: $date", "/$i", series, date)
                number(row.path("valor").asText()) == null ->
                    problem("bcb-sgs.value", artifact, "No readable value: ${row.toString().take(200)}", "/$i/valor", series, date)
                else -> null
            }
        }
        val unreadable = problems.mapTo(mutableSetOf()) { it.evidence.single().locator!!.split("/")[1].toInt() }
        val unfinished = { row: IndexedValue<JsonNode> -> running != null && LocalDate.parse(row.value["data"].asText(), DATE) >= running }
        // The reference rate (TR) is the rate of the month of accrual that starts on a day, and its rows say where that
        // month ends (`dataFim`). The first of a month is stated twice: to the last day of the month and to the first of
        // the next. Only the row that ends on the same day of the next month is read, as on every other day.
        val monthFrom = { row: JsonNode ->
            runCatching { LocalDate.parse(row["dataFim"].asText(), DATE) == LocalDate.parse(row["data"].asText(), DATE).plusMonths(1) }.getOrDefault(false)
        }
        val statedTwice = root.groupBy { it.path("data").asText() }.filterValues { rows -> rows.size > 1 && rows.all { it.has("dataFim") } }
        // Without exactly one such row nothing says which to read: all are left, and the engine refuses the day aloud.
        val startsStatedTwice = statedTwice.filterValues { rows -> rows.count(monthFrom) == 1 }.keys
        val otherEnd = { row: IndexedValue<JsonNode> -> row.value.path("data").asText() in startsStatedTwice && !monthFrom(row.value) }
        val candidates = root.withIndex().filter { it.index !in unreadable && !unfinished(it) && !otherEnd(it) }.map { (i, row) ->
            val date = LocalDate.parse(row["data"].asText(), DATE)
            ObservationCandidate(
                series,
                when {
                    monthlySeries -> ReferencePeriod.month(YearMonth.from(date))
                    quarterlySeries -> ReferencePeriod(date, date.plusMonths(3).minusDays(1))
                    else -> ReferencePeriod.day(date)
                },
                number(row["valor"].asText()), if (series in scheduled && date > retrievedOn) ValueKind.SCHEDULED else ValueKind.OBSERVED,
                listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/$i/valor")),
            )
        }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        const val MAX_YEARS = 10L
        const val MONTHLY_MAX_YEARS = 200L

        /** How far past the asked window a scheduled series is asked for. The next Copom meeting is at most some seven weeks away. */
        const val SCHEDULE_HORIZON_DAYS = 90L
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT)
        val ADDRESS = Regex("""bcdata\.sgs\.(\d+)/dados\?formato=json&dataInicial=([\d/]+)&dataFinal=([\d/]+)$""")
    }
}

/** Plain decimals only. Anything else, such as an exponent or a comma, would be a change of format. */
internal fun number(text: String): BigDecimal? = text.takeIf { Regex("""-?\d{1,30}(\.\d{1,30})?""").matches(it) }?.let(::BigDecimal)
