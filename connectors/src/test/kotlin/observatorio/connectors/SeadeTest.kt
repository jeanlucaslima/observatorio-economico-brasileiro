package observatorio.connectors

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.knowledge.Transformation
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private val AT: Instant = Instant.parse("2026-12-30T05:00:00Z")

/** The workbooks and packages as the repository served them on 2026-12-30. */
private fun file(name: String): ByteArray = checkNotNull(object {}.javaClass.getResource("/recorded/$name")) { name }.readBytes()

private fun service(dataset: String): SourceService = Portfolio().services.single { service -> service.datasets.any { it.dataset.id == dataset } }

private fun need(dataset: String, series: String) =
    SyncNeed(dataset, "$dataset-ckan", listOf(series), LocalDate.parse("2002-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))

/** The workbook with one of its XML parts changed. */
private fun edited(workbook: ByteArray, part: String, change: (String) -> String): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        val input = ZipInputStream(workbook.inputStream())
        generateSequence { input.nextEntry }.forEach { entry ->
            var bytes = input.readBytes()
            if (entry.name == part) {
                val before = bytes.decodeToString()
                bytes = change(before).also { assertTrue(it != before, "nothing changed") }.toByteArray()
            }
            zip.putNextEntry(ZipEntry(entry.name))
            zip.write(bytes)
        }
    }
    return out.toByteArray()
}

private fun SourceService.read(bytes: ByteArray, at: Instant = AT): Interpretation {
    val dataset = datasets.single().dataset.id
    return interpret(listOf(Artifact(Retrieval("r", dataset, "$dataset-ckan", at, "https://repositorio.seade.gov.br/dataset/x.xlsx", "h"), bytes)))
}

private fun Interpretation.value(series: String, start: String) =
    candidates.single { it.seriesId == series && it.period.start == LocalDate.parse(start) }.let { "${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

private fun Interpretation.count(series: String) = candidates.count { it.seriesId == series }

class SeadeMonthlyServiceTest : SourceServiceContract() {
    override val service = service("seade-gdp-monthly")
    override val need = need("seade-gdp-monthly", "seade-gdp-monthly-index")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) =
        file(if ("package_show" in request.uri.toString()) "seade-package-pib-mensal.json" else "seade-pib-mensal.xlsx")

    private val workbook = file("seade-pib-mensal.xlsx")

    @Test
    fun `asks the package, then the workbook it names`() {
        val urls = fetch(service.plan(need).single()).map { it.retrieval.requestUrl }
        assertEquals("https://repositorio.seade.gov.br/api/3/action/package_show?id=pib-mensal", urls.first())
        assertTrue(urls.last().endsWith("/download/09-2026_tabelas-relatorio_site.xlsx"))
        assertEquals(2, urls.size)
    }

    @Test
    fun `describes each measure as its own series of the state`() {
        val part = seade()
        assertEquals(52, part.series.size)
        val twelve = part.series.single { it.id == "seade-gdp-monthly-change-12-months" }
        assertEquals(Transformation.NONE to "seade-gdp-growth-12-months", twelve.transformation to twelve.indicatorId)
        assertEquals(listOf("35", "unadjusted"), twelve.dimensions.map { it.code })
        val sector = part.series.single { it.id == "seade-gdp-monthly-change-previous-industry" }
        assertEquals(listOf("35", "seasonally-adjusted", "industry"), sector.dimensions.map { it.code })
    }

    @Test
    fun `reads every table exactly as stored and says where`() {
        val result = service.read(workbook)
        assertEquals(emptyList(), result.problems)
        assertEquals("68.131267380538574 Mensal 01!G10", result.value("seade-gdp-monthly-index", "2002-01-01"))
        assertEquals("124.1637835707639 Mensal 01!G306", result.value("seade-gdp-monthly-index", "2026-09-01"))
        assertEquals("120.13132330266799 Mensal 02!G306", result.value("seade-gdp-monthly-index-adjusted", "2026-09-01"))
        assertEquals("-1.528708928771128 Mensal 03!G305", result.value("seade-gdp-monthly-change-previous", "2026-09-01"))
        assertEquals("-0.55585904926959095 Mensal 04!G294", result.value("seade-gdp-monthly-change-year", "2026-09-01"))
        assertEquals("1.2882760435313001 Mensal 05!G294", result.value("seade-gdp-monthly-change-year-to-date", "2026-09-01"))
        assertEquals("1.198229597584977 Mensal 06!G283", result.value("seade-gdp-monthly-change-12-months", "2026-09-01"))
        assertEquals("106.15771237932989 Mensal 01!C306", result.value("seade-gdp-monthly-index-agriculture", "2026-09-01"))
        assertEquals(
            listOf(297, 297, 296, 285, 285, 274),
            listOf("index", "index-adjusted", "change-previous", "change-year", "change-year-to-date", "change-12-months").map { result.count("seade-gdp-monthly-$it") },
        )
        assertEquals(24, result.covers.size)
    }

    @Test
    fun `leaves out a month that had not ended when the file was fetched`() {
        val result = service.read(workbook, Instant.parse("2026-09-30T12:00:00Z"))
        assertEquals(LocalDate.parse("2026-08-01"), result.candidates.maxOf { it.period.start })
    }

    @Test
    fun `an index that no longer averages 100 in 2010 is not read`() {
        // G106 is January 2010 in the first table, whose base is not written.
        val result = service.read(edited(workbook, "xl/worksheets/sheet2.xml") { it.replace(Regex("""(<c r="G106"[^>]*><v>)"""), "$11") })
        assertEquals(List(4) { "seade.layout" }, result.problems.map { it.ruleId })
        assertEquals(0, result.count("seade-gdp-monthly-index"))
        assertEquals(297, result.count("seade-gdp-monthly-index-adjusted"))
    }

    @Test
    fun `a table that lost its last line is left out whole`() {
        val result = service.read(edited(workbook, "xl/worksheets/sheet7.xml") { it.replace(Regex("""<row r="283".*?</row>"""), "") })
        assertEquals(setOf("seade-gdp-monthly-change-12-months"), result.problems.mapNotNull { it.seriesId }.map { it.removeSuffix("-agriculture").removeSuffix("-industry").removeSuffix("-services") }.toSet())
        assertEquals(20, result.covers.size)
    }

    @Test
    fun `a package without one workbook of the repository is a problem, and nothing else is asked`() {
        val json = file("seade-package-pib-mensal.json").decodeToString()
        listOf(
            "<html>", json.replace("\"XLSX\"", "\"CSV\""), json.replace("repositorio.seade.gov.br/dataset", "example.org/dataset"),
            json.replace("\"pib-mensal\"", "\"pib-anual\""),
        ).forEach { content ->
            val request = service.plan(need).single().requests.single()
            val artifact = Artifact(Retrieval("r", "seade-gdp-monthly", request.distributionId, AT, request.uri.toString(), "h"), content.toByteArray())
            assertEquals(emptyList(), service.followUps(artifact))
            assertEquals(listOf("seade.discovery"), service.interpret(listOf(artifact)).problems.map { it.ruleId })
        }
    }
}

