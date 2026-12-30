package observatorio.connectors

import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import observatorio.knowledge.MissingReason
import observatorio.knowledge.Retrieval
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private fun recorded(name: String): ByteArray = checkNotNull(object {}.javaClass.getResource("/recorded/$name")) { name }.readBytes()

private fun need(distribution: String, dataset: String, series: String, from: String, to: String) =
    SyncNeed(dataset, distribution, listOf(series), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

private val AT: Instant = Instant.parse("2026-12-30T02:00:00Z")

/** Against answers recorded on 2026-12-29. */
class SgsServiceTest : SourceServiceContract() {
    override val service = Portfolio().services.filterIsInstance<SgsService>().single()
    override val need = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-11", "2026-12-01", "2026-12-31")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = recorded("sgs-11-2026-12.json")

    private fun read(bytes: ByteArray, status: Int = 200): Interpretation {
        val url = service.plan(need).single().requests.single().uri.toString()
        return service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, url, "h", httpStatus = status), bytes)))
    }

    @Test
    fun `reads real values and where they are`() {
        val result = read(answer(service.plan(need).single().requests.single()))
        assertEquals(20, result.candidates.size)
        assertEquals("0.050788", result.candidates.last().value!!.toPlainString())
        assertEquals(LocalDate.parse("2026-12-29"), result.candidates.last().period.start)
        assertEquals("/0/valor", result.candidates.first().evidence.single().locator)
    }

    @Test
    fun `splits what the API would refuse`() {
        val groups = service.plan(need.copy(from = LocalDate.parse("1986-06-04")))
        assertEquals(5, groups.size)
        assertEquals("1986-06-04" to "1996-06-03", groups.first().let { it.from.toString() to it.to.toString() })
        assertContains(groups.first().requests.single().uri.toString(), "dataInicial=04/06/1986&dataFinal=03/06/1996")
    }

    @Test
    fun `asks past today for a series that lists days to come, and calls those days scheduled`() {
        val target = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-432", "2026-12-20", "2026-12-30")
        val request = service.plan(target).single().requests.single()
        assertContains(request.uri.toString(), "bcdata.sgs.432/dados?formato=json&dataInicial=20/12/2026&dataFinal=30/03/2027")
        // The answer of 2026-12-30, shortened: the target is listed up to the Copom meeting of January.
        val answer = """[{"data":"29/12/2026","valor":"13.75"},{"data":"30/12/2026","valor":"13.75"},{"data":"31/12/2026","valor":"13.75"},{"data":"27/01/2027","valor":"13.75"}]"""
        val at = java.time.Instant.parse("2026-12-30T12:00:00Z")
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", at, request.uri.toString(), "h", httpStatus = 200), answer.toByteArray())))
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("OBSERVED", "OBSERVED", "SCHEDULED", "SCHEDULED"), result.candidates.map { it.kind.name })
        // Nothing is claimed about the days after the last one listed.
        assertEquals(LocalDate.parse("2026-12-20") to LocalDate.parse("2027-01-27"), result.covers.single().let { it.from to it.to })
        // A series that lists no days to come is asked up to today only, and all its days are observed.
        assertContains(service.plan(need).single().requests.single().uri.toString(), "dataFinal=31/12/2026")
    }

    @Test
    fun `a start day stated with two ends is read once, with the end a month later`() {
        val tr = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-226", "2026-11-30", "2026-12-02")
        val request = service.plan(tr).single().requests.single()
        // Rows of the answer of 2026-12-30.
        val answer = """[{"data":"30/11/2026","dataFim":"30/12/2026","valor":"0.1690"},{"data":"01/12/2026","dataFim":"31/12/2026","valor":"0.1687"},""" +
            """{"data":"01/12/2026","dataFim":"01/01/2027","valor":"0.1705"},{"data":"02/12/2026","dataFim":"02/01/2027","valor":"0.1688"}]"""
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, request.uri.toString(), "h", httpStatus = 200), answer.toByteArray())))
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("0.1690", "0.1705", "0.1688"), result.candidates.map { it.value!!.toPlainString() })
        assertEquals("/2/valor", result.candidates[1].evidence.single().locator)
    }

    @Test
    fun `a day stated twice without one end a month later keeps every row, for the engine to refuse`() {
        val request = service.plan(need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-226", "2026-11-30", "2026-12-02")).single().requests.single()
        val answer = """[{"data":"01/12/2026","dataFim":"31/12/2026","valor":"0.1687"},{"data":"01/12/2026","dataFim":"02/01/2027","valor":"0.1705"}]"""
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, request.uri.toString(), "h", httpStatus = 200), answer.toByteArray())))
        assertEquals(listOf("0.1687", "0.1705"), result.candidates.map { it.value!!.toPlainString() })
        assertEquals(listOf(LocalDate.parse("2026-12-01")), result.candidates.map { it.period.start }.distinct())
    }

    @Test
    fun `the real 404 for an empty window is an answer, any other 404 is not`() {
        val empty = read(recorded("sgs-11-empty.json"), 404)
        assertEquals(1 to 0, empty.covers.size to empty.candidates.size + empty.problems.size)
        val other = read("<html>Not found</html>".toByteArray(), 404)
        assertEquals(0 to 1, other.covers.size to other.problems.size)
    }

    @Test
    fun `claims nothing about an answer cut short or replaced`() {
        val whole = recorded("sgs-11-2026-12.json")
        listOf(whole.copyOf(whole.size - 20), whole + whole, ByteArray(0), "{}".toByteArray(), "<html>".toByteArray(), recorded("sgs-11-too-long.json"))
            .map(::read).forEach { assertEquals(Triple(0, 0, 1), Triple(it.candidates.size, it.covers.size, it.problems.size)) }
    }

    @Test
    fun `reports rows it cannot read, by date if there is one`() {
        val rows = """[{"data":"01/12/2026","valor":"0.05"},{"data":"02/12/2026","valor":"0,05"},{"data":"31/02/2026","valor":"1"},
            {"data":"01/01/2020","valor":"1"},{"data":"03/12/2026"},{"data":"04/12/2026","valor":"1E+9"}]"""
        val result = read(rows.toByteArray())
        assertEquals(1, result.candidates.size)
        assertEquals(listOf("2026-12-02", null, "2020-01-01", "2026-12-03", "2026-12-04"), result.problems.map { it.periodStart?.toString() })
    }

    @Test
    fun `reads the dollar series through the same service`() {
        val fx = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-1", "2026-12-01", "2026-12-31")
        val url = service.plan(fx).single().requests.single().uri.toString()
        assertContains(url, "bcdata.sgs.1/dados")
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, url, "h", httpStatus = 200), recorded("sgs-1-2026-12.json"))))
        assertEquals(20, result.candidates.size)
        assertEquals(emptyList(), result.problems)
        assertEquals("bcb-sgs-1", result.candidates.last().seriesId)
        assertEquals("5.6797", result.candidates.last().value!!.toPlainString())
        assertEquals(LocalDate.parse("2026-12-29"), result.candidates.last().period.start)
    }

    @Test
    fun `reads a monthly series as whole months`() {
        val monthly = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-29037", "2026-01-01", "2026-12-31")
        val url = service.plan(monthly).single().requests.single().uri.toString()
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, url, "h", httpStatus = 200), recorded("sgs-29037-2026.json"))))
        assertEquals(10, result.candidates.size)
        assertEquals(emptyList(), result.problems)
        val october = result.candidates.last()
        assertEquals("bcb-sgs-29037", october.seriesId)
        assertEquals("50.14", october.value!!.toPlainString())
        assertEquals("2026-10-01" to "2026-10-31", october.period.start.toString() to october.period.end.toString())
    }

    @Test
    fun `leaves out a month that is still running`() {
        val monthly = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-4390", "2026-11-01", "2026-12-31")
        val url = service.plan(monthly).single().requests.single().uri.toString()
        val rows = """[{"data":"01/11/2026","valor":"1.00"},{"data":"01/12/2026","valor":"0.90"}]"""
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, url, "h", httpStatus = 200), rows.toByteArray())))
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf(LocalDate.parse("2026-11-01")), result.candidates.map { it.period.start })
        assertEquals(LocalDate.parse("2026-11-30"), result.covers.single().to)
    }

    @Test
    fun `a monthly value not dated the first of the month is refused`() {
        val monthly = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-29037", "2026-01-01", "2026-12-31")
        val url = service.plan(monthly).single().requests.single().uri.toString()
        val rows = """[{"data":"01/01/2026","valor":"49.92"},{"data":"15/02/2026","valor":"49.81"}]"""
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, url, "h", httpStatus = 200), rows.toByteArray())))
        assertEquals(1, result.candidates.size)
        assertEquals("bcb-sgs.monthly", result.problems.single().ruleId)
        assertEquals(LocalDate.parse("2026-02-15"), result.problems.single().periodStart)
    }

    @Test
    fun `reads another monthly series, credit to GDP`() {
        val monthly = need("bcb-sgs-api", "bcb-sgs", "bcb-sgs-20622", "2026-01-01", "2026-12-31")
        val url = service.plan(monthly).single().requests.single().uri.toString()
        val result = service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", AT, url, "h", httpStatus = 200), recorded("sgs-20622-2026.json"))))
        assertEquals(11, result.candidates.size)
        assertEquals(emptyList(), result.problems)
        val november = result.candidates.single { it.period.start == LocalDate.parse("2026-11-01") }
        assertEquals("55.23", november.value!!.toPlainString())
        assertEquals(LocalDate.parse("2026-11-30"), november.period.end)
    }

    @Test
    fun `the holiday calendar matches ten years of published days`() {
        val days = ObjectMapper().readTree(recorded("sgs-11-2017-2026.json"))
            .map { LocalDate.parse(it["data"].asText(), DateTimeFormatter.ofPattern("dd/MM/yyyy")) }
        val expected = BankHolidays.businessDays.periods(LocalDate.parse("2017-01-01"), LocalDate.parse("2026-12-29")).periods
        assertEquals(emptySet(), expected.map { it.period.start }.toSet() - days.toSet(), "expected but not published")
        assertEquals(emptySet(), days.toSet() - expected.map { it.period.start }.toSet(), "published on a holiday")
        assertEquals(true, expected.all { it.certain })
    }
}

