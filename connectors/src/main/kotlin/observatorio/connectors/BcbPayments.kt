package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.source.AfterPeriodEnds
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/*
 * The Banco Central's statistics of payment instruments and of Pix, from two of its Olinda services, national totals
 * only. The meaning and unit of each field are those of the services' own documentation:
 * https://olinda.bcb.gov.br/olinda/servico/MPV_DadosAbertos/versao/v1/documentacao
 * https://olinda.bcb.gov.br/olinda/servico/Pix_DadosAbertos/versao/v1/documentacao
 */

private val PAYMENTS = Dataset(
    "bcb-payments", "MPV_DadosAbertos", "Estatísticas de Meios de Pagamentos", BCB.id,
    "https://dadosabertos.bcb.gov.br/dataset/estatisticas-meios-pagamentos", "ODbL",
)

private val PIX = Dataset(
    "bcb-pix", "Pix_DadosAbertos", "Estatísticas do Pix", BCB.id, "https://dadosabertos.bcb.gov.br/dataset/pix", "ODbL",
)

private val THOUSANDS = MeasurementUnit("thousand-count", "Thousands", "thousand")
private val COUNT = MeasurementUnit("count", "Count", "units")

private val TRANSACTIONS = Indicator(
    "payment-transactions-count", "PAYMENT_TRANSACTIONS_COUNT", "Quantidade de transações por instrumento de pagamento", BCB.id,
    "Number of transactions made with a payment instrument in the period, as each series defines which",
)

private val TURNOVER = Indicator(
    "payment-transactions-value", "PAYMENT_TRANSACTIONS_VALUE", "Volume financeiro por instrumento de pagamento", BCB.id,
    "Amount moved by the transactions of a payment instrument in the period, at current prices",
)

private val USERS = Indicator(
    "pix-registered-users", "PIX_REGISTERED_USERS", "Usuários cadastrados no DICT", BCB.id,
    "Users registered in DICT, the Pix directory of account identifiers, on the last day of the month",
)

/** [field] is the source's name for the column and [from] the start of the first period with a value of it. */
internal class PaymentEntry(
    val id: String,
    val field: String,
    val title: String,
    val indicator: Indicator,
    val unit: MeasurementUnit,
    val dimensions: List<Dimension>,
    val from: LocalDate,
)

private fun instrument(code: String, label: String) = Dimension("payment-instrument", "observatorio-payment-instrument", code, label)

/** The count and the value of one instrument. [field] is what follows `quantidade` and `valor`. */
private fun pair(slug: String, field: String, instrument: Dimension, what: String, from: String): List<PaymentEntry> {
    val start = LocalDate.parse(from)
    val dimensions = listOf(instrument)
    return listOf(
        PaymentEntry("$slug-count", "quantidade$field", "Number of $what", TRANSACTIONS, THOUSANDS, dimensions, start),
        PaymentEntry("$slug-value", "valor$field", "Value of $what", TURNOVER, Units.brlMillion, dimensions, start),
    )
}

/*
 * Each starts where its values do. Before that the service writes 0.00, also for years in which the instrument did not
 * exist (Pix) or evidently was not yet counted (boletos and cheques, with three stray months of cheques in 2004), so
 * those zeros are not read. DOC and TEC, discontinued in 2024, are not read.
 */
internal val MONTHLY_PAYMENTS: List<PaymentEntry> = listOf(
    pair("bcb-pix-transactions", "Pix", instrument("pix", "Pix"), "Pix transactions, returns included", "2020-11-01"),
    pair("bcb-payments-ted", "TED", instrument("ted", "TED"), "TED transfers", "2002-04-01"),
    pair("bcb-payments-boleto", "Boleto", instrument("boleto", "Boleto"), "interbank boletos settled", "2005-02-01"),
    pair("bcb-payments-cheque", "Cheque", instrument("cheque", "Cheque"), "interbank cheques cleared", "2005-02-01"),
).flatten()

internal val QUARTERLY_PAYMENTS: List<PaymentEntry> = listOf(
    pair("bcb-payments-credit-card", "CartaoCredito", instrument("credit-card", "Cartão de crédito"), "credit card transactions", "2015-01-01"),
    pair("bcb-payments-debit-card", "CartaoDebito", instrument("debit-card", "Cartão de débito"), "debit card transactions", "2015-01-01"),
    pair("bcb-payments-prepaid-card", "CartaoPrePago", instrument("prepaid-card", "Cartão pré-pago"), "prepaid card transactions", "2016-07-01"),
    pair("bcb-payments-cash-withdrawal", "Saques", instrument("cash-withdrawal", "Saque"), "cash withdrawals at ATMs", "2015-01-01"),
).flatten()

