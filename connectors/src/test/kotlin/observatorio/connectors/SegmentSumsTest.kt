package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import observatorio.knowledge.MissingReason
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

class SegmentSumServiceTest : SourceServiceContract() {
    override val service = Portfolio().services.filterIsInstance<SegmentSumService>().single()
    override val need = SyncNeed(
        "observatorio-segment-sums", "observatorio-segment-sums-snapshots", listOf("observatorio-ifdata-s1-total-assets"), LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31"),
        setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-31T12:00:00Z")

    /** An institution of a snapshot: its segment, and the state and value of each of its figures. */
    private class Bank(val entity: IfEntity, val segment: String, val state: String, val value: String? = null)

    private val entities = IF_ENTITIES.filter { it.code.startsWith("C") }

    private fun snapshot(banks: List<Bank>, memberships: String = ""): ByteArray {
        val institutions = banks.joinToString(",") { """{"id":"${it.entity.id}","name":"x","segment":"${it.segment}"}""" }
        val values = banks.filter { it.state != SegmentSumService.NOT_HELD }.flatMap { bank -> IF_COLUMNS.map { bank to it } }.joinToString(",") { (it, column) ->
            """{"series":"${ifSeriesId(it.entity, column)}","state":"${it.state}","revision":"rev-${it.entity.code}${if (column.id == "total-assets") "" else "-${column.id}"}"${it.value?.let { v -> ",\"value\":\"$v\"" }.orEmpty()}}"""
        }
        return """{"snapshot":1,"periods":[{"register":"bcb-ifdata-1009","start":"2026-07-01","end":"2026-09-30","institutions":[$institutions],"memberships":[$memberships],"values":[$values]}]}"""
            .toByteArray()
    }

    override fun answer(request: SourceRequest) = snapshot(
        listOf(Bank(entities[0], "S1", "VALUE", "1.10"), Bank(entities[1], "S1", "VALUE", "2.05"), Bank(entities[2], "S2", "VALUE", "7"), Bank(entities[3], "S3", "VALUE", "4")),
    )

    private fun read(banks: List<Bank>, memberships: String = ""): Interpretation = service.interpret(
        listOf(Artifact(Retrieval("r", need.datasetId, need.distributionId, retrievedAt, "observatorio:derive/x/2026-01-01/2026-12-31", "h"), snapshot(banks, memberships))),
    )

    private fun Interpretation.of(total: String) = candidates.single { it.seriesId == "observatorio-ifdata-$total-total-assets" }

    @Test
    fun `adds exactly the institutions of each segment and names them`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals("3.15", result.of("s1").value!!.toPlainString())
        assertEquals("10.15", result.of("s1-s2").value!!.toPlainString())
        val derivation = result.of("s1").derivation!!
        assertEquals(Triple(2, 2, true), Triple(derivation.expected, derivation.inputs.size, derivation.complete))
        assertEquals(entities.take(2).map { "rev-${it.code}" }, derivation.inputs.map { it.revisionId })
        assertEquals("observatorio-segment-sum-v1", result.of("s1").evidence.last().refersTo)
        assertTrue(result.candidates.none { "basel" in it.seriesId }, "a ratio is never added")
    }

    @Test
    fun `one missing input leaves no total, and is named`() {
        listOf("NOT_HELD", "NOT_REPORTED", "UNSETTLED").forEach { state ->
            val result = read(listOf(Bank(entities[0], "S1", "VALUE", "1"), Bank(entities[1], "S1", state)))
            val total = result.of("s1")
            assertNull(total.value)
            assertEquals(MissingReason.INCOMPLETE_INPUTS, total.missingReason)
            assertEquals(listOf(entities[1].id), total.derivation!!.missing)
            total.toRevision()
            assertContains(result.problems.single { it.ruleId == "segment-sums.incomplete" }.message, "observatorio-ifdata-s1-total-assets 2026-07-01")
        }
    }

    @Test
    fun `the method for those that reported leaves out only what the publisher lacks, and not too many`() {
        fun total(reported: Int, vararg others: String) =
            read(entities.take(reported + others.size).mapIndexed { i, it -> if (i < reported) Bank(it, "S3", "VALUE", "1") else Bank(it, "S3", others[i - reported]) }).of("s3-reporting")
        val partial = total(9, "NOT_REPORTED")
        assertEquals("9" to listOf(entities[9].id), partial.value!!.toPlainString() to partial.derivation!!.notApplicable)
        assertEquals("observatorio-segment-sum-reporting-v1", partial.evidence.last().refersTo)
        partial.toRevision()
        assertNull(total(8, "NOT_REPORTED").value, "fewer than 90%")
        assertNull(total(18, "NOT_HELD").value, "we should have read it")
        assertNull(total(18, "UNSETTLED").value)
    }

    @Test
    fun `never adds a group and its member`() {
        val (group, member) = entities
        val between = "bcb-financial-conglomerate-C0000001"
        val chain = """{"id":"${member.id}","groups":["$between"]},{"id":"$between","groups":["${group.id}"]}"""
        val result = read(listOf(Bank(group, "S1", "VALUE", "1"), Bank(member, "S1", "VALUE", "2")), chain)
        assertTrue(result.candidates.none { it.seriesId == "observatorio-ifdata-s1-total-assets" })
        val problem = result.problems.first { it.seriesId == "observatorio-ifdata-s1-total-assets" }
        assertEquals(Severity.ERROR, problem.severity)
        assertContains(problem.message, "${member.id} is part of ${group.id}")
    }
}