class SidraServiceTest : SourceServiceContract() {
    override val service = Portfolio().services.filterIsInstance<SidraService>().single()
    override val need = need("ibge-sidra-1737-api", "ibge-sidra-1737", "ibge-sidra-1737-2265", "2026-09-01", "2027-12-31")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = recorded("sidra-1737-recent.json")

    private fun read(bytes: ByteArray, months: String = "202609-202712") = service.interpret(
        listOf(
            Artifact(
                Retrieval("r", "ibge-sidra-1737", "ibge-sidra-1737-api", AT, "https://apisidra.ibge.gov.br/values/t/1737/n1/all/v/2265/p/$months", "h", httpStatus = 200),
                bytes,
            ),
        ),
    )

    @Test
    fun `reads real values and where they are`() {
        val result = read(recorded("sidra-1737-recent.json"))
        assertEquals(3, result.candidates.size)
        assertEquals("4.82", result.candidates.last().value!!.toPlainString())
        assertEquals("2026-11-01" to "2026-11-30", result.candidates.last().period.let { it.start.toString() to it.end.toString() })
        assertEquals("/3/V", result.candidates.last().evidence.single().locator)
    }

    @Test
    fun `values the source says do not exist are recorded as missing`() {
        val result = read(recorded("sidra-1737-start.json"), "197912-198102")
        assertEquals(emptyList(), result.problems)
        assertEquals(12, result.candidates.count { it.missingReason == MissingReason.UNAVAILABLE && it.value == null })
        assertEquals("99.25", result.candidates.single { it.period.start == LocalDate.parse("1980-12-01") }.value!!.toPlainString())
        assertNull(result.candidates.last().missingReason)
    }

