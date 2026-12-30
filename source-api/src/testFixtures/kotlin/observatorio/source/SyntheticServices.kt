package observatorio.source

import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.Severity
import observatorio.knowledge.ValueKind
import observatorio.knowledge.knowledgeDate

/** The dataset both synthetic services distribute, and how it behaves. */
object Synthetic {
    val dataset = Dataset("synthetic", "SYN", "Synthetic monthly index", "synthetic-office")
    val api = Distribution("synthetic-api", dataset.id, "API", "https://synthetic.example/api")
    val file = Distribution("synthetic-file", dataset.id, "Yearly file", "https://synthetic.example/files")

    /** Series IDs by external code. */
    val series = mapOf("AAA" to "syn-aaa", "BBB" to "syn-bbb")

    /** Published 5 to 10 days after each month ends. The last year is checked for revisions weekly. */
    fun descriptor(seriesId: String, distribution: Distribution) = SeriesDescriptor(
        seriesId, distribution.id, EveryMonths.MONTHLY,
        AfterPeriodEnds(Duration.ofDays(5), Duration.ofDays(10), KNOWLEDGE_ZONE),
        HistoricalCoverage(LocalDate.parse("2025-01-01")),
        RevisionPolicy(RevisionScope.Latest(12), Duration.ofDays(7)),
        recheckEvery = Duration.ofHours(6),
    )

    internal fun code(seriesId: String) = series.entries.single { it.value == seriesId }.key

    /** Reads `code,month,value,stage`, or explains why it cannot. */
    internal fun read(artifact: Artifact, line: Int, cells: List<String>, evidence: List<Evidence>): Result<ObservationCandidate> = runCatching {
        val value = cells[2].takeIf { it != "-" }?.let(::BigDecimal)
        ObservationCandidate(
            requireNotNull(series[cells[0]]) { "Unknown code '${cells[0]}'" },
            ReferencePeriod.month(YearMonth.parse(cells[1])),
            value,
            if (value == null) ValueKind.MISSING else ValueKind.OBSERVED,
            evidence,
            if (cells[3].isEmpty()) ReleaseStage.UNSPECIFIED else ReleaseStage.valueOf(cells[3]),
        )
    }.recoverCatching { throw IllegalArgumentException("Line $line of ${artifact.retrieval.id}: ${it.message}", it) }

    internal fun problem(message: String, artifact: Artifact, line: Int? = null) = Finding(
        "synthetic.unreadable", QualityDimension.VALIDITY, Severity.ERROR, dataset.id, message,
        evidence = listOf(ArtifactPointer(artifact.retrieval.id, line?.let { "line=$it" })),
    )
}

/** Pages of current values, plus an optional modification index. */
class SyntheticApiService(version: String = "1") : SourceService {
    override val interpreter = Interpreter("synthetic-api", version)

