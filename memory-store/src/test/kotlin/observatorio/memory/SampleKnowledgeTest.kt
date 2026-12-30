package observatorio.memory

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.KnownFromBasis
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.ValueKind

class SampleKnowledgeTest {
    private val store = InMemoryKnowledgeStore(SampleKnowledge.data)

    private fun observations(seriesId: String, asOf: String? = null) = runBlocking {
        store.observations(ObservationQuery(seriesId, asOf = asOf?.let(LocalDate::parse), limit = 1000)).observations
    }

    @Test
    fun `future Selic target dates are scheduled, not observed`() {
        val byKind = observations("bcb-sgs-432").groupBy { it.current!!.recorded.kind }
        assertEquals(LocalDate.parse("2026-12-29"), byKind.getValue(ValueKind.OBSERVED).last().period.start)
        assertEquals(LocalDate.parse("2026-12-30"), byKind.getValue(ValueKind.SCHEDULED).first().period.start)
        assertEquals(LocalDate.parse("2027-01-27"), byKind.getValue(ValueKind.SCHEDULED).last().period.start)
    }

    @Test
    fun `IPCA revisions cite both IBGE artifacts and where to look in them`() {
        val november = observations("ibge-sidra-1737-63").last().current!!.recorded
        assertEquals(
            listOf(
                Evidence("sample-ibge-sidra-1737", EvidenceClaim.OBSERVATION_VALUE, "/13/V"),
                Evidence("sample-ibge-sidra-1737-periods", EvidenceClaim.MODIFICATION_TIMING, "/563/modificacao", november.sourceModifiedOn),
            ),
            november.evidence,
        )
    }

    @Test
    fun `backfilled values are not claimed to have been known earlier`() {
        SampleKnowledge.data.series.forEach { assertEquals(emptyList(), observations(it.id, asOf = "2026-12-28"), it.id) }
        assertEquals(
            setOf(KnownFromBasis.RETRIEVED),
            observations("ibge-sidra-1737-63").map { it.current!!.availability.basis }.toSet(),
        )
    }
}
