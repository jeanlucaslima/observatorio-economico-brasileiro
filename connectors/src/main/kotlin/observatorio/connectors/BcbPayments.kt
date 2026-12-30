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
    "Number of transactions made with a payment instrument in the period, as each series defines which. Series stated in thousands and series " +
        "stated in units are both here: read each series' unit. The intrabank operations by kind (in units, from 2005) are the detail of quarterly " +
        "series in thousands from 2015 and must not be added to them: book transfers are the intrabank transfers, the two kinds of collections are the " +
        "agreements (convênios), and the two kinds of direct debit are the direct debits",
)

private val TURNOVER = Indicator(
    "payment-transactions-value", "PAYMENT_TRANSACTIONS_VALUE", "Volume financeiro por instrumento de pagamento", BCB.id,
    "Amount moved by the transactions of a payment instrument in the period, at current prices",
)

private val USERS = Indicator(
    "pix-registered-users", "PIX_REGISTERED_USERS", "Usuários cadastrados no DICT", BCB.id,
    "Users registered in DICT, the Pix directory of account identifiers, on the last day of the month",
)

private val REAIS = MeasurementUnit("brl", "Reais", "R$")

private val MED_COUNT = Indicator(
    "pix-med-count", "PIX_MED_COUNT", "Suspeitas de fraude no Pix: contestações (MED), bloqueios cautelares e marcações", BCB.id,
    "Transactions, users or keys counted by the statistics of suspected Pix fraud, as each series says which: contestations by the payer under the special return mechanism (MED), most of which are rejected; Pix held as a precaution by the recipient's bank, which are not contestations and are mostly released for lack of evidence of fraud; users and keys marked. The month is that of the notification or block, not of the Pix. Series of different kinds must not be added",
)

private val MED_VALUE = Indicator(
    "pix-med-value", "PIX_MED_VALUE", "Suspeitas de fraude no Pix: valores de contestações (MED) e de bloqueios cautelares", BCB.id,
    "Amount of the Pix transactions counted by the statistics of suspected fraud, as each series says which: accepted contestations under the special return mechanism (MED) and what was returned of them, without later partial returns; Pix held as a precaution by the recipient's bank, which are not contestations and are mostly released for lack of evidence of fraud. The month is that of the notification or block. Series of different kinds must not be added",
)

private val MED_RETURN_SHARE = Indicator(
    "pix-med-return-share", "PIX_MED_RETURN_SHARE", "Percentual de devolução do MED", BCB.id,
    "Value of Pix returned over the value of accepted contestations, as the service states it",
)

/**
 * [field] is the source's name for the column and [from] the start of the first period with a value of it. In a table
 * with a row per period and kind, [row] is the column that says the kind and the text of the one that is read.
 */
internal class PaymentEntry(
    val id: String,
    val field: String,
    val title: String,
    val indicator: Indicator,
    val unit: MeasurementUnit,
    val dimensions: List<Dimension>,
    val from: LocalDate,
    val row: Pair<String, String>? = null,
)

private fun instrument(code: String, label: String) = Dimension("payment-instrument", "observatorio-payment-instrument", code, label)

/** The count and the value of one instrument. [field] is what follows `quantidade` and `valor`. */
private fun pair(slug: String, field: String, instrument: Dimension, what: String, from: String, vararg more: Dimension): List<PaymentEntry> {
    val start = LocalDate.parse(from)
    val dimensions = listOf(instrument) + more
    return listOf(
        PaymentEntry("$slug-count", "quantidade$field", "Number of $what", TRANSACTIONS, THOUSANDS, dimensions, start),
        PaymentEntry("$slug-value", "valor$field", "Value of $what", TURNOVER, Units.brlMillion, dimensions, start),
    )
}

private val BOTH_CLEARINGS = Dimension("clearing-scope", "observatorio-clearing-scope", "interbank-and-intrabank", "Interbancários e intrabancários")

/*
 * Each starts where its values do. Before that the service writes 0.00, also for years in which the instrument did not
 * exist (Pix) or evidently was not yet counted (boletos and cheques, with three stray months of cheques in 2004), so
 * those zeros are not read. DOC and TEC were discontinued in 2024: the zeros the service goes on writing for them
 * since then are read as it states them.
 */