private fun users(id: String, field: String, what: String, dimensions: List<Dimension>) =
    PaymentEntry(id, field, "Users registered in the Pix directory (DICT), end of month$what", USERS, COUNT, dimensions, LocalDate.parse("2020-11-01"))

private fun userType(code: String, label: String) = listOf(Dimension("user-type", "observatorio-user-type", code, label))

internal val PIX_USERS: List<PaymentEntry> = listOf(
    users("bcb-pix-users", "qtdUsuariosCadastradosDICTTotal", "", emptyList()),
    users("bcb-pix-users-individuals", "qtdUsuariosPessoaFisica", ": individuals", userType("individuals", "Pessoas físicas")),
    users("bcb-pix-users-legal-entities", "qtdUsuariosPessoaJuridica", ": legal entities", userType("legal-entities", "Pessoas jurídicas")),
)

/**
 * One table of a service: a request for all of it, the column [periodField] that says which period a row is of, and
 * how that is written. [readPeriod] gives null for anything else.
 */
internal class PaymentTable(
    val distribution: Distribution,
    val query: String,
    val periodField: String,
    val frequency: Frequency,
    val entries: List<PaymentEntry>,
    val published: AfterPeriodEnds,
    val readPeriod: (String) -> ReferencePeriod?,
)

/** A month written as `202611`. */
private fun yearMonth(text: String): ReferencePeriod? {
    if (!Regex("\\d{6}").matches(text)) return null
    return runCatching { ReferencePeriod.month(YearMonth.of(text.take(4).toInt(), text.drop(4).toInt())) }.getOrNull()
}

/** A month or quarter written as its last day, `2026-09-30`. */
private fun endingOn(months: Int): (String) -> ReferencePeriod? = { text ->
    runCatching { LocalDate.parse(text) }.getOrNull()?.let { date ->
        val end = YearMonth.from(date)
        ReferencePeriod(end.minusMonths(months - 1L).atDay(1), date)
            .takeIf { date == end.atEndOfMonth() && end.monthValue % months == 0 }
    }
}

private fun after(earliest: Long, latest: Long) = AfterPeriodEnds(Duration.ofDays(earliest), Duration.ofDays(latest), KNOWLEDGE_ZONE)

internal fun bcbPayments(url: String = "https://olinda.bcb.gov.br/olinda/servico"): PortfolioPart {
    val mpv = "$url/MPV_DadosAbertos/versao/v1/odata"
    val pix = "$url/Pix_DadosAbertos/versao/v1/odata"
    // The documentation says a month is published from the 17th day of the next, and a quarter 90 days after it ends
    // (the dataset's own page says two months). The ranges around those are our estimate.
    val tables = listOf(
        PaymentTable(
            Distribution("bcb-payments-monthly", PAYMENTS.id, "Olinda OData service, monthly table", mpv),
            "MeiosdePagamentosMensalDA(AnoMes=@AnoMes)?@AnoMes='200001'&\$format=json",
            "AnoMes", Frequency.MONTHLY, MONTHLY_PAYMENTS, after(10, 45), ::yearMonth,
        ),
        PaymentTable(
            Distribution("bcb-payments-quarterly", PAYMENTS.id, "Olinda OData service, quarterly table", mpv),
            "MeiosdePagamentosTrimestralDA(trimestre=@trimestre)?@trimestre='20001'&\$format=json",
            "datatrimestre", Frequency.QUARTERLY, QUARTERLY_PAYMENTS, after(55, 120), endingOn(3),
        ),
        PaymentTable(
            Distribution("bcb-pix-users", PIX.id, "Olinda OData service, registered users", pix),
            "PixUsuariosCadastradosDICT?\$format=json",
            "DataGraficosPix", Frequency.MONTHLY, PIX_USERS, after(0, 45), endingOn(1),
        ),
    )
    val datasets = listOf(PAYMENTS, PIX)
    return PortfolioPart(
        sources = listOf(BCB),
        datasets = datasets,
        distributions = tables.map { it.distribution },
        indicators = listOf(TRANSACTIONS, TURNOVER, USERS),
        series = tables.flatMap { table ->
            table.entries.map {
                Series(
                    it.id, "${table.query.takeWhile { c -> c != '(' && c != '?' }}/${it.field}", it.title, it.indicator.id,
                    table.distribution.datasetId, table.frequency, Transformation.NONE, it.unit, BRAZIL + it.dimensions,
                )
            }
        },
        services = tables.map { table -> BcbPaymentsService(datasets.single { it.id == table.distribution.datasetId }, table) },
    )
}

