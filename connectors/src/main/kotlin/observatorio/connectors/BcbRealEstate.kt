package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.fasterxml.jackson.databind.json.JsonMapper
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
import observatorio.knowledge.Severity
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
 * The Banco Central's monthly statistics of the real estate market, "Informações do Mercado Imobiliário", national
 * series only. The service states no unit. We read a series only where the methodology does:
 * https://www.bcb.gov.br/content/estatisticas/mercadoimobiliario_docs/Metodologia.pdf
 */

private val DATASET = Dataset(
    "bcb-real-estate", "MERCADO_IMOBILIARIO", "Informações do Mercado Imobiliário", BCB.id,
    "https://dadosabertos.bcb.gov.br/dataset/informacoes-do-mercado-imobiliario", "ODbL",
)

// The same units as in other files, and one code must mean one thing.
private val REAIS = MeasurementUnit("brl", "Reais", "R$")
private val PROPERTIES = MeasurementUnit("count", "Count", "units")

/**
 * [info] is the source's own code. [from] is the first month it serves and [through] the last of a series that has had
 * no value for a year or more: that it ended is our inference, as the source says nothing.
 */
internal class RealEstateEntry(
    val info: String,
    val indicator: Indicator,
    val title: String,
    val unit: MeasurementUnit,
    val dimensions: List<Dimension>,
    val from: String = "2014-04",
    val through: String? = null,
) {
    val id = "bcb-real-estate-" + info.removeSuffix("_br").replace('_', '-')
}

private fun indicator(id: String, name: String, description: String) = Indicator(id, id.uppercase().replace('-', '_'), name, BCB.id, description)

/** "Taxa: é a taxa anual da operação ponderada pelo valor contratado", prefixed and post-fixed parts together. */
private val RATE = indicator(
    "real-estate-credit-interest-rate", "Taxa de juros do crédito imobiliário contratado",
    "Annual rate of the operations, fixed and indexed parts together, weighted by the amount contracted",
)

/** "É o percentual de operações com ao menos uma parcela vencida acima de 90 dias ponderado pelo valor da carteira ativa". */
private val DELINQUENT = indicator(
    "real-estate-credit-delinquency", "Inadimplência do crédito imobiliário",
    "Percentage of operations with an instalment more than 90 days overdue, weighted by the active portfolio (amounts falling due and overdue)",
)

/**
 * "É o percentual da classificação de risco da operação, segundo a Resolução nº 2.682/1999, ponderado pelo valor da
 * carteira ativa".
 */
private val RISK = indicator(
    "real-estate-credit-risk-rating-share", "Risco da operação de crédito imobiliário",
    "Percentage of the active portfolio in each risk rating of Resolution 2,682/1999",
)

/**
 * "A Mediana dos Valores de Garantia de Imóveis Residenciais Financiados (MVG-R) ... é calculada a partir dos valores de
 * avaliação dos imóveis dados em garantia a financiamentos imobiliários residenciais para pessoas físicas ... em uma
 * janela móvel de três meses. A abrangência é nacional e o valor é expresso em reais."
 */
private val COLLATERAL_VALUE = indicator(
    "residential-collateral-value-median", "Mediana dos Valores de Garantia de Imóveis Residenciais Financiados (MVG-R)",
    "Median appraisal value of homes pledged to residential financing of individuals, over a moving window of three months, " +
        "for amounts contracted above 13.3 monthly minimum wages",
)

/**
 * "É o somatório do número de imóveis adquiridos na data-base classificado em casa ou apartamento", and likewise by
 * number of bedrooms, "isolado ou condomínio" and "alienação fiduciária ou hipoteca".
 *
 * On 2026-12-30 the latest month, 2026-08, added to 7,040 properties, after 83,000 in 2026-06. We infer that the latest
 * months are incomplete and filled in later.
 */
private val ACQUIRED = indicator("real-estate-properties-acquired", "Número de imóveis adquiridos", "Number of properties acquired in the reference month")

