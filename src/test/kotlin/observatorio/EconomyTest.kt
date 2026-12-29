package observatorio

import java.math.BigDecimal
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.ValueKind
import observatorio.memory.KnowledgeData
import observatorio.memory.SampleKnowledge

class EconomyTest {
    private val sample = runtimeFor(SampleKnowledge.data)

    private fun KnowledgeRuntime.realRate(asOf: String? = null, month: String = "2026-11-01") = data(
        """
        query(${'$'}month: Date!, ${'$'}asOf: Date) { economy { exPostRealInterestRate(month: ${'$'}month, asOf: ${'$'}asOf) {
          period { start end } asOf nominalPercent inflationPercent realPercent stage knownFrom unavailableReason
          inputs { externalCode dataset { publisher { code } } }
        } } }
        """,
        mapOf("month" to month, "asOf" to asOf),
    ).at("economy", "exPostRealInterestRate")

    @Test
    fun `economic concepts resolve to catalog series from different publishers`() {
        val economy = sample.data(
            """{ economy {
              policyRate { target { indicator { code } } effective { indicator { code } dataset { publisher { code } } } }
              consumerPriceIndex {
                indicator { producer { code } }
                monthlyChange { externalCode } twelveMonthChange { externalCode dataset { publisher { code } } } indexLevel { externalCode }
              }
              unknown: consumerPriceIndex(code: "NOPE") { code }
            } }""",
        ).at("economy")
        assertEquals("SELIC_TARGET", economy.at("policyRate", "target", "indicator", "code"))
        assertEquals("SELIC_EFFECTIVE", economy.at("policyRate", "effective", "indicator", "code"))
        assertEquals("BCB", economy.at("policyRate", "effective", "dataset", "publisher", "code"))
        assertEquals("IBGE", economy.at("consumerPriceIndex", "indicator", "producer", "code"))
        assertEquals("63", economy.at("consumerPriceIndex", "monthlyChange", "externalCode"))
        assertEquals("2265", economy.at("consumerPriceIndex", "twelveMonthChange", "externalCode"))
        assertEquals("IBGE", economy.at("consumerPriceIndex", "twelveMonthChange", "dataset", "publisher", "code"))
        assertEquals("2266", economy.at("consumerPriceIndex", "indexLevel", "externalCode"))
        assertNull(economy.at("unknown"))
    }

    @Test
    fun `derives the real rate from real Selic and IPCA data`() {
        val rate = sample.realRate()
        assertEquals("2025-12-01", rate.at("period", "start"))
        assertEquals("2026-11-30", rate.at("period", "end"))
        // BCB's rounded monthly series (SGS 4390) independently compounds to 14.14%.
        assertEquals(BigDecimal("14.1496"), rate.at("nominalPercent"))
        assertEquals(BigDecimal("4.82"), rate.at("inflationPercent"))
        assertEquals(BigDecimal("8.9006"), rate.at("realPercent"))
        assertEquals("BCB", rate.at("inputs", 0, "dataset", "publisher", "code"))
        assertEquals("IBGE", rate.at("inputs", 1, "dataset", "publisher", "code"))
    }

    @Test
    fun `backfilled inputs give no real rate before they were retrieved`() {
        val rate = sample.realRate(asOf = "2026-12-28")
        assertNull(rate.at("realPercent"))
        assertNull(rate.at("knownFrom"))
        assertEquals("INFLATION_UNAVAILABLE", rate.at("unavailableReason"))
    }

    @Test
    fun `months without full coverage give a reason instead of a number`() {
        assertEquals("INTEREST_INCOMPLETE", sample.realRate(month = "2026-10-01").at("unavailableReason"))
        assertEquals("INFLATION_UNAVAILABLE", sample.realRate(month = "2026-12-01").at("unavailableReason"))
    }

    @Test
    fun `the derived rate follows an inflation revision without leaking it`() {
        val runtime = runtimeFor(
            published(
                inflation("4.82", "2026-12-11", ReleaseStage.PROVISIONAL),
                inflation("5.00", "2026-12-20", ReleaseStage.FINAL),
            ),
        )
        assertEquals("INFLATION_UNAVAILABLE", runtime.realRate(asOf = "2026-12-10").at("unavailableReason"))

        val before = runtime.realRate(asOf = "2026-12-19")
        assertEquals(BigDecimal("8.9006"), before.at("realPercent"))
        assertEquals("PROVISIONAL", before.at("stage"))
        assertEquals("2026-12-11", before.at("knownFrom"))
        assertEquals("2026-12-19", before.at("asOf"))

        val after = runtime.realRate(asOf = "2026-12-20")
        assertEquals(BigDecimal("8.7139"), after.at("realPercent"))
        assertEquals("FINAL", after.at("stage"))
        assertEquals("2026-12-20", after.at("knownFrom"))
    }

    @Test
    fun `an estimated input is not treated as realized`() {
        val estimate = inflation("4.82", "2026-12-11", ReleaseStage.FINAL).copy(kind = ValueKind.ESTIMATED)
        val rate = runtimeFor(published(estimate)).realRate()
        assertEquals("INPUT_NOT_OBSERVED", rate.at("unavailableReason"))
        assertNull(rate.at("realPercent"))
    }

    /** Synthetic history: sample Selic as if published daily, with the given 12-month inflation revisions. */
    private fun published(vararg inflation: RecordedRevision): KnowledgeData {
        val selic = SampleKnowledge.data.revisions.filter { it.seriesId == "bcb-sgs-11" }
            .map { it.publishedAs(it.period.start, ReleaseStage.FINAL) }
        return SampleKnowledge.data.copy(revisions = selic + inflation)
    }

    private fun inflation(value: String, publishedOn: String, stage: ReleaseStage) =
        SampleKnowledge.data.revisions
            .single { it.seriesId == "ibge-sidra-1737-2265" && it.period.start == LocalDate.parse("2026-11-01") }
            .copy(value = BigDecimal(value))
            .publishedAs(LocalDate.parse(publishedOn), stage)

    private fun RecordedRevision.publishedAs(date: LocalDate, stage: ReleaseStage) = copy(
        publishedOn = date,
        stage = stage,
        evidence = evidence + Evidence(evidence.first().retrievalId, EvidenceClaim.VERSION_AVAILABILITY),
    )
}
