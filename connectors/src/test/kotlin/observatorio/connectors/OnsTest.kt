package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.knowledge.ValueKind
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val LOAD_HEADER = "id_subsistema;nom_subsistema;din_instante;val_cargaenergiamwmed"
private const val LOAD_ADDRESS = "https://ons-aws-prod-opendata.s3.amazonaws.com/dataset/carga_energia_di/CARGA_ENERGIA_"
private val AT: Instant = Instant.parse("2026-12-30T04:00:00Z")

private fun service(dataset: String): SourceService = Portfolio().services.single { service -> service.datasets.any { it.dataset.id == dataset } }

private fun file(vararg lines: String) = lines.joinToString("") { "$it\n" }

private fun need(dataset: String, series: String, from: String, to: String) =
    SyncNeed(dataset, "$dataset-files", listOf(series), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED))

/** Interprets [content] as the answer to the only request for that window. */
private fun SourceService.read(content: String, from: String, to: String): Interpretation {
    val dataset = datasets.single().dataset.id
    val request = plan(need(dataset, datasets.single().series.first().seriesId, from, to)).single().requests.single()
    return interpret(listOf(Artifact(Retrieval("r", dataset, request.distributionId, AT, request.uri.toString(), "h"), content.toByteArray())))
}

private fun Interpretation.values() = candidates.map { "${it.seriesId} ${it.period.start} ${it.value!!.toPlainString()} ${it.evidence.single().locator}" }

private fun Interpretation.rules() = problems.map { Triple(it.ruleId, it.seriesId, it.periodStart?.toString()) }

/** Lines with full precision are copied from the real files. The others are made up. */
class OnsLoadServiceTest : SourceServiceContract() {
    override val service = service("ons-daily-load")
    override val need = need("ons-daily-load", "ons-load-n", "2012-12-31", "2013-01-02")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = when {
        "2012.csv" in request.uri.toString() -> file(LOAD_HEADER, "N;Norte;2012-12-31;3717.34833333")
        else -> file(LOAD_HEADER, "N;Norte;2013-01-01 00:00:00;3564.39750000")
    }.toByteArray()

    private fun read(vararg lines: String, from: String = "2026-01-01", to: String = "2026-12-30") = service.read(file(LOAD_HEADER, *lines), from, to)

    private fun missing(from: String, to: String): Interpretation {
        val request = service.plan(need("ons-daily-load", "ons-load-n", from, to)).single().requests.single()
        val answer = "<Error><Code>NoSuchKey</Code><Message>The specified key does not exist.</Message></Error>"
        return service.interpret(listOf(Artifact(Retrieval("r", "ons-daily-load", request.distributionId, AT, request.uri.toString(), "h", httpStatus = 404), answer.toByteArray())))
    }

    @Test
    fun `a year whose file does not exist yet is nothing to read in January, and a fault later`() {
        assertEquals(Interpretation(emptyList(), emptyList()), missing("2027-01-01", "2027-01-20"))
        assertEquals(listOf("ons.not-found"), missing("2027-01-01", "2027-03-01").problems.map { it.ruleId })
        assertEquals(listOf("ons.not-found"), missing("2020-01-01", "2020-12-31").problems.map { it.ruleId })
    }

    @Test
    fun `asks for one file per year, for every subsystem`() {
        val groups = service.plan(need("ons-daily-load", "ons-load-n", "2024-11-15", "2026-12-30"))
        assertEquals(listOf("2024-11-15..2024-12-31", "2025-01-01..2025-12-31", "2026-01-01..2026-12-30"), groups.map { "${it.from}..${it.to}" })
        assertEquals("${LOAD_ADDRESS}2024.csv#from=2024-11-15&to=2024-12-31", groups.first().requests.single().uri.toString())
        assertTrue(groups.all { it.seriesIds == listOf("ons-load-n", "ons-load-ne", "ons-load-se", "ons-load-s") })
        assertEquals(27, service.plan(need("ons-daily-load", "ons-load-n", "2000-01-01", "2026-12-30")).size)
    }

    @Test
    fun `uses the subsystems the EPE's series already have, and no geography`() {
        val part = ons()
        assertEquals(48, part.series.size)
        val known = EPE_PLACES.flatMap { it.dimensions }.toSet()
        part.series.forEach { assertTrue(it.dimensions.single() in known, it.id) }
        assertEquals("MWmed", part.series.single { it.id == "ons-load-se" }.unit.symbol)
    }