private val INDIVIDUALS = Dimension("borrower", "observatorio-borrower", "individuals", "Pessoas físicas")
private val CORPORATIONS = Dimension("borrower", "observatorio-borrower", "legal-entities", "Pessoas jurídicas")

private fun line(code: String, label: String) = Dimension("credit-line", "observatorio-real-estate-credit-line", code, label)

private val SFH = line("sfh", "SFH")
private val FGTS = line("fgts", "FGTS")
private val MARKET = line("market-rate", "Livre")
private val COMMERCIAL = line("commercial", "Comercial")
private val HOME_EQUITY = line("home-equity", "Home equity")

private fun rating(code: String, label: String) = Dimension("risk-rating", "observatorio-credit-risk-rating", code, label)

private val AA = rating("aa", "AA")
private val A = rating("a", "A")
private val B = rating("b", "B")
private val C = rating("c", "C")
private val D_OR_WORSE = rating("d-or-worse", "D mais")

private fun property(dimension: String, code: String, label: String) = Dimension(dimension, "observatorio-$dimension", code, label)

private fun rate(info: String, what: String, borrower: Dimension, line: Dimension) =
    RealEstateEntry(info, RATE, "Average interest rate on new real estate credit, $what", Units.percentPerYear, listOf(borrower, line))

private fun delinquency(info: String, what: String, borrower: Dimension, line: Dimension) =
    RealEstateEntry(info, DELINQUENT, "Delinquency rate (over 90 days) of real estate credit, $what", Units.percent, listOf(borrower, line))

/** Shares by rating, all credit lines together. */
private fun risk(info: String, what: String, borrower: Dimension, rating: Dimension) =
    RealEstateEntry(info, RISK, "Share of real estate credit $what", Units.percent, listOf(borrower, rating), through = "2024-12")

private fun acquired(info: String, what: String, dimension: Dimension) =
    RealEstateEntry(info, ACQUIRED, "Properties acquired in the month: $what", PROPERTIES, listOf(dimension), from = "2018-01")

