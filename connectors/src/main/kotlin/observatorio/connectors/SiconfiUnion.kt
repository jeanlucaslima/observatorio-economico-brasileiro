package observatorio.connectors

import com.fasterxml.jackson.databind.JsonNode
import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Series
import observatorio.knowledge.Transformation
import observatorio.source.AfterPeriodEnds
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/** We did not find a statement of the data's licence. */
internal val SICONFI_DCA_UNION = Dataset(
    "stn-siconfi-dca-union", "DCA_UNIAO", "Siconfi: Declaração de Contas Anuais da União", STN.id, "https://siconfi.tesouro.gov.br",
)

internal val SICONFI_RGF_UNION = Dataset(
    "stn-siconfi-rgf-union", "RGF_UNIAO", "Siconfi: Relatório de Gestão Fiscal do Poder Executivo federal", STN.id, "https://siconfi.tesouro.gov.br",
)

private val UNION = listOf(SICONFI_UNION_ID to "União")

private val PLACE = BRAZIL + Dimension("institutional-sector", "observatorio-sector", "federal-government", "Governo Federal")

/** The Union's accounts follow the newer classification of revenue from 2016 on, two years before the states' and capitals'. */
private const val UNION_CLASSIFICATION = 2016

private const val BUDGETARY = "These are the budgetary accounts of the Union, not the Treasury's primary result of the central government (RTN), " +
    "and must not be compared with it nor subtracted to reach it. Total and capital revenue include borrowing (credit operations), and total and capital " +
    "expenditure and amortisation include the repayment and refinancing of debt principal, which is most of them. The revenue classification changed in " +
    "2016 for the Union: the series of 2013 to 2015 and those from 2016 are different accounts and are not to be joined."

private const val FISCAL_LAW = "A figure by the Fiscal Responsibility Law's definitions, not the Banco Central's: the debt includes the Treasury's bonds held " +
    "by the Banco Central, and ratios are to net current revenue (RCL), not to GDP. The source has no row for the personnel ratio of 2018."

/** What a title must say of a total that a reader would take for collection or for spending. */
private val INCLUDES = mapOf(
    "revenue-total" to " (borrowing included)", "revenue-capital" to " (borrowing included)",
    "expenditure-total" to " (repayment and refinancing of debt included)", "expenditure-capital" to " (repayment and refinancing of debt included)",
    "expenditure-amortisation" to " (refinancing included)",
    "debt-consolidated-net-ratio" to " (not of GDP)", "debt-consolidated" to " (Fiscal Responsibility Law's definition)",
    "debt-consolidated-net" to " (Fiscal Responsibility Law's definition)",
)

/**
 * The lines of the states' accounts that the Union has: not the states' taxes. It adds contributions, the larger part of its
 * current revenue after debt-free taxes. Names as seen in the Union's accounts of every year from 2013 to 2025.
 */
internal val UNION_DCA_LINES: List<DcaLine> = buildList {
    val (expenditure, revenue) = DCA_LINES.partition { it.statement == DcaStatement.EXPENDITURE }
    addAll(revenue.filter { it.slug in setOf("revenue-total", "revenue-current", "revenue-capital") })
    addAll(
        reclassified(
            "revenue-taxes", "Impostos, Taxas e Contribuições de Melhoria", "Tax revenue: taxes, fees and betterment levies",
            "RO1.1.0.0.00.00.00" to "1.1.0.0.00.00.00 - Receita Tributária",
            listOf("RO1.1.0.0.00.0.0" to "1.1.0.0.00.0.0 - Impostos, Taxas e Contribuições de Melhoria"), since = UNION_CLASSIFICATION,
        ),
    )
    addAll(
        reclassified(
            "revenue-contributions", "Contribuições", "Revenue from contributions, social security ones among them",
            "RO1.2.0.0.00.00.00" to "1.2.0.0.00.00.00 - Receitas de Contribuições",
            listOf("RO1.2.0.0.00.0.0" to "1.2.0.0.00.0.0 - Contribuições"), since = UNION_CLASSIFICATION,
        ),
    )
    addAll(
        reclassified(
            "revenue-current-transfers", "Transferências Correntes", "Current transfers received",
            "RO1.7.0.0.00.00.00" to "1.7.0.0.00.00.00 - Transferências Correntes",
            listOf("RO1.7.0.0.00.0.0" to "1.7.0.0.00.0.0 - Transferências Correntes"), since = UNION_CLASSIFICATION,
        ),
    )
    addAll(expenditure)
}

