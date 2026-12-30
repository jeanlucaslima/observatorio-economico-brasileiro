package observatorio.knowledge

import java.time.Instant
import java.time.LocalDate

private const val INFERRED = 1
private const val AUTHORITATIVE = 2

/** One dated appearance of a version. [at] is known only when a distribution served it to us. */
private data class Sighting(val day: LocalDate, val at: Instant?) {
    fun before(other: Sighting) =
        day < other.day || day == other.day && at != null && other.at != null && at < other.at
}

/**
 * Finds which of the [visible] versions was current at the close of [asOf].
 *
 * One version is later than another if:
 * - the source says it replaced the other. This outranks everything below;
 * - one distribution served the other first and never again after serving this one;
 * - every dated sighting of the other, up to [asOf], precedes every one of this version.
 *
 * The last two can disagree, for example when a release came out while an API still served the older
 * value. A version is current only if no other is at least as well supported as later. Otherwise all
 * contenders are returned.
 */
internal fun currentAmong(visible: List<DatedRevision>, asOf: LocalDate?): Pair<List<DatedRevision>, CurrentBasis> {
    if (visible.size == 1) return visible to CurrentBasis.ONLY_KNOWN_VERSION

    // An artifact giving several versions for one period does not say which of them is current.
    val timesServed = visible.flatMap { it.servings.distinct() }.groupingBy { it }.eachCount()
    val servings = visible.map { version -> version.servings.filter { timesServed.getValue(it) == 1 } }
    val sightings = visible.mapIndexed { i, version ->
        (version.publicOn.map { Sighting(it, null) } + servings[i].map { Sighting(it.at.knowledgeDate(), it.at) })
            .filter { asOf == null || it.day <= asOf }
    }

    fun inferred(earlier: Int, later: Int): Boolean {
        val first = servings[earlier].groupBy({ it.distributionId }, { it.at })
        val second = servings[later].groupBy({ it.distributionId }, { it.at })
        return first.any { (distribution, times) -> second[distribution]?.let { times.max() < it.min() } == true } ||
            sightings[earlier].isNotEmpty() && sightings[later].isNotEmpty() &&
            sightings[earlier].all { a -> sightings[later].all { b -> a.before(b) } }
    }

    val indexes = visible.indices
    val support = Array(visible.size) { earlier ->
        IntArray(visible.size) { later ->
            when {
                earlier == later -> 0
                visible[later].recorded.evidence.any {
                    it.claim == EvidenceClaim.SUPERSEDES && it.refersTo == visible[earlier].id
                } -> AUTHORITATIVE
                inferred(earlier, later) -> INFERRED
                else -> 0
            }
        }
    }
    // A chain of orderings is as strong as its weakest link.
    for (via in indexes) for (a in indexes) for (b in indexes) {
        if (a != b) support[a][b] = maxOf(support[a][b], minOf(support[a][via], support[via][b]))
    }

    // The only contenders left out are those that another version is better supported as following.
    val contenders = indexes.filter { i -> indexes.none { support[i][it] > support[it][i] } }
    val versions = contenders.map { visible[it] }
    if (versions.all { it.recorded.sameContentAs(versions.last().recorded) }) {
        val current = contenders.last()
        val weakest = indexes.filter { it != current }.minOf { support[it][current] }
        val basis = if (weakest == AUTHORITATIVE) CurrentBasis.AUTHORITATIVE_ORDER else CurrentBasis.INFERRED_ORDER
        return listOf(visible[current]) to basis
    }
    return versions to CurrentBasis.AMBIGUOUS
}
