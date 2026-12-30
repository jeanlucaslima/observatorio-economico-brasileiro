package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private fun service(distribution: String) = Portfolio().services.filterIsInstance<BcbPaymentsService>()
    .single { it.datasets.single().distributions.single().distribution.id == distribution }

private fun need(dataset: String, distribution: String, series: String) = SyncNeed(
    dataset, distribution, listOf(series), LocalDate.parse("2015-01-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED),
)

private fun row(periodField: String, period: String, entries: List<PaymentEntry>, value: (String) -> String) =
    (listOf("\"$periodField\":\"$period\"") + entries.map { "\"${it.field}\":${value(it.field)}" }).joinToString(",", "{", "}")

private fun table(vararg rows: String) = """{"@odata.context":"x","value":[${rows.joinToString(",")}]}""".toByteArray()

private fun month(period: String, value: (String) -> String = { "1.50" }) = row("AnoMes", period, MONTHLY_PAYMENTS, value)

private val AT = Instant.parse("2026-12-30T05:00:00Z")

private fun SourceService.read(vararg rows: String) =
    interpret(listOf(Artifact(Retrieval("r", "bcb-payments", "bcb-payments-monthly", AT, "https://olinda.bcb.gov.br/x", "h"), table(*rows))))

/** Synthetic rows in the shape the service answered with on 2026-12-30. */
class BcbPaymentsServiceTest : SourceServiceContract() {
    override val service: SourceService = service("bcb-payments-monthly")
    override val need = need("bcb-payments", "bcb-payments-monthly", "bcb-pix-transactions-count")
    override val retrievedAt: Instant = AT

    override fun answer(request: SourceRequest) = table(month("202611"), month("202011"), month("202010") { "0.00" })

    @Test
    fun `asks for each whole table once`() {
        assertEquals(
            "https://olinda.bcb.gov.br/olinda/servico/MPV_DadosAbertos/versao/v1/odata/" +
                "MeiosdePagamentosMensalDA(AnoMes=@AnoMes)?@AnoMes='200001'&\$format=json",
            service.plan(need).single().requests.single().uri.toString(),
        )
    }

    @Test
    fun `reads values exactly, from where each series starts, and says where`() {
        val result = service.read(month("202611") { "8017066.00" }, month("202010") { "0.00" })
        assertEquals(emptyList(), result.problems)
        val pix = result.candidates.single { it.seriesId == "bcb-pix-transactions-count" }
        assertEquals("8017066.00", pix.value!!.toPlainString())
        assertEquals("2026-11-01" to "2026-11-30", "${pix.period.start}" to "${pix.period.end}")
        assertEquals("/value/0/quantidadePix", pix.evidence.single().locator)
        // A zero after the start of a series is a value.
        assertEquals("0.00", result.candidates.single { it.seriesId == "bcb-payments-ted-count" && "${it.period.start}" == "2020-10-01" }.value!!.toPlainString())
        val cover = result.covers.single { it.seriesId == "bcb-pix-transactions-value" }
        assertEquals("2026-11-01" to "2026-11-01", "${cover.from}" to "${cover.to}")
    }

    @Test
    fun `leaves out a month that has not ended`() {
        val result = service.read(month("202612"), month("202611"))
        assertEquals(listOf("2026-11-01"), result.candidates.map { "${it.period.start}" }.distinct())
        assertEquals(listOf("2026-11-01"), result.covers.map { "${it.to}" }.distinct())
    }

    @Test
    fun `null or empty is no value, other text an error`() {
        val result = service.read(month("202611") { if (it == "valorTED") "\"1,5\"" else if (it == "valorPix") "null" else "\"\"" })
        assertEquals(listOf("bcb-payments.value" to "bcb-payments-ted-value"), result.problems.map { it.ruleId to it.seriesId })
        assertEquals(0, result.candidates.size)
    }

    @Test
    fun `a month given twice has no value and an odd period is an error`() {
        val twice = service.read(month("202611"), month("202611"))
        assertEquals(MONTHLY_PAYMENTS.map { it.id }, twice.problems.map { it.seriesId })
        assertEquals(0, twice.candidates.size)
        val odd = service.read(month("202613"))
        assertEquals(listOf("bcb-payments.period" to Severity.ERROR), odd.problems.map { it.ruleId to it.severity })
        assertEquals(0, odd.candidates.size + odd.covers.size)
    }

    @Test
    fun `trusts nothing in an answer of another shape`() {
        listOf(service.read(), service.read("""{"AnoMes":"202611","quantidadePix":1}""")).forEach {
            assertEquals(listOf("bcb-payments.layout"), it.problems.map { problem -> problem.ruleId })
            assertEquals(0, it.candidates.size + it.covers.size)
        }
    }
}

class BcbPaymentsQuarterlyTest : SourceServiceContract() {
    override val service: SourceService = service("bcb-payments-quarterly")
    override val need = need("bcb-payments", "bcb-payments-quarterly", "bcb-payments-credit-card-count")
    override val retrievedAt: Instant = AT

    override fun answer(request: SourceRequest) =
        table(row("datatrimestre", "2026-09-30", QUARTERLY_PAYMENTS) { "2.25" }, row("datatrimestre", "2016-06-30", QUARTERLY_PAYMENTS) { "0.00" })

    @Test
    fun `reads quarters by their last day, prepaid cards from mid 2016`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        val latest = result.candidates.first { it.seriesId == "bcb-payments-credit-card-count" }
        assertEquals("2026-07-01" to "2026-09-30", "${latest.period.start}" to "${latest.period.end}")
        assertEquals(1, result.candidates.count { it.seriesId == "bcb-payments-prepaid-card-count" })
        assertEquals(2, result.candidates.count { it.seriesId == "bcb-payments-debit-card-count" })
    }
}