internal val MONTHLY_PAYMENTS: List<PaymentEntry> = listOf(
    pair("bcb-pix-transactions", "Pix", instrument("pix", "Pix"), "Pix transactions, returns included", "2020-11-01"),
    pair("bcb-payments-ted", "TED", instrument("ted", "TED"), "TED transfers", "2002-04-01"),
    pair("bcb-payments-boleto", "Boleto", instrument("boleto", "Boleto"), "interbank boletos settled", "2005-02-01"),
    pair("bcb-payments-cheque", "Cheque", instrument("cheque", "Cheque"), "interbank cheques cleared", "2005-02-01"),
    pair("bcb-payments-doc", "DOC", instrument("doc", "DOC"), "DOC transfers (discontinued in 2024)", "2004-02-01"),
    pair("bcb-payments-tec", "TEC", instrument("tec", "TEC"), "TEC transfers, used by companies to pay benefits to employees (discontinued in 2024)", "2007-04-01"),
).flatten()

internal val QUARTERLY_PAYMENTS: List<PaymentEntry> = listOf(
    pair("bcb-payments-credit-card", "CartaoCredito", instrument("credit-card", "Cartão de crédito"), "credit card transactions", "2015-01-01"),
    pair("bcb-payments-debit-card", "CartaoDebito", instrument("debit-card", "Cartão de débito"), "debit card transactions", "2015-01-01"),
    pair("bcb-payments-prepaid-card", "CartaoPrePago", instrument("prepaid-card", "Cartão pré-pago"), "prepaid card transactions", "2016-07-01"),
    pair("bcb-payments-cash-withdrawal", "Saques", instrument("cash-withdrawal", "Saque"), "cash withdrawals at ATMs", "2015-01-01"),
    pair("bcb-payments-intrabank-transfer", "TransIntrabancaria", instrument("intrabank-transfer", "Transferência intrabancária"), "transfers between accounts of one institution, with applications to and redemptions from funds, without Pix", "2015-01-01"),
    pair("bcb-payments-convenios", "Convenios", instrument("convenios", "Convênios"), "intrabank government and non-government collections under agreements (convênios)", "2015-01-01"),
    pair("bcb-payments-direct-debit", "DebitoDireto", instrument("direct-debit", "Débito direto"), "direct debits, including those banks make for their own fees", "2015-01-01"),
    // Unlike the monthly ones, the quarterly boletos and cheques include those that stay within one institution.
    pair("bcb-payments-boleto-all", "Boleto", instrument("boleto", "Boleto"), "boletos, interbank and intrabank", "2015-01-01", BOTH_CLEARINGS),
    pair("bcb-payments-cheque-all", "Cheque", instrument("cheque", "Cheque"), "cheques, interbank and intrabank", "2015-01-01", BOTH_CLEARINGS),
).flatten()

private fun users(id: String, field: String, what: String, dimensions: List<Dimension>) =
    PaymentEntry(id, field, "Users registered in the Pix directory (DICT), end of month$what", USERS, COUNT, dimensions, LocalDate.parse("2020-11-01"))

private fun userType(code: String, label: String) = listOf(Dimension("user-type", "observatorio-user-type", code, label))

internal val PIX_USERS: List<PaymentEntry> = listOf(
    users("bcb-pix-users", "qtdUsuariosCadastradosDICTTotal", "", emptyList()),
    users("bcb-pix-users-individuals", "qtdUsuariosPessoaFisica", ": individuals", userType("individuals", "Pessoas físicas")),
    users("bcb-pix-users-legal-entities", "qtdUsuariosPessoaJuridica", ": legal entities", userType("legal-entities", "Pessoas jurídicas")),
)

private fun intrabank(slug: String, operation: String, from: String = "2005-01-01") = PaymentEntry(
    "bcb-payments-intrabank-$slug-count", "qtdTransacoes", "Number of intrabank operations, in units: $operation", TRANSACTIONS, COUNT,
    listOf(Dimension("intrabank-operation", "observatorio-intrabank-operation", slug, operation)), LocalDate.parse(from),
    "operacao" to operation,
)

