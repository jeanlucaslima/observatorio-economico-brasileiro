package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import observatorio.knowledge.Retrieval
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val PAGE = "https://www.gov.br/anac/pt-br/assuntos/dados-e-estatisticas/dados-estatisticos"
private const val ADDRESS = "$PAGE/2025.csv/@@download/file"
private val AT: Instant = Instant.parse("2026-12-30T04:00:00Z")

/** Lines 188, 276 and 14783, then 4 and 5, of the file of 2025 as downloaded on 2026-12-30. */
private val JANUARY_ABAETE = "ABJ;ATA - AEROTÁXI ABAETÉ LTDA.;BRASILEIRA;2025;1;SBSV;SALVADOR;BA;NORDESTE;BRASIL;AMÉRICA DO SUL;SDLO;CAIRU;BA;NORDESTE;BRASIL;AMÉRICA DO SUL;DOMÉSTICA;REGULAR;35;0;0;0;0;4455;3465;520;257;580;495;5;0;0;0;45;5275;2,334;0"
private val JANUARY_AIR_CANADA = "ACA;AIR CANADA;ESTRANGEIRA;2025;1;CYYZ;TORONTO;;;CANADÁ;AMÉRICA DO NORTE;SAEZ;EZEIZA, BUENOS AIRES PROVINCE;;;ARGENTINA;AMÉRICA DO SUL;INTERNACIONAL;REGULAR;2106;0;139532;0;0;;;;;;;;;;;;;;0"
private val JANUARY_GOL = "GLO;GOL LINHAS AÉREAS S.A. (EX- VRG LINHAS AÉREAS S.A.);BRASILEIRA;2025;1;SBBR;BRASÍLIA;DF;CENTRO-OESTE;BRASIL;AMÉRICA DO SUL;SBCZ;CRUZEIRO DO SUL;AC;NORTE;BRASIL;AMÉRICA DO SUL;DOMÉSTICA;REGULAR;895;32;2445;79;0;;;;;;;;;;;;;;0"
private val APRIL_SARPA_1 = "1ED;SERVICIOS AÉREOS PANAMERICANOS LTDA. SARPA S.A.S;ESTRANGEIRA;2025;4;SKBO;BOGOTÁ;;;COLÔMBIA;AMÉRICA DO SUL;SBEG;MANAUS;AM;NORTE;BRASIL;AMÉRICA DO SUL;INTERNACIONAL;NÃO REGULAR;22;0;0;0;0;89350;39314;8935;3538;0;1787;1;0;0;0;50;5000;2,65;0"
private val APRIL_SARPA_2 = "1ED;SERVICIOS AÉREOS PANAMERICANOS LTDA. SARPA S.A.S;ESTRANGEIRA;2025;4;SYCJ;GEORGETOWN;;;GUIANA;AMÉRICA DO SUL;SBEG;MANAUS;AM;NORTE;BRASIL;AMÉRICA DO SUL;INTERNACIONAL;NÃO REGULAR;58;0;0;0;0;107900;62582;10790;5632;0;2158;2;0;0;0;100;10000;4,783;0"

private val HEADER = ANAC_HEADER.joinToString(";")

private fun file(vararg lines: String, header: String = HEADER) =
    (listOf(header) + lines).joinToString("") { "$it\r\n" }.toByteArray(Charsets.ISO_8859_1)

/** The line with other cells in some columns. A changed line is made up. */
private fun String.with(vararg changes: Pair<String, String>) =
    split(";").toMutableList().also { cells -> changes.forEach { (column, value) -> cells[ANAC_HEADER.indexOf(column)] = value } }.joinToString(";")