    @Test
    fun `reads each day exactly as stored, says where, and claims nothing after the last day`() {
        val result = read(
            "N;Norte;2026-12-27;8916.734916666663", "SE;Sudeste/Centro-Oeste;2026-12-27;50300.463500000005",
            "N;Norte;2026-12-28;9482.357041666666", "NE;Nordeste;2026-12-28;16433.79504166666", "S;Sul;2026-12-28;15114.065541666669",
            "SE;Sudeste/Centro-Oeste;2026-12-28;53839.14950000001",
            from = "2026-12-27",
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "ons-load-n 2026-12-27 8916.734916666663 line=2&column=val_cargaenergiamwmed",
                "ons-load-se 2026-12-27 50300.463500000005 line=3&column=val_cargaenergiamwmed",
                "ons-load-n 2026-12-28 9482.357041666666 line=4&column=val_cargaenergiamwmed",
                "ons-load-ne 2026-12-28 16433.79504166666 line=5&column=val_cargaenergiamwmed",
                "ons-load-s 2026-12-28 15114.065541666669 line=6&column=val_cargaenergiamwmed",
                "ons-load-se 2026-12-28 53839.14950000001 line=7&column=val_cargaenergiamwmed",
            ),
            result.values(),
        )
        assertTrue(result.candidates.all { it.period.start == it.period.end })
        assertEquals("2026-12-27..2026-12-28", result.covers.single { it.seriesId == "ons-load-se" }.let { "${it.from}..${it.to}" })
        assertEquals(4, result.covers.size)
    }

    @Test
    fun `reads the dates of 2013, and an empty line beside a value does not hide it`() {
        val result = read(
            "S;Sul;2013-02-02 00:00:00;10941.04154167", "S;Sul;2013-02-02 00:00:01;", "S;Sul;2013-12-01 00:00:00;",
            from = "2013-01-01", to = "2013-12-31",
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("ons-load-s 2013-02-02 10941.04154167 line=2&column=val_cargaenergiamwmed"), result.values())
        assertEquals(LocalDate.parse("2013-12-01"), result.covers.single().to)
    }

    @Test
    fun `days outside the window are left out, days of another year are an error`() {
        val lines = arrayOf("N;Norte;2026-03-01;1.5", "X;?;2026-03-01;?", "N;Norte;2026-03-02;2.5", "N;Norte;2026-03-03;3.5")
        val result = read(*lines, from = "2026-03-02", to = "2026-03-02")
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("2.5"), result.candidates.map { "${it.value}" })
        assertEquals("2026-03-02..2026-03-02", result.covers.single().let { "${it.from}..${it.to}" })

        val unpublished = read(*lines, from = "2026-12-29")
        assertEquals(Interpretation(emptyList(), emptyList()), unpublished)

        assertEquals(listOf(Triple("ons.year", null, "2025-03-01")), read("N;Norte;2025-03-01;1.5").rules())
    }

    @Test
    fun `a day stated twice has no value`() {
        val result = read("N;Norte;2026-01-01;1.5", "N;Norte;2026-01-01;1.5", "S;Sul;2026-01-01;2.5")
        assertEquals(listOf(Triple("ons.duplicate", "ons-load-n", "2026-01-01")), result.rules())
        assertEquals(listOf("ons-load-s"), result.candidates.map { it.seriesId })
    }

    @Test
    fun `a line that cannot be read is an error, and the others are read`() {
        listOf(
            "SIN;Brasil;2026-01-01;1.5" to Triple("ons.subsystem", null, "2026-01-01"),
            "n;Norte;2026-01-01;1.5" to Triple("ons.subsystem", null, "2026-01-01"),
            "N;Norte;01/01/2026;1.5" to Triple("ons.date", null, null),
            "N;Norte;2026-02-30;1.5" to Triple("ons.date", null, null),
            "N;Norte;2026-01-01 12:00:00;1.5" to Triple("ons.date", null, null),
            "N;Norte;2026-01-01" to Triple("ons.columns", null, "2026-01-01"),
            "N;Norte;2026-01-01;1.5;" to Triple("ons.columns", null, "2026-01-01"),
            "N;Norte;2026-01-01;1234,5" to Triple("ons.value", "ons-load-n", "2026-01-01"),
            "N;Norte;2026-01-01;1.5e3" to Triple("ons.value", "ons-load-n", "2026-01-01"),
            "N;Norte;2026-01-01;0.0" to Triple("ons.value", "ons-load-n", "2026-01-01"),
        ).forEach { (line, expected) ->
            val result = read(line, "S;Sul;2026-01-01;2.5")
            assertEquals(listOf(expected), result.rules(), line)
            assertEquals(Severity.ERROR, result.problems.single().severity)
            assertTrue(result.problems.single().evidence.single().locator!!.startsWith("line=2"))
            assertEquals(listOf("ons-load-s"), result.candidates.map { it.seriesId }, line)
        }
    }

    @Test
    fun `refuses other columns and a file cut short`() {
        val line = "N;Norte;2026-01-01;1.5"
        listOf(
            file("id_subsistema;nom_subsistema;din_instante;val_cargaenergiamwh", line),
            file(LOAD_HEADER.replace(';', ','), line),
            file("$LOAD_HEADER;extra", line),
            file(LOAD_HEADER, line).removeSuffix("\n"),
            file(LOAD_HEADER),
            "<html>\n",
            "",
        ).forEach { content ->
            val result = service.read(content, "2026-01-01", "2026-12-30")
            assertEquals(listOf(Triple<String, String?, String?>("ons.layout", null, null)), result.rules())
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }
}

