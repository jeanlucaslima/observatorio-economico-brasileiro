package observatorio.source

import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution

/** What it means when a value we hold is missing from an answer that covers its period. */
enum class AbsenceMeaning {
    /** Nothing is concluded. The value stays, and the absence is reported. */
    UNKNOWN,

    /** The source is documented to remove values it withdraws. */
    WITHDRAWN,
}

/** How a dataset behaves. What it is lives in the catalog, and is the same whoever serves it. */
data class DatasetDescriptor(
    val dataset: Dataset,
    val distributions: List<DistributionDescriptor>,
    val series: List<SeriesDescriptor>,
    val absence: AbsenceMeaning = AbsenceMeaning.UNKNOWN,
) {
    init {
        val ids = distributions.map { it.distribution.id }
        require(ids.isNotEmpty() && ids.distinct().size == ids.size) { "${dataset.id}: needs distinct distributions" }
        distributions.forEach {
            require(it.distribution.datasetId == dataset.id) { "${it.distribution.id} does not distribute ${dataset.id}" }
        }
        require(series.distinctBy { it.seriesId to it.distributionId }.size == series.size) { "${dataset.id}: a series is described twice" }
        series.forEach { require(it.distributionId in ids) { "${it.seriesId}: unknown distribution '${it.distributionId}'" } }
    }

    fun distribution(id: String): DistributionDescriptor = distributions.single { it.distribution.id == id }
}

/** [delay] is how much later than the publication itself this distribution usually has the data. */
data class DistributionDescriptor(val distribution: Distribution, val delay: Duration = Duration.ZERO) {
    init {
        require(!delay.isNegative) { "${distribution.id}: a delay cannot be negative" }
    }
}

/** How one series behaves on one distribution. Each part answers one question and can change alone. */
data class SeriesDescriptor(
    val seriesId: String,
    val distributionId: String,
    /** Which periods exist? */
    val calendar: ObservationCalendar,
    /** When may each be published? */
    val publication: PublicationPolicy,
    /** How far back and forward does the series go? */
    val coverage: HistoricalCoverage,
    /** Which values may change later, and how often do we look? */
    val revisions: RevisionPolicy,
    /** How long to wait before looking again for something that was not there, or that may never come. */
    val recheckEvery: Duration,
) {
    init {
        require(recheckEvery > Duration.ZERO) { "$seriesId: recheckEvery must be positive" }
    }
}

/** The periods a source is expected to cover. [through] is set only for a series that has ended. */
data class HistoricalCoverage(val from: LocalDate, val through: LocalDate? = null) {
    init {
        require(through == null || through >= from) { "Coverage ends ($through) before it starts ($from)" }
    }
}

/** Which of the periods we hold may have been revised since we looked. */
sealed interface RevisionScope {
    data object None : RevisionScope

    /** The latest [periods] that we hold. */
    data class Latest(val periods: Int) : RevisionScope {
        init {
            require(periods > 0) { "A lookback needs at least one period" }
        }
    }

    data object Everything : RevisionScope
}

/**
 * Look again at [scope] whenever [every] has passed since the last look.
 *
 * Whatever the scope, a period is also looked at again when the source reports modifying it after our
 * last look. Neither recovers versions that came and went in between.
 */
data class RevisionPolicy(val scope: RevisionScope, val every: Duration) {
    init {
        require(every > Duration.ZERO) { "A revision check needs a positive interval" }
    }

    companion object {
        val NONE = RevisionPolicy(RevisionScope.None, Duration.ofDays(1))
    }
}
