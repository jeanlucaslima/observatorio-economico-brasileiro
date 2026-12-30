package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private fun recording(name: String): ByteArray = checkNotNull(object {}.javaClass.getResource("/recorded/$name")) { name }.readBytes()

/**
 * Against excerpts of what the catalogue served on 2026-12-30: seven entries of the listing, the lines of Acre and Alagoas of
 * the file of October 2026, and those of Acre of the two files named for March 2023. The files keep the source's bytes.
 */
class TreasuryTransfersServiceTest : SourceServiceContract() {
    private val part = treasuryTransfers()
    override val service = part.services.single()
    override val need = need("2026-09-01", "2026-09-30")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")

    private fun need(from: String, to: String) = SyncNeed(
        "stn-transfers", "stn-transfers-ckan", part.series.map { it.id }, LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED),
    )

    override fun answer(request: SourceRequest): ByteArray {
        val url = request.uri.toString()
        return recording(
            when {
                "package_show" in url -> "stn-transfers-package.json"
                "2880330f" in url -> "stn-transfers-202610.csv"
                "737b9546" in url -> "stn-transfers-202303-partial.csv"
                "d31ebb7e" in url -> "stn-transfers-202303.csv"
                else -> error("Not recorded: $url")
            },
        )
    }

    private fun read(from: String = "2026-09-01", to: String = "2026-09-30", change: (SourceRequest) -> ByteArray = ::answer): Interpretation {
        val group = service.plan(need(from, to)).single()
        val artifacts = fetch(group).map { artifact ->
            val request = SourceRequest("stn-transfers-ckan", java.net.URI(artifact.retrieval.requestUrl))
            Artifact(artifact.retrieval, change(request))
        }
        return service.interpret(artifacts)
    }

    private fun Interpretation.value(series: String) = candidates.single { it.seriesId == series }.value!!.toPlainString()

    private fun Interpretation.rules() = problems.map { it.ruleId }

    @Test
    fun `reads a month of each state, adding the three ten-day amounts`() {
        val result = read()
        assertEquals(emptyList(), result.problems)
        assertEquals("444614798.04", result.value("stn-transfers-fpe-uf12"))
        assertEquals("500915514.05", result.value("stn-transfers-fpe-uf27"))
        assertEquals("108612128.83", result.value("stn-transfers-fundeb-uf12"))
        assertEquals("32320188.06", result.value("stn-transfers-fundeb-uniao-uf27"))
        assertEquals("-281146.64", result.value("stn-transfers-fundeb-ajuste-uf27"))
        assertEquals("10580320.97", result.value("stn-transfers-royalties-uf27"))
        assertTrue(result.candidates.all { it.period.start == LocalDate.parse("2026-09-01") && it.period.end == LocalDate.parse("2026-09-30") })
        // Acre has no line of the complement, so it has no value for it, and nothing is claimed.
        assertTrue(result.candidates.none { it.seriesId == "stn-transfers-fundeb-uniao-uf12" })
        assertTrue(result.covers.none { it.seriesId == "stn-transfers-fundeb-uniao-uf12" })
        assertEquals("lines 21, columns 4-6", result.candidates.single { it.seriesId == "stn-transfers-fpe-uf27" }.evidence.single().locator)
    }

    @Test
    fun `asks only for the files of the span, and never for the test uploads`() {
        fun asked(from: String, to: String) = fetchUrls(from, to).drop(1).map { it.substringAfter("/resource/").take(8) }
        assertEquals(listOf("2880330f"), asked("2026-09-01", "2026-09-30"))
        assertEquals(listOf("737b9546", "d31ebb7e"), asked("2023-03-01", "2023-03-31"))
        val whole = service.followUps(listing("1997-01-01", "2026-12-30")).map { it.uri.toString().substringAfter("/resource/").take(8) }
        assertEquals(setOf("2880330f", "737b9546", "d31ebb7e", "bde2060d", "1bb3522d"), whole.toSet())
    }

    private fun listing(from: String, to: String): Artifact {
        val url = service.plan(need(from, to)).single().requests.single().uri.toString()
        return Artifact(Retrieval("r", "stn-transfers", "stn-transfers-ckan", retrievedAt, url, "h"), recording("stn-transfers-package.json"))
    }

    private fun fetchUrls(from: String, to: String) = fetch(service.plan(need(from, to)).single()).map { it.retrieval.requestUrl }

    @Test
    fun `reads the file taken after the month, not the one taken before it ended`() {
        val result = read("2023-03-01", "2023-03-31")
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("r3"), result.candidates.flatMap { it.evidence }.map { it.retrievalId }.distinct())
        assertEquals("330014661.88", result.value("stn-transfers-fpe-uf12"))
    }

    @Test
    fun `leaves out a month whose only file stops short`() {
        val result = read("2023-03-01", "2023-03-31") { answer(it).let { bytes -> if ("d31ebb7e" in it.uri.toString()) recording("stn-transfers-202303-partial.csv") else bytes } }
        assertEquals(emptyList(), result.candidates)
        assertEquals(listOf("stn-transfers.incomplete"), result.rules())
        assertContains(result.problems.single().message, "2023-03")
    }

    @Test
    fun `refuses another layout, and a figure that is not a number`() {
        fun changed(edit: (String) -> String) = read { request ->
            val bytes = answer(request)
            if ("2880330f" in request.uri.toString()) edit(String(bytes, charset("windows-1252"))).toByteArray(charset("windows-1252")) else bytes
        }
        assertEquals(listOf("stn-transfers.layout"), changed { it.replaceFirst("UF;", "Estado;") }.rules())
        val result = changed { it.replaceFirst("AC;2026;09;175021167.62;", "AC;2026;09;n/d;") }
        assertEquals(listOf("stn-transfers.value"), result.rules())
        assertEquals("stn-transfers-fpe-uf12", result.problems.single().seriesId)
        assertTrue(result.candidates.none { it.seriesId == "stn-transfers-fpe-uf12" })
        assertEquals(listOf("stn-transfers.unknown-transfer"), changed { it.replace(";Royalties;", ";Novo Fundo;") }.rules())
    }
}
