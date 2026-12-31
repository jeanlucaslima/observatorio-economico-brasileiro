package observatorio.connectors

import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Dataset
import observatorio.knowledge.Derivation
import observatorio.knowledge.DerivationInput
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.Methodology
import observatorio.knowledge.MissingReason
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesOrigin
import observatorio.knowledge.Severity
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.knowledge.overlapsAmong
import observatorio.source.Artifact
import observatorio.source.CalculatesSeries
import observatorio.source.Completeness
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SegmentSum
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/** Ourselves, as the producer of what we calculate. */
internal val OBSERVATORIO = Source("observatorio", "OBSERVATORIO", "Observatório Econômico Brasileiro")

private val SUMS = Dataset(
    "observatorio-segment-sums", "OBSERVATORIO_SEGMENT_SUMS", "Totals by segment of the financial system, calculated from IF.data", OBSERVATORIO.id, license = "ODbL",
)

/** A new way to calculate is a new method: never change what one of these says that it does. */
private val EVERY_INSTITUTION = Methodology(
    "observatorio-segment-sum-v1", "Sum over every institution of a segment, version 1",
    "We add the figures of every group and independent institution that IF.data's register 1009 (prudential conglomerates and independent institutions) puts in the segment in that " +
        "quarter. Members change with the register. If any of them has no figure, there is no total. The Banco Central does not state these totals.",
)
private const val REPORTING_SHARE = 0.9
private val REPORTING_INSTITUTIONS = Methodology(
    "observatorio-segment-sum-reporting-v1", "Sum over the institutions of a segment that reported, version 1",
    "As the sum over every institution, but one that the register lists and IF.data gives no figure for is left out, and named. At least 90% of the institutions, by number, must " +
        "have a figure. The total is therefore too low by what those left out would have added, and quarters with different gaps do not compare well.",
)

private class Total(val id: String, val segments: Set<String>, val name: String, val method: Methodology, val completeness: Completeness)

private val TOTALS = listOf(
    Total("s1", setOf("S1"), "all S1 institutions", EVERY_INSTITUTION, Completeness.EveryInput),
    Total("s2", setOf("S2"), "all S2 institutions", EVERY_INSTITUTION, Completeness.EveryInput),
    Total("s1-s2", setOf("S1", "S2"), "all S1 and S2 institutions", EVERY_INSTITUTION, Completeness.EveryInput),
    Total("s3", setOf("S3"), "all S3 institutions", EVERY_INSTITUTION, Completeness.EveryInput),
    Total(
        "s3-reporting", setOf("S3"), "S3 institutions that reported", REPORTING_INSTITUTIONS,
        Completeness.ReportedOnly(REPORTING_SHARE, "IF.data lists institutions whose accounts had not arrived when the quarter was published"),
    ),
)

/** Totals that no publisher states, over the institutions of `IfData.kt`. */
internal fun segmentSums(): PortfolioPart {
    val distribution = Distribution("observatorio-segment-sums-snapshots", SUMS.id, "What we held when we calculated: members, figures and which revisions they were")
    val measures = IF_COLUMNS.filter { it.additive }.map { column ->
        column to Indicator(
            "observatorio-${column.id}-sum", "OBSERVATORIO_${column.id.uppercase().replace('-', '_')}_SUM", "${column.title}, sum over institutions", OBSERVATORIO.id,
            "Calculated by us from IF.data's figures of each institution. ${column.description}", listOf(EVERY_INSTITUTION.id, REPORTING_INSTITUTIONS.id),
        )
    }
    val described = TOTALS.flatMap { total -> measures.map { (column, indicator) -> Triple(total, column, indicator) } }
    fun id(total: Total, column: IfColumn) = "observatorio-ifdata-${total.id}-${column.id}"
    return PortfolioPart(
        sources = listOf(OBSERVATORIO),
        datasets = listOf(SUMS),
        distributions = listOf(distribution),
        indicators = measures.map { it.second },
        methodologies = listOf(EVERY_INSTITUTION, REPORTING_INSTITUTIONS),
        series = described.map { (total, column, indicator) ->
            val segments = total.segments.joinToString("+")
            Series(
                id(total, column), "${total.id}/${column.id}", "${column.title}, ${total.name} (our calculation)", indicator.id, SUMS.id, Frequency.QUARTERLY, Transformation.NONE,
                column.unit, BRAZIL + Dimension("segment", "bcb-segment", segments, segments) + IfRegister.PRUDENTIAL.dimension, origin = SeriesOrigin.DERIVED,
            )
        },
        services = listOf(
            SegmentSumService(
                SUMS, distribution,
                described.map { (total, column, _) ->
                    SegmentSum(id(total, column), total.method, IfRegister.PRUDENTIAL.id, total.segments, IF_ENTITIES.associate { it.id to ifSeriesId(it, column) }, total.completeness)
                },
                IfRegister.entries.mapTo(sortedSetOf()) { it.id },
            ),
        ),
    )
}

/**
 * Calculates [sums] from a snapshot of our own store, which `SnapshotFetcher` makes.
 *
 * It is a source like any other, so each figure has an artifact, a parser version and a history. When an input is
 * revised, or the register moves an institution, the next run records a new version of the totals it changes.
 */