class BcbPixUsersTest : SourceServiceContract() {
    override val service: SourceService = service("bcb-pix-users")
    override val need = need("bcb-pix", "bcb-pix-users", "bcb-pix-users")
    override val retrievedAt: Instant = AT

    override fun answer(request: SourceRequest) =
        table(row("DataGraficosPix", "2026-11-30", PIX_USERS) { "3" }, row("DataGraficosPix", "2020-11-30", PIX_USERS) { "1" })

    @Test
    fun `reads the stock at the end of each month`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(listOf("3", "1"), result.candidates.filter { it.seriesId == "bcb-pix-users" }.map { it.value!!.toPlainString() })
        assertEquals(6, result.candidates.size)
    }
}

class BcbIntrabankOperationsTest : SourceServiceContract() {
    override val service: SourceService = service("bcb-payments-intrabank")
    override val need = need("bcb-payments", "bcb-payments-intrabank", "bcb-payments-intrabank-boleto-count")
    override val retrievedAt: Instant = AT

    // Trimmed from the answer of 2026-12-30.
    override fun answer(request: SourceRequest) = table(
        """{"trimestre":20251,"operacao":"Arrecadações governamentais","qtdTransacoes":311602167,"valorTransacoes":1028303148970.12}""",
        """{"trimestre":20251,"operacao":"Arrecadações não governamentais","qtdTransacoes":390059364,"valorTransacoes":79978851512.92}""",
        """{"trimestre":20051,"operacao":null,"qtdTransacoes":47991338,"valorTransacoes":28696390358.34}""",
    )

    @Test
    fun `reads each operation from its own rows`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(emptyList(), result.problems)
        assertEquals(
            mapOf("bcb-payments-intrabank-government-collections-count" to "311602167", "bcb-payments-intrabank-other-collections-count" to "390059364"),
            result.candidates.associate { it.seriesId to it.value!!.toPlainString() },
        )
        assertEquals("2025-01-01" to "2025-03-31", result.candidates.first().period.let { "${it.start}" to "${it.end}" })
    }
}

class BcbPixMedTest : SourceServiceContract() {
    override val service: SourceService = service("bcb-pix-med")
    override val need = need("bcb-pix", "bcb-pix-med", "bcb-pix-med-contested-count")
    override val retrievedAt: Instant = AT

    /** Synthetic numbers in the shape of the answer. */
    override fun answer(request: SourceRequest) =
        table((listOf("\"AnoMes\":202610") + PIX_MED.map { "\"${it.field}\":12.50" }).joinToString(",", "{", "}"))

    @Test
    fun `reads months written as numbers`() {
        val result = service.interpret(fetch(service.plan(need).single()))
        assertEquals(emptyList(), result.problems)
        assertEquals(21, result.candidates.size)
        assertEquals("2026-10-01", "${result.candidates.first().period.start}")
    }
}