internal val REAL_ESTATE_SERIES: List<RealEstateEntry> = listOf(
    rate("credito_contratacao_taxa_pf_sfh_br", "individuals, SFH line", INDIVIDUALS, SFH),
    rate("credito_contratacao_taxa_pf_fgts_br", "individuals, FGTS line", INDIVIDUALS, FGTS),
    rate("credito_contratacao_taxa_pf_livre_br", "individuals, market-rate line", INDIVIDUALS, MARKET),
    rate("credito_contratacao_taxa_pf_comercial_br", "individuals, commercial line", INDIVIDUALS, COMMERCIAL),
    rate("credito_contratacao_taxa_pf_home_equity_br", "individuals, home equity", INDIVIDUALS, HOME_EQUITY),
    rate("credito_contratacao_taxa_pj_sfh_br", "companies, SFH line", CORPORATIONS, SFH),
    rate("credito_contratacao_taxa_pj_fgts_br", "companies, FGTS line", CORPORATIONS, FGTS),
    rate("credito_contratacao_taxa_pj_livre_br", "companies, market-rate line", CORPORATIONS, MARKET),
    rate("credito_contratacao_taxa_pj_comercial_br", "companies, commercial line", CORPORATIONS, COMMERCIAL),

    delinquency("credito_estoque_inadimplencia_pf_sfh_br", "individuals, SFH line", INDIVIDUALS, SFH),
    delinquency("credito_estoque_inadimplencia_pf_fgts_br", "individuals, FGTS line", INDIVIDUALS, FGTS),
    delinquency("credito_estoque_inadimplencia_pf_livre_br", "individuals, market-rate line", INDIVIDUALS, MARKET),
    delinquency("credito_estoque_inadimplencia_pf_comercial_br", "individuals, commercial line", INDIVIDUALS, COMMERCIAL),
    delinquency("credito_estoque_inadimplencia_pf_home_equity_br", "individuals, home equity", INDIVIDUALS, HOME_EQUITY),
    delinquency("credito_estoque_inadimplencia_pj_sfh_br", "companies, SFH line", CORPORATIONS, SFH),
    delinquency("credito_estoque_inadimplencia_pj_fgts_br", "companies, FGTS line", CORPORATIONS, FGTS),
    delinquency("credito_estoque_inadimplencia_pj_livre_br", "companies, market-rate line", CORPORATIONS, MARKET),
    delinquency("credito_estoque_inadimplencia_pj_comercial_br", "companies, commercial line", CORPORATIONS, COMMERCIAL),

    risk("credito_estoque_risco_operacao_pf_aa_br", "to individuals rated AA", INDIVIDUALS, AA),
    risk("credito_estoque_risco_operacao_pf_a_br", "to individuals rated A", INDIVIDUALS, A),
    risk("credito_estoque_risco_operacao_pf_b_br", "to individuals rated B", INDIVIDUALS, B),
    risk("credito_estoque_risco_operacao_pf_c_br", "to individuals rated C", INDIVIDUALS, C),
    risk("credito_estoque_risco_operacao_pf_d_mais_br", "to individuals rated D or worse", INDIVIDUALS, D_OR_WORSE),
    risk("credito_estoque_risco_operacao_pj_aa_br", "to companies rated AA", CORPORATIONS, AA),
    risk("credito_estoque_risco_operacao_pj_a_br", "to companies rated A", CORPORATIONS, A),
    risk("credito_estoque_risco_operacao_pj_b_br", "to companies rated B", CORPORATIONS, B),
    risk("credito_estoque_risco_operacao_pj_c_br", "to companies rated C", CORPORATIONS, C),
    risk("credito_estoque_risco_operacao_pj_d_mais_br", "to companies rated D or worse", CORPORATIONS, D_OR_WORSE),

    RealEstateEntry(
        "indices_mvg_r_br", COLLATERAL_VALUE, "Median value of residential property collateral (MVG-R), three-month moving window",
        REAIS, listOf(INDIVIDUALS),
    ),

    acquired("imoveis_tipo_apartamento_br", "apartments", property("property-type", "apartment", "Apartamento")),
    acquired("imoveis_tipo_casa_br", "houses", property("property-type", "house", "Casa")),
    acquired("imoveis_dormitorio_1_br", "one bedroom", property("bedrooms", "1", "1 dormitório")),
    acquired("imoveis_dormitorio_2_br", "two bedrooms", property("bedrooms", "2", "2 dormitórios")),
    acquired("imoveis_dormitorio_3_br", "three bedrooms", property("bedrooms", "3", "3 dormitórios")),
    acquired("imoveis_dormitorio_4_mais_br", "four bedrooms or more", property("bedrooms", "4-or-more", "4 dormitórios ou mais")),
    acquired("imoveis_implantacao_condominio_br", "in a condominium", property("property-setting", "condominium", "Condomínio")),
    acquired("imoveis_implantacao_isolado_br", "standalone", property("property-setting", "standalone", "Isolado")),
    acquired("imoveis_garantia_alienacao_fiduciaria_br", "under fiduciary transfer", property("collateral-type", "fiduciary-transfer", "Alienação fiduciária")),
    acquired("imoveis_garantia_hipoteca_br", "under mortgage", property("collateral-type", "mortgage", "Hipoteca")),
)

private val PF_LINES = listOf("sfh", "fgts", "livre", "comercial", "home_equity")
private val PJ_LINES = PF_LINES - "home_equity"
private val BY_BORROWER = listOf("pf" to PF_LINES, "pj" to PJ_LINES)

private fun perLine(group: String) = BY_BORROWER.flatMap { (borrower, lines) -> lines.map { "${group}_${borrower}_$it" } }