/** The first year whose personnel table of the Union is labelled. In 2016 its four tables cannot be told apart. */
private const val UNION_PERSONNEL = 2017

private const val PERSONNEL_ANNEX = "RGF-Anexo 01"

/** The personnel annex has a table for the federal executive and three for what the Union pays in the DF, Amapá and Roraima. */
private const val EXECUTIVE_TABLE = "União"

private val UNION_DTP = listOf(
    "Despesa Total com Pessoal - DTP", // 2017
    "DESPESA TOTAL COM PESSOAL - DTP (V) = (IIIa + IIIb)", // 2018 to 2025
)

/**
 * The debt lines are the states' own. The Union's debt ratio is over net current revenue, unadjusted, in every year. Its
 * personnel annex writes the columns in capitals.
 */
internal val UNION_RGF_LINES: List<RgfLine> =
    RGF_LINES.filter { it.slug in setOf("debt-consolidated", "debt-consolidated-net", "net-current-revenue") } + listOf(
        RgfLine(
            "debt-consolidated-net-ratio", "RGF-Anexo 02", "Até o 3º Quadrimestre", "% sobre a RCL", "Dívida Consolidada Líquida sobre a RCL",
            "Net consolidated debt as a share of net current revenue", "PercentualDaDCLSobreARCL", listOf("% da DCL sobre a RCL (III/RCL)"), percent = true,
        ),
        RgfLine(
            "personnel-executive", PERSONNEL_ANNEX, "VALOR", "VALOR", "Despesa Total com Pessoal do Poder Executivo",
            "Total personnel expenditure of the federal executive in the year, as counted for its limit, without what the Union pays in the DF, Amapá and Roraima",
            "DespesaComPessoalTotal", UNION_DTP, years = UNION_PERSONNEL..Int.MAX_VALUE,
        ),
        RgfLine(
            "personnel-executive-ratio", PERSONNEL_ANNEX, "% SOBRE A RCL", "% SOBRE A RCL", "Despesa Total com Pessoal do Poder Executivo sobre a RCL",
            "Personnel expenditure of the federal executive as a share of net current revenue, without what the Union pays in the DF, Amapá and Roraima",
            "DespesaComPessoalTotal", UNION_DTP, percent = true, years = UNION_PERSONNEL..Int.MAX_VALUE,
        ),
    )

/** What the Union declared to the National Treasury: its yearly accounts, and the fiscal management reports of its executive. */
internal fun siconfiUnion(url: String = "https://apidatalake.tesouro.gov.br/ords/siconfi/tt"): PortfolioPart {
    val accounts = unionAccounts(url)
    val reports = unionReports(url)
    return PortfolioPart(
        sources = accounts.sources,
        datasets = accounts.datasets + reports.datasets,
        distributions = accounts.distributions + reports.distributions,
        indicators = accounts.indicators + reports.indicators,
        series = accounts.series + reports.series,
        services = accounts.services + reports.services,
        // 22 requests for the accounts (two pages a year from 2017) and 11 for the reports, by 2026.
        onRequest = true,
    )
}