/**
 * The whole history of one table in one request. The service works out a table it has not been asked for lately before
 * it answers: on 2026-12-30 the monthly one took 51 seconds and the quarterly one 77, and a fraction of one after that.
 *
 * - `Valor` columns are millions of reais and `quantidade` columns of the payment tables thousands.
 * - Rows come newest first in the payment tables and in no order in the users one.
 * - A cell that is null or empty is no value.
 * - A period that had not ended when the answer was taken is left out.
 */
internal class BcbPaymentsService(dataset: Dataset, private val table: PaymentTable) : SourceService {
    // Each table is read by itself: a capture left to be concluded goes back to the service of this name.
    override val interpreter = Interpreter(table.distribution.id, "1")

    override val datasets = listOf(
        DatasetDescriptor(
            dataset, listOf(DistributionDescriptor(table.distribution)),
            table.entries.map {
                SeriesDescriptor(
                    it.id, table.distribution.id, EveryMonths(if (table.frequency == Frequency.QUARTERLY) 3 else 1), table.published,
                    HistoricalCoverage(it.from), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
                )
            },
        ),
    )

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val uri = URI("${table.distribution.url}/${table.query}")
        return listOf(RequestGroup(table.entries.map { it.id }, need.from, need.to, listOf(SourceRequest(table.distribution.id, uri))))
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val root = try {
            exactJson.readTree(artifact.bytes)
        } catch (_: JsonProcessingException) {
            null
        }
        val rows = root?.path("value")
        if (rows == null || !rows.isArray || rows.isEmpty) return unusable("bcb-payments.layout", artifact, "Not a list of rows")
        if (root.has("@odata.nextLink")) return unusable("bcb-payments.layout", artifact, "Only a first page of rows")
        rows.forEachIndexed { i, row ->
            if (!row.path(table.periodField).isTextual || table.entries.any { !row.has(it.field) }) {
                return unusable("bcb-payments.layout", artifact, "Row $i lacks a column we read")
            }
        }

        val today = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val problems = mutableListOf<Finding>()
        val periods = mutableMapOf<ReferencePeriod, MutableList<IndexedValue<JsonNode>>>()
        for (row in rows.withIndex()) {
            val period = table.readPeriod(row.value[table.periodField].asText())
            if (period == null) {
                // Which period is in doubt cannot be told, so it is every series of the table.
                problems += problem(
                    "bcb-payments.period", artifact, "Not a period: ${row.value.toString().take(200)}", "/value/${row.index}/${table.periodField}",
                )
            } else if (period.end < today) {
                periods.getOrPut(period) { mutableListOf() } += row
            }
        }

        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for (entry in table.entries) {
            val own = periods.filterKeys { it.start >= entry.from }
            for ((period, found) in own) {
                val (i, row) = found.first()
                val value = row[entry.field]
                when {
                    found.size > 1 -> problems += problem(
                        "bcb-payments.duplicate", artifact, "${found.size} rows for ${period.start}", "/value/${found[1].index}",
                        entry.id, period.start,
                    )
                    value.isNull || (value.isTextual && value.asText().isEmpty()) -> Unit
                    !value.isNumber -> problems += problem(
                        "bcb-payments.value", artifact, "Not a number: ${value.toString().take(100)}", "/value/$i/${entry.field}",
                        entry.id, period.start,
                    )
                    else -> candidates += ObservationCandidate(
                        entry.id, period, value.decimalValue(), ValueKind.OBSERVED,
                        listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/value/$i/${entry.field}")),
                    )
                }
            }
            if (own.isNotEmpty()) covers += StatedCoverage(entry.id, own.keys.minOf { it.start }, own.keys.maxOf { it.start })
        }
        return Interpretation(candidates, covers, problems)
    }
}