/**
 * The national codes we know and do not read, without their `_br`:
 *
 * - `contabil_*`: their scale is in doubt (about 60 trillion) and they stop at 2024-12;
 * - amounts in money (`contratado`, `carteira_credito`, `indexador`, `ativo_problematico`, `parcela`, `fontes`,
 *   `direcionamento`, `indices_pib`, `imoveis_valor`): the methodology names no currency or scale;
 * - loan to value, areas, IVG-R, Selic and credit to GDP: no unit or base is stated;
 * - risk ratings by credit line: only all lines together are read.
 */
internal val REAL_ESTATE_UNREAD: Set<String> = buildSet {
    addAll(listOf("bndu_imobiliario", "financiamento_comercial", "financiamento_residencial").map { "contabil_$it" })
    addAll(listOf("cri", "lci", "lh", "lig", "sbpe_saldo").map { "fontes_$it" })
    for (use in listOf("aplicacao", "aquisicao", "construcao", "reforma_ampliacao")) {
        addAll(listOf("comercial", "imobiliario", "residencial").map { "direcionamento_${use}_$it" })
    }
    addAll(listOf("imobiliario_pib", "ivg_r", "pib", "selic").map { "indices_$it" })
    addAll(listOf("area_privativa", "area_total", "valor_avaliacao", "valor_compra").map { "imoveis_$it" })
    addAll(perLine("credito_contratacao_contratado"))
    for (stage in listOf("contratacao", "estoque")) {
        addAll(listOf("ipca", "outros", "prefixado", "tr").map { "credito_${stage}_indexador_pf_$it" })
        addAll(listOf("cdi", "ipca", "outros", "prefixado", "tr").map { "credito_${stage}_indexador_pj_$it" })
    }
    addAll(PF_LINES.map { "credito_contratacao_ltv_pf_$it" })
    addAll(perLine("credito_estoque_ativo_problematico"))
    addAll(perLine("credito_estoque_carteira_credito"))
    addAll(PF_LINES.map { "credito_estoque_parcela_pf_$it" })
    for (rating in listOf("aa", "a", "b", "c", "d_mais")) addAll(perLine("credito_estoque_risco_operacao").map { "${it}_$rating" })
}.mapTo(mutableSetOf()) { "${it}_br" }

internal fun bcbRealEstate(url: String = "https://olinda.bcb.gov.br/olinda/servico/MercadoImobiliario/versao/v1/odata"): PortfolioPart {
    val entries = REAL_ESTATE_SERIES
    val api = Distribution("bcb-real-estate-odata", DATASET.id, "Olinda OData service", url)
    // The source says it publishes 60 days after a month, and on 2026-12-30 had 2026-09 at the latest. The range is our estimate.
    val descriptors = entries.map {
        SeriesDescriptor(
            it.id, api.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(60), Duration.ofDays(120), KNOWLEDGE_ZONE),
            HistoricalCoverage(YearMonth.parse(it.from).atDay(1), it.through?.let { month -> YearMonth.parse(month).atDay(1) }),
            RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(BCB),
        datasets = listOf(DATASET),
        distributions = listOf(api),
        indicators = entries.map { it.indicator }.distinct(),
        series = entries.map {
            Series(it.id, it.info, it.title, it.indicator.id, DATASET.id, Frequency.MONTHLY, Transformation.NONE, it.unit, BRAZIL + it.dimensions)
        },
        services = listOf(BcbRealEstateService(DATASET, api, descriptors, entries.associate { it.info to it.id }, REAL_ESTATE_UNREAD)),
    )
}

// The shared reader would round the long decimals the service writes, such as 41097931343.8300018310546875.
internal val exactJson = JsonMapper.builder()
    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
    .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
    .build()

/**
 * The whole national table in one request, about 2.6 MB and 22,000 rows on 2026-12-30: the service has no paging
 * (`$skip` answers 500) and takes a filter.
 *
 * - A row has `Data` (the last day of the month), `Info` (the series) and `Valor` (a number). Rows come in no order.
 * - A `Valor` that is null or empty is no value.
 */
