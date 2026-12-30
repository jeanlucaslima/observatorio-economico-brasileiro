package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Severity
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val OLD = "(até outubro/2021)"
private const val NEW = "(a partir de março/2023)"
private val PBF_COLUMNS = listOf(
    "Número de famílias beneficiárias do Programa Bolsa Família",
    "Valor total repassado às famílias beneficiárias do Programa Bolsa Família",
    "Valor médio do benefício do Programa Bolsa Família",
).flatMap { listOf("$it $OLD", "$it $NEW") }

/** An answer of VIS DATA, with rows as it writes them and only the header texts of its columns. */
private fun answer(columns: List<String>, rows: List<String>) =
    """{"draw":null,"recordsTotal":0,"recordsFiltered":0,"recordsReferences":"","data":[${rows.joinToString(",")}],""" +
        """"colunas_ag":[${columns.joinToString(",") { """{"cabecalho":"$it"}""" }}]}"""

private val STATE = listOf("Código", "Unidade Territorial", "Referência")

// Rows excerpted from the answers of 2026-12-30.
private val STATE_ROWS = listOf(
    """[35,"SÃO PAULO","01\/2004",255351,"","17231850","","67.48",""]""",
    """[11,"RONDÔNIA","10\/2021",84545,"","4349980","","51.45",""]""",
    """[12,"ACRE","10\/2021",90888,"","16100477","","177.15",""]""",
    """[12,"ACRE","03\/2023","",131543,"","90780648","","707.53"]""",
    """[12,"ACRE","07\/2023","",128083,"","92882314.00","","742.27"]""",
    """[12,"ACRE","12\/2026","",127242,"","105415579","","830.15"]""",
)
private val COUNTRY_ROWS = listOf(
    """["10\/2021","14654783","","1282260713","","87.50",""]""",
    """["11\/2026","","19079093","","14887178591","","783.63"]""",
    """["12\/2026","","19029451","","14844169532","","782.99"]""",
)

class MdsBolsaFamiliaServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<MdsService>().first()
    override val need = need("2004-01-01", "2026-12-30", "mds-bf-families-uf12", "mds-bf-amount", "mds-bf-amount-2004-2021-uf35")
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")
    private var state = answer(STATE + PBF_COLUMNS, STATE_ROWS)
    private var country = answer(listOf("Referência") + PBF_COLUMNS, COUNTRY_ROWS)

    private fun need(from: String, to: String, vararg series: String) = SyncNeed(
        "mds-bolsa-familia", "mds-bolsa-familia-visdata", series.toList(), LocalDate.parse(from), LocalDate.parse(to), setOf(NeedReason.REQUESTED),
    )

    override fun answer(request: SourceRequest) = (if (request.uri.toString().endsWith("&ag=e")) state else country).toByteArray()

    private fun read(level: String, at: Instant = retrievedAt) =
        service.interpret(fetch(service.plan(need).single { it.requests.single().uri.toString().endsWith("&ag=$level") }, at))

    private fun values(level: String) = read(level).candidates.associate {
        "${it.seriesId} ${it.period.start}" to (it.value!!.toPlainString() to it.evidence.single().locator)
    }

    @Test
    fun `reads each law in its own series, exactly as served`() {
        val values = values("e")
        assertEquals("255351" to "/data/0/3", values["mds-bf-families-2004-2021-uf35 2004-01-01"])
        assertEquals("51.45" to "/data/1/7", values["mds-bf-average-benefit-2004-2021-uf11 2021-10-01"])
        assertEquals("90780648" to "/data/3/6", values["mds-bf-amount-uf12 2023-03-01"])
        assertEquals("92882314.00" to "/data/4/6", values["mds-bf-amount-uf12 2023-07-01"])
        assertEquals(null, values["mds-bf-families-uf12 2021-10-01"])
        assertEquals(null, values["mds-bf-families-2004-2021-uf12 2023-03-01"])
        // December had not ended when retrieved.
        assertEquals(emptyList(), values.keys.filter { "2026-12" in it })
        assertEquals("19079093" to "/data/1/2", values("p")["mds-bf-families 2026-11-01"])
        assertEquals("87.50" to "/data/0/5", values("p")["mds-bf-average-benefit-2004-2021 2021-10-01"])
        val covered = read("p").covers.single { it.seriesId == "mds-bf-families" }
        assertEquals(LocalDate.parse("2026-11-01") to LocalDate.parse("2026-11-01"), covered.from to covered.to)
    }

    @Test
    fun `reads a month once it has ended`() {
        assertEquals(1, read("p", Instant.parse("2027-01-01T12:00:00Z")).candidates.count { it.seriesId == "mds-bf-families" && it.period.start.year == 2026 && it.period.start.monthValue == 12 })
    }

    @Test
    fun `refuses other columns, unknown states, repeated rows and anything else`() {
        listOf(
            answer(STATE + PBF_COLUMNS.reversed(), STATE_ROWS), answer(STATE + PBF_COLUMNS, listOf(STATE_ROWS[1].replace("11,", "99,"))),
            answer(STATE + PBF_COLUMNS, listOf(STATE_ROWS[1], STATE_ROWS[1])), answer(STATE + PBF_COLUMNS, listOf("[12]")),
            answer(STATE + PBF_COLUMNS, emptyList()), "<html>", "",
        ).forEach {
            state = it
            val result = read("e")
            assertEquals(Triple(0, 0, Severity.ERROR), Triple(result.candidates.size, result.covers.size, result.problems.single().severity), it)
        }
    }

    @Test
    fun `reports a value that is not a number or belongs to the other law`() {
        state = answer(STATE + PBF_COLUMNS, listOf(STATE_ROWS[1].replace("84545", "\"-\""), STATE_ROWS[2].replace("10\\/2021", "11\\/2021")))
        val result = read("e")
        assertEquals(listOf("mds.value", "mds.period", "mds.period", "mds.period"), result.problems.map { it.ruleId })
        assertEquals(2, result.candidates.size)
    }

    @Test
    fun `asks once for the states and once for the country`() {
        val portfolio = Portfolio()
        val mds = portfolio.series.filter { it.id.startsWith("mds-") }.map { it.id }
        assertEquals(18 * 28, mds.size)
        val requests = portfolio.services.filterIsInstance<MdsService>().flatMap { service ->
            val dataset = service.datasets.single()
            dataset.series.groupBy { it.coverage.from }.flatMap { (from, described) ->
                service.plan(SyncNeed(dataset.dataset.id, described.first().distributionId, described.map { it.seriesId }, from, LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED)))
            }.flatMap { it.requests }
        }
        assertEquals(10 to 8, requests.size to requests.distinct().size)
    }
}

class MdsCadastroServiceTest : SourceServiceContract() {
    override val service: SourceService = Portfolio().services.filterIsInstance<MdsService>().last()
    override val need = SyncNeed(
        "mds-cadunico", "mds-cadunico-visdata", listOf("mds-cad-families"), LocalDate.parse("2012-08-01"), LocalDate.parse("2026-12-30"),
        setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-30T05:00:00Z")

    override fun answer(request: SourceRequest) = answer(
        listOf("Referência", "Número total de famílias cadastradas no Cadastro Único", "Número total de pessoas cadastradas no Cadastro Único"),
        listOf("""["08\/2012","24201831","79618943"]""", """["03\/2025","40820923","93716836"]"""),
    ).toByteArray()

    @Test
    fun `reads the registered families of the country`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(listOf("24201831", "79618943", "40820923", "93716836"), result.candidates.map { it.value!!.toPlainString() })
        assertEquals(setOf("mds-cad-families", "mds-cad-people"), result.candidates.map { it.seriesId }.toSet())
    }
}