class SegmentSumService(
    private val dataset: Dataset,
    private val distribution: Distribution,
    override val sums: List<SegmentSum>,
    override val registers: Set<String>,
) : CalculatesSeries {
    override val interpreter = Interpreter("observatorio-segment-sums", "1")

    override val datasets = listOf(
        DatasetDescriptor(
            dataset, listOf(DistributionDescriptor(distribution)),
            sums.map {
                SeriesDescriptor(
                    it.seriesId, distribution.id, EveryMonths.QUARTERLY, IF_PUBLICATION, HistoricalCoverage(IF_START), RevisionPolicy(RevisionScope.Latest(5), Duration.ofDays(90)), Duration.ofDays(7),
                )
            },
        ),
    )

    /** Everything at once: it costs no request, and a register read late may change any quarter. */
    override fun plan(need: SyncNeed) = listOf(
        RequestGroup(need.seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI("$ADDRESS${dataset.id}/${need.from}/${need.to}")))),
    )

    override fun window(request: SourceRequest): ClosedRange<LocalDate> {
        val (from, to) = request.uri.toString().removePrefix("$ADDRESS${dataset.id}/").split('/').map(LocalDate::parse)
        return from..to
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val root = artifact.json()
        if (root?.path("snapshot")?.asInt() != 1) return unusable("segment-sums.snapshot", artifact, "Not a snapshot as we make them")
        val problems = mutableListOf<Finding>()
        val covers = mutableListOf<StatedCoverage>()
        val incomplete = sortedSetOf<String>()
        val candidates = root.path("periods").withIndex().flatMap { (i, node) ->
            val period = ReferencePeriod(LocalDate.parse(node["start"].asText()), LocalDate.parse(node["end"].asText()))
            sums.filter { it.register == node["register"].asText() }.mapNotNull { sum ->
                covers += StatedCoverage(sum.seriesId, period.start, period.start)
                try {
                    calculate(sum, period, node, artifact, "/periods/$i").also { if (it.derivation?.complete == false) incomplete += "${sum.seriesId} ${period.start}" }
                } catch (e: IllegalArgumentException) {
                    problems += problem("segment-sums.refused", artifact, e.message.orEmpty(), "/periods/$i", sum.seriesId, period.start)
                    null
                }
            }
        }
        if (incomplete.isNotEmpty()) {
            problems += Finding(
                "segment-sums.incomplete", QualityDimension.COMPLETENESS, Severity.WARNING, dataset.id,
                "${incomplete.size} totals lack inputs, and each names them: ${incomplete.joinToString()}", evidence = listOf(ArtifactPointer(artifact.retrieval.id)),
            )
        }
        return Interpretation(candidates, covers, problems)
    }

    private fun calculate(sum: SegmentSum, period: ReferencePeriod, node: JsonNode, artifact: Artifact, locator: String): ObservationCandidate {
        val members = node["institutions"].filter { it.path("segment").asText() in sum.segments }.map { it["id"].asText() }
        require(members.isNotEmpty()) { "The register has nobody in ${sum.segments}" }
        require(members.distinct().size == members.size) { "The register lists an institution twice" }
        val memberships = node["memberships"].map { said ->
            InstitutionStatement(said["id"].asText(), sum.register, period, said["id"].asText(), ArtifactPointer(artifact.retrieval.id), said["groups"].map { it.asText() })
        }
        val twice = overlapsAmong(members.toSet(), memberships)
        require(twice.isEmpty()) { "Would count twice: ${twice.joinToString { (member, group) -> "$member is part of $group" }}" }

        val held = node["values"].associateBy { it["series"].asText() }
        fun state(member: String) = sum.inputs[member]?.let { held[it]?.path("state")?.asText() } ?: NOT_HELD
        val used = members.filter { state(it) == VALUE }
        val unreported = members.filter { state(it) == NOT_REPORTED }
        val rule = sum.completeness
        val mayLeaveOut = rule is Completeness.ReportedOnly && used.size >= rule.minimumShare * members.size
        val missing = members.filter { state(it) != VALUE && !(mayLeaveOut && it in unreported) }
        val inputs = used.map { held.getValue(sum.inputs.getValue(it)) }
        val total = if (missing.isEmpty()) inputs.fold(BigDecimal.ZERO) { so, input -> so + BigDecimal(input["value"].asText()) } else null
        return ObservationCandidate(
            sum.seriesId, period, total, if (total == null) ValueKind.MISSING else ValueKind.OBSERVED,
            listOf(
                Evidence(artifact.retrieval.id, EvidenceClaim.DERIVED_VALUE, locator),
                Evidence(artifact.retrieval.id, EvidenceClaim.METHODOLOGY, refersTo = sum.method.id),
            ),
            missingReason = if (total == null) MissingReason.INCOMPLETE_INPUTS else null,
            derivation = Derivation(inputs.map { DerivationInput(it["revision"].asText(), it["series"].asText()) }, members.size, missing, if (mayLeaveOut) unreported else emptyList()),
        )
    }

    companion object {
        const val ADDRESS = "observatorio:derive/"

        /** There is one current figure, and it is an observed one. */
        const val VALUE = "VALUE"

        /** The publisher lists the institution and gives no figure. */
        const val NOT_REPORTED = "NOT_REPORTED"

        /** We never read a figure or its absence. Never a reason to leave an institution out. */
        const val NOT_HELD = "NOT_HELD"

        /** What we hold is not one observed figure: versions that contradict each other, or a forecast. */
        const val UNSETTLED = "UNSETTLED"
    }
}