/*
 * The values of these operations are not read: the documentation calls the column "Valor das transações" and states no
 * currency. The four rows of 2005 with no operation named are not read either.
 */
internal val INTRABANK_OPERATIONS: List<PaymentEntry> = listOf(
    intrabank("book-transfer", "Transferências de clientes (book transfer)"),
    intrabank("direct-debit", "Débito direto"),
    intrabank("direct-debit-banking", "Débito direto/Relacionamento bancário", "2008-01-01"),
    intrabank("direct-credit-government", "Crédito direto/Transferências do Governo"),
    intrabank("direct-credit-banking", "Crédito direto/Relacionamento bancário", "2008-01-01"),
    intrabank("direct-credit-other", "Crédito direto/Outros"),
    intrabank("government-collections", "Arrecadações governamentais"),
    intrabank("other-collections", "Arrecadações não governamentais"),
    intrabank("boleto", "Boletos"),
    intrabank("cheque", "Cheques intrabancários"),
)

private fun med(slug: String, field: String, title: String, indicator: Indicator, unit: MeasurementUnit) = PaymentEntry(
    "bcb-pix-med-$slug", field, "Pix, suspected fraud statistics: $title", indicator, unit,
    listOf(Dimension("med-measure", "observatorio-med-measure", slug, title)), LocalDate.parse("2025-01-01"),
)

/*
 * Only the columns whose unit the documentation states, by "Qtde" or "Quantidade", "(R$)" or "Percentual". Not read:
 * the residual value, whose title states no currency, and the rate per 100,000 transactions, whose title says accepted
 * contestations and whose formula says all of them.
 */
