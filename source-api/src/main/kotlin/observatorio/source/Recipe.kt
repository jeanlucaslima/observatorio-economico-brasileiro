package observatorio.source

import java.time.LocalDate
import observatorio.knowledge.Methodology

/** What a calculation does when an input it asks for is not there. */
sealed interface Completeness {
    /** Any missing input means no value. The default, since a sum that lacks a part looks like any other sum. */
    data object EveryInput : Completeness

    /**
     * Inputs that a register lists but that have no value may be left out, because the method says so: [because]. The
     * result says which. At least [minimumShare] of the inputs asked for must be there, by number.
     *
     * An input we should hold and do not is still missing: this is about what the publisher does not have.
     */
    data class ReportedOnly(val minimumShare: Double, val because: String) : Completeness {
        init {
            require(minimumShare > 0 && minimumShare <= 1) { "A share must be between 0 and 1" }
            require(because.isNotBlank()) { "Say why inputs may be left out" }
        }
    }
}

/**
 * The sum of one additive measure over the institutions that a register puts in some segments, period by period.
 *
 * Which institutions are asked for is decided by the register of each period, and never by which of them we hold. The
 * register is also the consolidation scope, so all inputs have the same perimeter.
 *
 * [method] is the recipe as readers see it. Its ID carries the version: another way to calculate is another method.
 */
data class SegmentSum(
    val seriesId: String,
    val method: Methodology,
    val register: String,
    val segments: Set<String>,
    /** The series of the measure, by the institution it is about. */
    val inputs: Map<String, String>,
    val completeness: Completeness = Completeness.EveryInput,
) {
    init {
        require(segments.isNotEmpty() && inputs.isNotEmpty()) { "$seriesId: a sum needs segments and inputs" }
        require(inputs.values.distinct().size == inputs.size && seriesId !in inputs.values) { "$seriesId: an input is counted twice, or is the sum itself" }
    }
}

/**
 * A service whose artifacts are snapshots of what we already hold, and not answers of a source.
 *
 * A snapshot is kept like any artifact, so a figure can be calculated again from exactly what it was calculated from.
 */
interface CalculatesSeries : SourceService {
    val sums: List<SegmentSum>

    /** Every register to look for memberships in, so that a group and its member are never added together. */
    val registers: Set<String>

    /** What a snapshot must cover to answer [request], which [plan] made. */
    fun window(request: SourceRequest): ClosedRange<LocalDate>
}