    override val datasets = listOf(
        DatasetDescriptor(
            Synthetic.dataset,
            listOf(DistributionDescriptor(Synthetic.api)),
            Synthetic.series.values.map { Synthetic.descriptor(it, Synthetic.api) },
        ),
    )

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val codes = need.seriesIds.joinToString(",", transform = Synthetic::code)
        // At most two years at a time.
        return generateSequence(need.from) { it.plusYears(2) }.takeWhile { it <= need.to }.map { from ->
            val to = minOf(need.to, from.plusYears(2).minusDays(1))
            fun request(path: String, extra: String, required: Boolean) = SourceRequest(
                Synthetic.api.id, URI("${Synthetic.api.url}/$path?codes=$codes&from=$from&to=$to$extra"), required = required,
            )
            RequestGroup(need.seriesIds, from, to, listOf(request("values", "&page=1", true), request("index", "", false)))
        }.toList()
    }

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        val next = artifact.text().lines().last().takeIf { it.startsWith("next,") }?.substringAfter(",") ?: return emptyList()
        return listOf(SourceRequest(Synthetic.api.id, URI(artifact.retrieval.requestUrl.replace(Regex("page=\\d+"), "page=$next"))))
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val (indexes, pages) = artifacts.partition { "/index?" in it.retrieval.requestUrl }
        val problems = mutableListOf<Finding>()

        val modified = indexes.flatMap { index ->
            index.text().lines().drop(1).filter { it != "end" }.mapIndexed { i, line ->
                val (code, month, date) = line.split(",")
                (code to month) to Evidence(index.retrieval.id, EvidenceClaim.MODIFICATION_TIMING, "line=${i + 2}", LocalDate.parse(date))
            }
        }.toMap()
        val candidates = pages.flatMap { page ->
            page.text().lines().withIndex().drop(1).filter { (_, line) -> line != "end" && !line.startsWith("next,") }.mapNotNull { (i, line) ->
                val cells = line.split(",")
                val value = Evidence(page.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "line=${i + 1}")
                Synthetic.read(page, i + 1, cells, listOfNotNull(value, modified[cells[0] to cells.getOrNull(1).orEmpty()]))
                    .onFailure { problems += Synthetic.problem(it.message!!, page, i + 1) }.getOrNull()
            }
        }
        val complete = pages.any { it.text().endsWith("\nend") }
        if (!complete) problems += Synthetic.problem("The last page is missing or cut short", pages.last())
        val query = queryOf(pages.first().retrieval.requestUrl)
        return Interpretation(
            candidates,
            if (!complete) emptyList() else query.getValue("codes").split(",").map {
                StatedCoverage(Synthetic.series.getValue(it), LocalDate.parse(query["from"]), LocalDate.parse(query["to"]))
            },
            problems,
            modified.map { (key, evidence) ->
                PublicationNotice(
                    Synthetic.series.getValue(key.first), YearMonth.parse(key.second).atDay(1),
                    ArtifactPointer(evidence.retrievalId, evidence.locator), modifiedOn = evidence.date,
                )
            },
        )
    }
}

/** One file with every edition ever published, behind a login. Published a day after the API. */
class SyntheticFileService(version: String = "1") : SourceService {
    override val interpreter = Interpreter("synthetic-file", version)

    override val datasets = listOf(
        DatasetDescriptor(
            Synthetic.dataset,
            listOf(DistributionDescriptor(Synthetic.file, delay = Duration.ofDays(1))),
            Synthetic.series.values.map { Synthetic.descriptor(it, Synthetic.file) },
        ),
    )

    /** The file cannot be fetched in part, so it always covers everything. */
    override fun plan(need: SyncNeed): List<RequestGroup> = listOf(
        RequestGroup(
            Synthetic.series.values.toList(), minOf(need.from, START), need.to,
            listOf(SourceRequest(Synthetic.file.id, URI("${Synthetic.file.url}/all.csv"), credential = CredentialRef("synthetic-file"))),
        ),
    )

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val file = artifacts.single()
        val lines = file.text().lines()
        val problems = mutableListOf<Finding>()
        val complete = lines.last() == "end"
        if (!complete) problems += Synthetic.problem("The file is cut short", file)

        val rows = lines.withIndex().drop(1).filter { it.value != "end" }.map { (i, line) -> i + 1 to line.split(",") }
        val latest = rows.associate { (line, cells) -> cells.take(2) to line }
        val candidates = rows.mapNotNull { (line, cells) ->
            runCatching {
                val isLatest = latest[cells.take(2)] == line
                val evidence = listOf(
                    Evidence(file.retrieval.id, if (isLatest) EvidenceClaim.OBSERVATION_VALUE else EvidenceClaim.PAST_EDITION_VALUE, "line=$line"),
                    Evidence(file.retrieval.id, EvidenceClaim.VERSION_AVAILABILITY, "line=$line", LocalDate.parse(cells[4])),
                )
                Synthetic.read(file, line, cells, evidence).getOrThrow()
            }.onFailure { problems += Synthetic.problem(it.message ?: "Unreadable", file, line) }.getOrNull()
        }
        // A complete file holds everything published by the time it was fetched, so later gaps are real.
        val through = file.retrieval.retrievedAt.knowledgeDate()
        return Interpretation(
            candidates,
            if (!complete) emptyList() else Synthetic.series.values.map { StatedCoverage(it, START, through) },
            problems,
        )
    }

    private companion object {
        val START: LocalDate = LocalDate.parse("2025-01-01")
    }
}