internal val PIX_MED: List<PaymentEntry> = listOf(
    med("contested-count", "QtdePixcontestados", "transactions contested by the payer as suspected fraud (most are rejected)", MED_COUNT, COUNT),
    med("accepted-count", "Qtdecontestacoesaceitas", "contestations accepted", MED_COUNT, COUNT),
    med("rejected-count", "Qtdecontestacoesrejeitadas", "contestations rejected", MED_COUNT, COUNT),
    med("marked-users", "QtdeUsuarioscommarcacoesdefraude", "users with fraud marks", MED_COUNT, COUNT),
    med("marked-keys", "QtdeChavesPixcommarcacoesdefraude", "Pix keys with fraud marks", MED_COUNT, COUNT),
    med("accepted-value", "ValorPixcontestadosaceitos", "value of accepted contestations", MED_VALUE, REAIS),
    med("returned-full-count", "QuantidadedevolvidaintegralmentepormeiodoMED", "returned in full", MED_COUNT, COUNT),
    med("returned-full-value", "ValorPixdevolvidosintegralmente", "value returned in full", MED_VALUE, REAIS),
    med("returned-part-count", "QuantidadedevolvidaparcialmentepormeiodoMED", "returned in part", MED_COUNT, COUNT),
    med("returned-part-value", "ValorPixdevolvidosparcialmente", "value returned in part", MED_VALUE, REAIS),
    med("no-balance-count", "Quantidadedenaodevolvidossaldoinsuficiente", "not returned, insufficient balance", MED_COUNT, COUNT),
    med("no-balance-value", "ValorPixnaodevolvidossaldoinsuficiente", "value not returned, insufficient balance", MED_VALUE, REAIS),
    med("closed-account-count", "Quantidadedenaodevolvidoscontaencerrada", "not returned, account closed", MED_COUNT, COUNT),
    med("closed-account-value", "Valornaodevolvidoscontaencerrada", "value not returned, account closed", MED_VALUE, REAIS),
    med("other-reasons-count", "Quantidadedenaodevolvidosmotivosdiversos", "not returned, other reasons", MED_COUNT, COUNT),
    med("other-reasons-value", "ValorPixnaodevolvidosmotivosdiversos", "value not returned, other reasons", MED_VALUE, REAIS),
    med("return-share", "PercentualdeDevolucao", "value returned as a share of the value of accepted contestations", MED_RETURN_SHARE, Units.percent),
    med("held-released-count", "QtdePixbloqueadoscautelarmenteeliberados", "held as a precaution by the recipient's bank and released, no evidence of fraud (not a contestation)", MED_COUNT, COUNT),
    med("held-released-value", "ValorPixbloqueadoscautelarmenteeliberados", "value held as a precaution by the recipient's bank and released, no evidence of fraud (not a contestation)", MED_VALUE, REAIS),
    med("held-returned-count", "QtdePixbloqueadoscautelarmenteedevolvidos", "held as a precaution by the recipient's bank and returned (not a contestation)", MED_COUNT, COUNT),
    med("held-returned-value", "ValorPixbloqueadoscautelarmenteedevolvidos", "value held as a precaution by the recipient's bank and returned (not a contestation)", MED_VALUE, REAIS),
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

/** A quarter written as the number of its year and itself, `20262`. */
private fun yearQuarter(text: String): ReferencePeriod? {
    if (!Regex("\\d{4}[1-4]").matches(text)) return null
    val end = YearMonth.of(text.take(4).toInt(), text.drop(4).toInt() * 3)
    return ReferencePeriod(end.minusMonths(2).atDay(1), end.atEndOfMonth())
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
        // Documented as 90 days after the quarter; on 2026-12-30 the third quarter was not yet there.
        PaymentTable(
            Distribution("bcb-payments-intrabank", PAYMENTS.id, "Olinda OData service, intrabank operations", mpv),
            "OPEINTRADA(trimestre=@trimestre)?@trimestre='20001'&\$format=json",
            "trimestre", Frequency.QUARTERLY, INTRABANK_OPERATIONS, after(55, 150), ::yearQuarter,
        ),
        // Documented as 30 days after the month. Asked for from 2024 or before, the service answered 500 every time.
        PaymentTable(
            Distribution("bcb-pix-med", PIX.id, "Olinda OData service, suspected fraud (MED)", pix),
            "EstatisticasFraudesPix(Database=@Database)?@Database='202501'&\$format=json",
            "AnoMes", Frequency.MONTHLY, PIX_MED, after(25, 75), ::yearMonth,
        ),
    )
    val datasets = listOf(PAYMENTS, PIX)
    return PortfolioPart(
        sources = listOf(BCB),
        datasets = datasets,
        distributions = tables.map { it.distribution },
        indicators = listOf(TRANSACTIONS, TURNOVER, USERS, MED_COUNT, MED_VALUE, MED_RETURN_SHARE),
        series = tables.flatMap { table ->
            table.entries.map {
                Series(
                    it.id, listOfNotNull(table.query.takeWhile { c -> c != '(' && c != '?' }, it.field, it.row?.second).joinToString("/"), it.title, it.indicator.id,
                    table.distribution.datasetId, table.frequency, Transformation.NONE, it.unit, BRAZIL + it.dimensions,
                )
            }
        },
        services = tables.map { table -> BcbPaymentsService(datasets.single { it.id == table.distribution.datasetId }, table) },
        seriesOnRequest = (INTRABANK_OPERATIONS + PIX_MED).map { it.id }.toSet(),
    )
}

/**
 * The whole history of one table in one request. The service works out a table it has not been asked for lately before
 * it answers: on 2026-12-30 the monthly one took 51 seconds and the quarterly one 77, and a fraction of one after that.
 *
 * - `Valor` columns of the monthly and quarterly payment tables are millions of reais and their `quantidade` columns
 *   thousands. The other tables' units are those of each entry.
 * - `trimestre='20001'` and the like mean from that period on.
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
            val stated = row.path(table.periodField)
            if (!(stated.isTextual || stated.isInt) || table.entries.any { !row.has(it.field) || (it.row != null && !row.has(it.row.first)) }) {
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
                .mapValues { (_, found) -> found.filter { entry.row == null || it.value.path(entry.row.first).asText() == entry.row.second } }
                .filterValues { it.isNotEmpty() }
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