internal class BcbRealEstateService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val seriesByInfo: Map<String, String>,
    private val unread: Set<String>,
) : SourceService {
    override val interpreter = Interpreter("bcb-real-estate", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    init {
        require(seriesByInfo.values.toSet() == seriesIds.toSet() && seriesByInfo.size == seriesIds.size) { "Each series needs its own code" }
        require(seriesByInfo.keys.none { it in unread }) { "Both read and not: ${seriesByInfo.keys.intersect(unread)}" }
    }

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val uri = URI("${distribution.url}/mercadoimobiliario?\$format=json&\$filter=endswith(Info,'_br')")
        return listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, uri))))
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val root = try {
            exactJson.readTree(artifact.bytes)
        } catch (_: JsonProcessingException) {
            null
        }
        val rows = root?.path("value")
        if (rows == null || !rows.isArray || rows.isEmpty) return unusable("bcb-real-estate.layout", artifact, "Not a list of rows")
        if (root.has("@odata.nextLink")) return unusable("bcb-real-estate.layout", artifact, "Only a first page of rows")
        rows.forEachIndexed { i, row ->
            if (row.fieldNames().asSequence().toSet() != FIELDS || !row.path("Info").isTextual) {
                return unusable("bcb-real-estate.layout", artifact, "Row $i is not Data, Info and Valor")
            }
            if (!row["Info"].asText().endsWith("_br")) return unusable("bcb-real-estate.layout", artifact, "Row $i is not of a national series")
        }

        val problems = mutableListOf<Finding>()
        rows.mapTo(mutableSetOf()) { it["Info"].asText() }.filter { it !in seriesByInfo && it !in unread }.sorted().forEach {
            problems += problem("bcb-real-estate.new-series", artifact, "A national series we do not know: $it").copy(severity = Severity.WARNING)
        }
        val read = mutableMapOf<Pair<String, YearMonth>, MutableList<IndexedValue<JsonNode>>>()
        for (row in rows.withIndex()) {
            val series = seriesByInfo[row.value["Info"].asText()] ?: continue
            val month = monthEndedBy(row.value["Data"])
            if (month == null) {
                problems += problem("bcb-real-estate.date", artifact, "Not the last day of a month: ${row.value.toString().take(200)}", "/value/${row.index}/Data", series)
            } else {
                read.getOrPut(series to month) { mutableListOf() } += row
            }
        }

        val candidates = mutableListOf<ObservationCandidate>()
        for ((key, found) in read) {
            val (series, month) = key
            val (i, row) = found.first()
            val value = row["Valor"]
            when {
                found.size > 1 -> problems += problem(
                    "bcb-real-estate.duplicate", artifact, "${found.size} rows for ${row["Info"].asText()} in $month",
                    "/value/${found[1].index}", series, month.atDay(1),
                )
                value.isNull || (value.isTextual && value.asText().isEmpty()) -> Unit
                !value.isNumber -> problems += problem(
                    "bcb-real-estate.value", artifact, "Not a number: ${row.toString().take(200)}", "/value/$i/Valor", series, month.atDay(1),
                )
                else -> candidates += ObservationCandidate(
                    series, ReferencePeriod.month(month), value.decimalValue(), ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/value/$i/Valor")),
                )
            }
        }
        val covers = read.keys.groupBy({ it.first }, { it.second })
            .map { (series, months) -> StatedCoverage(series, months.min().atDay(1), months.max().atDay(1)) }
        return Interpretation(candidates, covers, problems)
    }

    private fun monthEndedBy(node: JsonNode): YearMonth? {
        val date = runCatching { LocalDate.parse(node.textValue()) }.getOrNull() ?: return null
        return YearMonth.from(date).takeIf { date == it.atEndOfMonth() }
    }

    private companion object {
        val FIELDS = setOf("Data", "Info", "Valor")
    }
}