    @Test
    fun `a header alone means nothing for that window`() {
        val result = read(recorded("sidra-1737-future.json"), "203001-203012")
        assertEquals(Triple(0, 1, 0), Triple(result.candidates.size, result.covers.size, result.problems.size))
    }

    @Test
    fun `reads several variables of one table at once`() {
        val url = "https://apisidra.ibge.gov.br/values/t/1737/n1/all/v/2265,63,69/p/202609-202611"
        val result = service.interpret(
            listOf(Artifact(Retrieval("r", "ibge-sidra-1737", "ibge-sidra-1737-api", AT, url, "h", httpStatus = 200), recorded("sidra-1737-vars-recent.json"))),
        )
        assertEquals(9, result.candidates.size)
        assertEquals(emptyList(), result.problems)
        assertEquals(
            setOf("ibge-sidra-1737-2265", "ibge-sidra-1737-63", "ibge-sidra-1737-69"),
            result.candidates.map { it.seriesId }.toSet(),
        )
        val monthlyNov = result.candidates.single { it.seriesId == "ibge-sidra-1737-63" && it.period.start == LocalDate.parse("2026-11-01") }
        assertEquals("0.36", monthlyNov.value!!.toPlainString())
    }

    @Test
    fun `refuses tables that are not monthly, and anything that is not a table`() {
        listOf(recorded("sidra-6381.json"), recorded("sidra-bad.json"), "[]".toByteArray(), recorded("sidra-1737-recent.json").copyOf(900)).map { read(it) }
            .forEach { assertEquals(Triple(0, 0, 1), Triple(it.candidates.size, it.covers.size, it.problems.size)) }
    }

    @Test
    fun `refuses another unit or an unknown symbol`() {
        val text = recorded("sidra-1737-recent.json").decodeToString()
        val unit = read(text.replaceFirst("\"MN\": \"%\"", "\"MN\": \"Índice\"").toByteArray())
        assertEquals(listOf("ibge-sidra.unit" to LocalDate.parse("2026-09-01")), unit.problems.map { it.ruleId to it.periodStart })
        val symbol = read(text.replace("\"4.82\"", "\"-\"").toByteArray())
        assertEquals("ibge-sidra.value", symbol.problems.single().ruleId)
        assertEquals(2, symbol.candidates.size)
    }
}