class AnacStatisticsServiceTest : SourceServiceContract() {
    override val service = Portfolio().services.single { service -> service.datasets.any { it.dataset.id == "anac-air-transport-statistics" } }
    override val need = SyncNeed(
        "anac-air-transport-statistics", "anac-resumo-anual-csv", listOf("anac-passengers-paid-domestic"),
        LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt = AT

    override fun answer(request: SourceRequest) = file(JANUARY_ABAETE, JANUARY_AIR_CANADA, JANUARY_GOL)

    private fun interpret(bytes: ByteArray, at: Instant = AT, address: String = ADDRESS) = service.interpret(
        listOf(Artifact(Retrieval("r", "anac-air-transport-statistics", "anac-resumo-anual-csv", at, address, "h"), bytes)),
    )

    private fun read(vararg lines: String) = interpret(file(*lines))

    private fun Interpretation.values() = candidates.map { "${it.seriesId.removePrefix("anac-")} ${it.period.start} ${it.value!!.toPlainString()}" }

    @Test
    fun `asks for one file for each year, where the page linked it`() {
        val groups = service.plan(need.copy(from = LocalDate.parse("2000-01-01"), to = LocalDate.parse("2026-12-30")))
        assertEquals(27, groups.size)
        val addresses = groups.map { it.requests.single().uri.toString() }
        assertEquals("$PAGE/arquivos/base-de-dados-divididas-por-ano/resumo_anual_2000.csv/@@download/file", addresses[0])
        assertEquals("$PAGE/resumo_anual_2012.csv/@@download/file", addresses[12])
        assertEquals("$PAGE/arquivos/base-de-dados-divididas-por-ano/resumo_anual_2018.csv/@@download/file", addresses[18])
        assertEquals("$PAGE/resumo_anual_2022.csv/@@download/file", addresses[22])
        assertEquals("$PAGE/2023.csv/@@download/file", addresses[23])
        assertEquals("$PAGE/2026.csv/@@download/file", addresses[26])
        assertEquals("2026-01-01..2026-12-30", groups.last().let { "${it.from}..${it.to}" })
    }

    @Test
    fun `describes five measures of two markets, on request`() {
        val part = anac()
        assertTrue(part.onRequest)
        assertEquals(10, part.series.size)
        assertEquals(5, part.indicators.size)
        val series = part.series.single { it.id == "anac-cargo-paid-international" }
        assertEquals("kg", series.unit.symbol)
        assertEquals("CARGA PAGA (KG)/INTERNACIONAL", series.externalCode)
        assertEquals(listOf("BR", "international"), series.dimensions.map { it.code })
    }

    @Test
    fun `sums the stated cells of a month and market, and cites the lines`() {
        val result = read(JANUARY_ABAETE, JANUARY_AIR_CANADA, JANUARY_GOL, APRIL_SARPA_1, APRIL_SARPA_2)
        assertEquals(emptyList(), result.problems)
        assertEquals(
            listOf(
                "passengers-paid-domestic 2025-01-01 930",
                "passengers-paid-international 2025-01-01 2106",
                "passengers-paid-international 2025-04-01 80",
                "rpk-domestic 2025-01-01 3465",
                "rpk-international 2025-04-01 101896",
                "ask-domestic 2025-01-01 4455",
                "ask-international 2025-04-01 197250",
                "cargo-paid-domestic 2025-01-01 2445",
                "cargo-paid-international 2025-01-01 139532",
                "cargo-paid-international 2025-04-01 0",
                "departures-domestic 2025-01-01 5",
                "departures-international 2025-04-01 3",
            ),
            result.values(),
        )
        assertEquals(
            "ANO=2025&MÊS=1&NATUREZA=DOMÉSTICA&column=PASSAGEIROS PAGOS&rows=2&lines=2-4",
            result.candidates.first().evidence.single().locator,
        )
        assertEquals(10, result.covers.size)
        assertTrue(result.covers.all { "${it.from}..${it.to}" == "2025-01-01..2025-04-01" })
    }

    @Test
    fun `leaves out a month that had not ended`() {
        val result = interpret(file(JANUARY_GOL, APRIL_SARPA_1), Instant.parse("2025-04-30T12:00:00Z"))
        assertEquals(setOf(LocalDate.parse("2025-01-01")), result.candidates.mapTo(mutableSetOf()) { it.period.start })
        assertTrue(result.covers.all { it.to == LocalDate.parse("2025-01-01") })
    }

    @Test
    fun `a cell that cannot be read spoils only its own sum`() {
        listOf("-1", "1,5", "1.000", "n/d", " 1").forEach { bad ->
            val result = read(JANUARY_GOL.with("PASSAGEIROS PAGOS" to bad), JANUARY_ABAETE)
            assertEquals(listOf("anac.value" to "anac-passengers-paid-domestic"), result.problems.map { it.ruleId to it.seriesId }, bad)
            assertTrue(result.values().none { it.startsWith("passengers-paid") })
            assertTrue("cargo-paid-domestic 2025-01-01 2445" in result.values())
        }
    }

    @Test
    fun `a line that cannot be placed spoils the file`() {
        listOf(
            JANUARY_GOL.with("ANO" to "2024"), JANUARY_GOL.with("MÊS" to "13"), JANUARY_GOL.with("MÊS" to ""),
            JANUARY_GOL.with("NATUREZA" to ""), "$JANUARY_GOL;1", JANUARY_GOL.substringBeforeLast(";"),
        ).forEach { line ->
            val result = read(JANUARY_ABAETE, line)
            assertEquals(listOf("anac.row"), result.problems.map { it.ruleId }, line)
            assertEquals("line=3", result.problems.single().evidence.single().locator)
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }

    @Test
    fun `refuses other columns, another encoding and a file cut short`() {
        val whole = file(JANUARY_GOL)
        listOf(
            file(JANUARY_GOL, header = HEADER.replace("ASK", "ASK (mil)")),
            whole.toString(Charsets.ISO_8859_1).toByteArray(),
            whole.copyOf(whole.size - 2),
            file(),
            "<html>".toByteArray(),
            ByteArray(0),
        ).forEach { bytes ->
            val result = interpret(bytes)
            assertEquals(listOf("anac.layout"), result.problems.map { it.ruleId })
            assertTrue(result.candidates.isEmpty() && result.covers.isEmpty())
        }
    }
}