/** Lines with full precision are copied from the real files. The others are made up. */
class OnsStoredEnergyServiceTest : SourceServiceContract() {
    private val header = "id_subsistema;nom_subsistema;ear_data;ear_max_subsistema;ear_verif_subsistema_mwmes;ear_verif_subsistema_percentual"
    override val service = service("ons-daily-stored-energy")
    override val need = need("ons-daily-stored-energy", "ons-ear-percent-n", "2026-01-01", "2026-12-30")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = file(header, "NE;NORDESTE;2026-12-28;51616.053;29828.045;57.7883", "S ;SUL;2026-12-28;19907.678;17235.748;86.5784").toByteArray()

    @Test
    fun `reads three measures of a padded subsystem`() {
        val group = service.plan(need).single()
        assertEquals("https://ons-aws-prod-opendata.s3.amazonaws.com/dataset/ear_subsistema_di/EAR_DIARIO_SUBSISTEMA_2026.csv#from=2026-01-01&to=2026-12-30", group.requests.single().uri.toString())
        assertEquals(12, group.seriesIds.size)
        val result = service.interpret(fetch(group))
        assertEquals(
            listOf(
                "ons-ear-percent-s 2026-12-28 86.5784 line=3&column=ear_verif_subsistema_percentual",
                "ons-ear-mwmonth-s 2026-12-28 17235.748 line=3&column=ear_verif_subsistema_mwmes",
                "ons-ear-capacity-s 2026-12-28 19907.678 line=3&column=ear_max_subsistema",
            ),
            result.values().filter { "-s " in it },
        )
        assertEquals(6, result.covers.size)
    }

    @Test
    fun `an empty or unreadable cell leaves the others of its line`() {
        val result = service.read(file(header, "N ;NORTE;2026-12-28;15596.595;;?"), "2026-01-01", "2026-12-30")
        assertEquals(listOf("ons-ear-capacity-n"), result.candidates.map { it.seriesId })
        assertEquals(listOf(Triple("ons.value", "ons-ear-percent-n", "2026-12-28")), result.rules())
    }
}

private const val INFLOW_HEADER = "id_subsistema;nom_subsistema;ena_data;ena_bruta_regiao_mwmed;ena_bruta_regiao_percentualmlt;" +
    "ena_armazenavel_regiao_mwmed;ena_armazenavel_regiao_percentualmlt"
private const val COST_HEADER = "id_subsistema;nom_subsistema;din_instante;val_cmomediasemanal;val_cmoleve;val_cmomedia;val_cmopesada"
private const val COST_ADDRESS = "https://ons-aws-prod-opendata.s3.amazonaws.com/dataset/cmo_se/CMO_SEMANAL_"

/** Lines with full precision are copied from the real files. The others are made up. */
class OnsInflowEnergyServiceTest : SourceServiceContract() {
    override val service = service("ons-daily-inflow-energy")
    override val need = need("ons-daily-inflow-energy", "ons-ena-gross-mwaverage-n", "2026-12-28", "2026-12-30")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) =
        file(INFLOW_HEADER, "SE;SUDESTE;2026-12-28;52714.276;110.8533;31619.969000000005;66.4939").toByteArray()

    @Test
    fun `reads four measures of a day`() {
        val group = service.plan(need).single()
        assertEquals(
            "https://ons-aws-prod-opendata.s3.amazonaws.com/dataset/ena_subsistema_di/ENA_DIARIO_SUBSISTEMA_2026.csv#from=2026-12-28&to=2026-12-30",
            group.requests.single().uri.toString(),
        )
        val result = service.interpret(fetch(group))
        assertEquals(
            listOf(
                "ons-ena-gross-mwaverage-se 2026-12-28 52714.276 line=2&column=ena_bruta_regiao_mwmed",
                "ons-ena-gross-percent-se 2026-12-28 110.8533 line=2&column=ena_bruta_regiao_percentualmlt",
                "ons-ena-storable-mwaverage-se 2026-12-28 31619.969000000005 line=2&column=ena_armazenavel_regiao_mwmed",
                "ons-ena-storable-percent-se 2026-12-28 66.4939 line=2&column=ena_armazenavel_regiao_percentualmlt",
            ),
            result.values(),
        )
    }

    @Test
    fun `the day of the retrieval is not over, and is left out`() {
        val result = service.read(file(INFLOW_HEADER, "N ;NORTE;2026-12-30;1.5;1.5;1.5;1.5"), "2026-12-01", "2026-12-30")
        assertEquals(Interpretation(emptyList(), emptyList()), result)
    }

    @Test
    fun `follows the dictionary on which columns can be negative`() {
        val result = service.read(file(INFLOW_HEADER, "N ;NORTE;2026-12-28;-1.5;-2.5;-3.5;0.0"), "2026-12-01", "2026-12-30")
        assertEquals(listOf("ons-ena-gross-percent-n", "ons-ena-storable-mwaverage-n"), result.candidates.map { it.seriesId })
        assertEquals(listOf("ons-ena-gross-mwaverage-n", "ons-ena-storable-percent-n"), result.problems.map { it.seriesId })
    }
}