private fun unionAccounts(url: String): PortfolioPart {
    val api = Distribution("stn-siconfi-dca-union-api", SICONFI_DCA_UNION.id, "Siconfi API, endpoint dca, of the Union", url)
    val first = UNION_DCA_LINES.minOf { it.years.first }
    // The range, and how often accounts are corrected, are the estimates made for the states.
    val descriptors = UNION_DCA_LINES.map { line ->
        SeriesDescriptor(
            line.series(SICONFI_UNION_ID), api.id, YearsFrom(line.years.first), AfterPeriodEnds(Duration.ofDays(120), Duration.ofDays(240), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(first, 1, 1), line.years.last.takeIf { it != Int.MAX_VALUE }?.let { LocalDate.of(it, 1, 1) }),
            RevisionPolicy(RevisionScope.Latest(3), Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(SICONFI_DCA_UNION),
        distributions = listOf(api),
        indicators = UNION_DCA_LINES.map {
            Indicator(
                "union-${it.slug}", "UNION_${it.slug.uppercase().replace('-', '_')}", it.name, STN.id,
                "${it.title}: ${it.statement.label} of the Union, as declared in its yearly accounts. $BUDGETARY",
            )
        },
        series = UNION_DCA_LINES.map { line ->
            Series(
                line.series(SICONFI_UNION_ID), "${line.statement.annex}/${line.accounts.last().first}/$SICONFI_UNION_ID", "União: ${line.title}${INCLUDES[line.slug].orEmpty()}, ${line.statement.label}",
                "union-${line.slug}", SICONFI_DCA_UNION.id, Frequency.YEARLY, Transformation.NONE, reais, PLACE,
            )
        },
        services = listOf(SiconfiUnionDcaService(SICONFI_DCA_UNION, api, descriptors)),
    )
}

private fun unionReports(url: String): PortfolioPart {
    val api = Distribution("stn-siconfi-rgf-union-api", SICONFI_RGF_UNION.id, "Siconfi API, endpoint rgf, of the Union", url)
    val first = UNION_RGF_LINES.minOf { it.years.first }
    val descriptors = UNION_RGF_LINES.map { line ->
        SeriesDescriptor(
            line.series(SICONFI_UNION_ID), api.id, YearsFrom(line.years.first), AfterPeriodEnds(Duration.ofDays(20), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(first, 1, 1)), RevisionPolicy(RevisionScope.Latest(3), Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(SICONFI_RGF_UNION),
        distributions = listOf(api),
        indicators = UNION_RGF_LINES.map {
            Indicator(
                "union-${it.slug}", "UNION_${it.slug.uppercase().replace('-', '_')}", it.name, STN.id,
                "${it.title}: the Union's figure at the end of the year, by the rules of that year, as declared in the fiscal management report of its executive branch. $FISCAL_LAW",
            )
        },
        series = UNION_RGF_LINES.map { line ->
            Series(
                line.series(SICONFI_UNION_ID), "${line.externalCode}/$SICONFI_UNION_ID", "União: ${line.title}${INCLUDES[line.slug].orEmpty()}, from the year's last fiscal management report",
                "union-${line.slug}", SICONFI_RGF_UNION.id, Frequency.YEARLY, Transformation.NONE, if (line.percent) Units.percent else reais, PLACE,
            )
        },
        services = listOf(SiconfiUnionRgfService(SICONFI_RGF_UNION, api, descriptors)),
    )
}

/** The Union's accounts of one year per request. They had 2,721 to 5,937 rows, so from 2017 they come in two pages. */
internal class SiconfiUnionDcaService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>) :
    SiconfiService(dataset, distribution, series, "stn-siconfi-dca-union", UNION_DCA_LINES, UNION_DCA_LINES.minOf { it.years.first }, "accounts", UNION) {
    override fun path(year: Int, state: String) = "/dca?an_exercicio=$year&id_ente=$state"
}

/** The report of the federal executive for the last four months of one year per request. */
internal class SiconfiUnionRgfService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>) :
    SiconfiService(dataset, distribution, series, "stn-siconfi-rgf-union", UNION_RGF_LINES, UNION_RGF_LINES.minOf { it.years.first }, "fiscal management report", UNION) {
    override fun path(year: Int, state: String) =
        "/rgf?an_exercicio=$year&in_periodicidade=Q&nr_periodo=3&co_tipo_demonstrativo=RGF&co_poder=E&id_ente=$state"

    override fun isAsked(item: JsonNode) =
        item.path("periodicidade").asText() == "Q" && item.path("periodo").asText() == "3" && item.path("co_poder").asText() == "E" && item.path("esfera").asText() == "U"

    override fun isRead(item: JsonNode) = item.path("anexo").asText() != PERSONNEL_ANNEX || item.path("rotulo").asText() == EXECUTIVE_TABLE

    /** Reports until 2016 have no label. */
    override fun oddity(item: JsonNode): String? {
        val label = item.path("rotulo")
        return "A label we do not know".takeIf { !label.isNull && label.asText() != "Padrão" && label.asText() != EXECUTIVE_TABLE }
    }
}