class SeadeQuarterlyServiceTest : SourceServiceContract() {
    override val service = service("seade-gdp-quarterly")
    override val need = need("seade-gdp-quarterly", "seade-gdp-quarterly-index")
    override val retrievedAt = AT

    // The recorded workbook has one known fault, tested apart. Here the faulty values are blanked, so there is no problem.
    override fun answer(request: SourceRequest) = if ("package_show" in request.uri.toString()) {
        file("seade-package-pib-trimestral.json")
    } else {
        edited(file("seade-pib-trimestral.xlsx"), "xl/worksheets/sheet6.xml") { it.replace(Regex("""<c r="[C-O]103"[^>]*?(/>|>.*?</c>)"""), "") }
    }

    @Test
    fun `reads quarters, with services from its total column and GDP from the last`() {
        val result = service.read(file("seade-pib-trimestral.xlsx"))
        // The second quarter of 2026 of the year-to-date table repeats the change on the same quarter a year before.
        assertEquals(
            listOf("", "-agriculture", "-industry", "-services").map { "seade-gdp-quarterly-change-year-to-date$it" },
            result.problems.map { it.seriesId },
        )
        assertTrue(result.problems.all { it.ruleId == "seade.year-to-date" && it.severity == Severity.WARNING && it.periodStart == LocalDate.parse("2026-04-01") })
        assertEquals("1.4038768396061885 Tabela 5!O103", result.value("seade-gdp-quarterly-change-year-to-date", "2026-04-01"))
        assertEquals("121.84755042223442 Tabela 1!O107", result.value("seade-gdp-quarterly-index", "2026-04-01"))
        assertEquals("133.52242443619093 Tabela 1!I107", result.value("seade-gdp-quarterly-index-services", "2026-04-01"))
        assertEquals("92.209212384100226 Tabela 1!D107", result.value("seade-gdp-quarterly-index-industry", "2026-04-01"))
        assertEquals("1045222.5320996398 Tabela 7!O107", result.value("seade-gdp-quarterly-current-value", "2026-04-01"))
        assertEquals("122148.67115724777 Tabela 7!O10", result.value("seade-gdp-quarterly-current-value", "2002-01-01"))
        val last = result.candidates.first { it.period.start == LocalDate.parse("2026-04-01") }
        assertEquals(LocalDate.parse("2026-06-30"), last.period.end)
        assertEquals(
            listOf(98, 98, 97, 94, 94, 91, 98),
            listOf("index", "index-adjusted", "change-previous", "change-year", "change-year-to-date", "change-12-months", "current-value")
                .map { result.count("seade-gdp-quarterly-$it") },
        )
        assertEquals(28, result.covers.size)
    }
}