/** Lines are copied from the real files, except where a test says what it makes up. */
class OnsMarginalCostServiceTest : SourceServiceContract() {
    override val service = service("ons-weekly-marginal-cost")
    override val need = need("ons-weekly-marginal-cost", "ons-cmo-weekly-se", "2021-08-14", "2021-08-20")
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) =
        file(COST_HEADER, "SE;SUDESTE;2021-08-20;3044.45000000;2995.74000000;3069.18000000;3091.73000000").toByteArray()

    @Test
    fun `a week runs from the Saturday to the Friday the file states, with its average and each load level`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(
            listOf(
                "ons-cmo-weekly-se 2021-08-14 3044.45000000 line=2&column=val_cmomediasemanal",
                "ons-cmo-light-se 2021-08-14 2995.74000000 line=2&column=val_cmoleve",
                "ons-cmo-medium-se 2021-08-14 3069.18000000 line=2&column=val_cmomedia",
                "ons-cmo-heavy-se 2021-08-14 3091.73000000 line=2&column=val_cmopesada",
            ),
            result.values(),
        )
        assertTrue(result.candidates.all { "${it.period.end}" == "2021-08-20" && it.kind == ValueKind.ESTIMATED })
        val series = ons()
        assertTrue(series.series.filter { "-cmo-" in it.id }.all { it.id in series.seriesOnRequest })
    }

    @Test
    fun `asks for the file of the year in which each week ends`() {
        val groups = service.plan(need("ons-weekly-marginal-cost", "ons-cmo-weekly-n", "2005-01-01", "2026-12-30"))
        assertEquals(23, groups.size)
        assertEquals("${COST_ADDRESS}2005.csv#from=2005-01-01&to=2005-12-25", groups.first().requests.single().uri.toString())
        assertEquals("${COST_ADDRESS}2006.csv#from=2005-12-26&to=2006-12-25", groups[1].requests.single().uri.toString())
        assertEquals("${COST_ADDRESS}2027.csv#from=2026-12-26&to=2026-12-30", groups.last().requests.single().uri.toString())
    }

    @Test
    fun `the last week of December is in no file yet, and that is not a fault`() {
        val request = service.plan(need("ons-weekly-marginal-cost", "ons-cmo-weekly-n", "2026-12-26", "2026-12-30")).single().requests.single()
        val retrieval = Retrieval("r", "ons-weekly-marginal-cost", request.distributionId, AT, request.uri.toString(), "h", httpStatus = 404)
        assertEquals(Interpretation(emptyList(), emptyList()), service.interpret(listOf(Artifact(retrieval, "<Code>NoSuchKey</Code>".toByteArray()))))
    }

    @Test
    fun `a zero is a value, however it is written`() {
        val result = service.read(
            file(COST_HEADER, "SE;SUDESTE;2005-01-07;0E-8;0E-8;0E-8;0E-8", "NE;NORDESTE;2005-01-07;0.94000000;0.94000000;0.94000000;0.94000000"),
            "2005-01-01", "2005-01-07",
        )
        assertEquals(emptyList(), result.problems)
        assertEquals(listOf("0.00000000", "0.94000000"), result.candidates.filter { "-weekly-" in it.seriesId }.map { it.value!!.toPlainString() })
        assertEquals(8, result.candidates.size)
        assertEquals("2005-01-01..2005-01-01", result.covers.first().let { "${it.from}..${it.to}" })
    }

    @Test
    fun `a week that has not ended is left out, and a date that is not a Friday is refused`() {
        // Made up: a line dated the coming Friday.
        assertEquals(Interpretation(emptyList(), emptyList()), service.read(file(COST_HEADER, "N;NORTE;2027-01-01;1.5;1.5;1.5;1.5"), "2026-12-26", "2026-12-30"))
        val result = service.read(file(COST_HEADER, "N;NORTE;2026-12-24;1.5;1.5;1.5;1.5"), "2026-12-01", "2026-12-25")
        assertEquals(listOf(Triple<String, String?, String?>("ons.date", null, "2026-12-24")), result.rules())
    }
}
