package observatorio.connectors

import com.fasterxml.jackson.databind.JsonNode
import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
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
internal val SICONFI_RGF = Dataset(
    "stn-siconfi-rgf", "RGF", "Siconfi: Relatório de Gestão Fiscal do Poder Executivo dos estados e do Distrito Federal", STN.id, "https://siconfi.tesouro.gov.br",
)

/** The first year the API serves: 2014 is empty. */
private const val FIRST_REPORTS = 2015

/** The first year whose personnel ratio is over adjusted revenue. */
private const val PERSONNEL_ADJUSTED = 2017

/** The first year whose debt ratio is over adjusted revenue. */
private const val DEBT_ADJUSTED = 2020

private const val DEBT = "RGF-Anexo 02"
private const val PERSONNEL = "RGF-Anexo 01"

/** The other columns of the debt annex are earlier positions: the end of the year before, and of the first two four-month periods. */
private const val YEAR_END = "Até o 3º Quadrimestre"

private const val AMOUNT = "Valor"
private const val OVER_REVENUE = "% sobre a RCL"
private const val OVER_ADJUSTED = "% sobre a RCL Ajustada"

/** A figure of the report. [measure] is what the source calls it, and part of the series' external code. */
internal class RgfLine(
    val slug: String, annex: String, column: String, val measure: String, override val name: String, val title: String,
    code: String, names: List<String>, val percent: Boolean = false, override val years: IntRange = FIRST_REPORTS..Int.MAX_VALUE,
) : SiconfiLine {
    override val columns = setOf(annex to column)
    override val accounts = names.map { code to it }
    val externalCode = "$annex/$code/$measure"

    override fun series(state: String) = "stn-siconfi-rgf-$slug-${siconfiPlace(state)}"
}

/** Total personnel expenditure. Lines were added above it and taken away, and its number moved with them. */
private val DTP = listOf(
    "DESPESA TOTAL COM PESSOAL - DTP (V) = (III a + III b)", // 2015 and 2016
    "DESPESA TOTAL COM PESSOAL - DTP (VII) = (IIIa + IIIb)", // 2017 to 2019
    "DESPESA TOTAL COM PESSOAL - DTP (VIII) = (IIIa + IIIb)", // 2020 to 2023
    "DESPESA TOTAL COM PESSOAL - DTP (VI) = (IIIa + IIIb)", // 2024 and 2025
)

/**
 * Names as seen in 47 reports for the third four-month period: São Paulo in every year from 2015 to 2025, and Acre, Amapá, the
 * Federal District, Espírito Santo, Mato Grosso, Minas Gerais, Pará, Rio de Janeiro, Rio Grande do Norte, Rio Grande do Sul and
 * Roraima in two to six of them each. In one year all states have the same names, and every year has at least two states.
 *
 * The codes never changed. What a ratio is a share of did, so each side of that is a series of its own:
 *
 * - Personnel: net current revenue in 2015 and 2016, and then the same without what the Union transfers for individual amendments
 *   to its budget. From 2020 it also leaves out those for state delegations' amendments, and in 2023 pay of health agents: the
 *   series has the revenue that the year's rules prescribe.
 * - Debt: net current revenue until 2019, and then the same without the transfers for individual amendments only.
 */
internal val RGF_LINES: List<RgfLine> = listOf(
    RgfLine("debt-consolidated", DEBT, YEAR_END, "Saldo", "Dívida Consolidada", "Consolidated debt", "DividaConsolidada", listOf("DÍVIDA CONSOLIDADA - DC (I)")),
    RgfLine(
        "debt-consolidated-net", DEBT, YEAR_END, "Saldo", "Dívida Consolidada Líquida", "Consolidated debt, net of cash and other financial assets",
        "DividaConsolidadaLiquida", listOf("DÍVIDA CONSOLIDADA LÍQUIDA (DCL) (III) = (I - II)"),
    ),
    RgfLine(
        "net-current-revenue", DEBT, YEAR_END, "Saldo", "Receita Corrente Líquida", "Net current revenue of the year",
        "RGF2ReceitaCorrenteLiquida", listOf("RECEITA CORRENTE LÍQUIDA - RCL", "RECEITA CORRENTE LÍQUIDA - RCL (IV)"), // the second from 2020
    ),
    RgfLine(
        "net-current-revenue-adjusted-debt", DEBT, YEAR_END, "Saldo", "Receita Corrente Líquida ajustada para os limites de endividamento",
        "Net current revenue of the year, adjusted for the limits on debt", "ReceitaCorrenteLiquidaAjustadaParaCalculoDosLimitesDeEndividamento",
        listOf(
            "= RECEITA CORRENTE LÍQUIDA AJUSTADA PARA PARA CÁLCULO DOS LIMITES DE ENDIVIDAMENTO (VI) = (IV - V)", // 2020, with the word twice
            "= RECEITA CORRENTE LÍQUIDA AJUSTADA PARA CÁLCULO DOS LIMITES DE ENDIVIDAMENTO (VI) = (IV - V)", // 2021 to 2023
            "RECEITA CORRENTE LÍQUIDA AJUSTADA PARA CÁLCULO DOS LIMITES DE ENDIVIDAMENTO (VI) = (IV - V)", // 2024 and 2025
        ),
        years = DEBT_ADJUSTED..Int.MAX_VALUE,
    ),
    RgfLine(
        "debt-consolidated-net-ratio-2015-2019", DEBT, YEAR_END, "% sobre a RCL", "Dívida Consolidada Líquida sobre a RCL",
        "Net consolidated debt as a share of net current revenue (reports until 2019)", "PercentualDaDCLSobreARCL", listOf("% da DCL sobre a RCL (III/RCL)"),
        percent = true, years = FIRST_REPORTS until DEBT_ADJUSTED,
    ),
    RgfLine(
        "debt-consolidated-net-ratio", DEBT, YEAR_END, "% sobre a RCL Ajustada", "Dívida Consolidada Líquida sobre a RCL ajustada",
        "Net consolidated debt as a share of net current revenue adjusted for the limits on debt", "PercentualDaDCLSobreARCL",
        listOf("% da DCL sobre a RCL AJUSTADA (III/VI)"), percent = true, years = DEBT_ADJUSTED..Int.MAX_VALUE,
    ),
    RgfLine(
        "net-current-revenue-adjusted-personnel", PERSONNEL, AMOUNT, AMOUNT, "Receita Corrente Líquida ajustada para os limites da despesa com pessoal",
        "Net current revenue of the year, adjusted for the limits on personnel expenditure", "ReceitaCorrenteLiquidaAjustada",
        listOf(
            "= RECEITA CORRENTE LÍQUIDA AJUSTADA (VI)", // 2017 to 2019
            "= RECEITA CORRENTE LÍQUIDA AJUSTADA PARA CÁLCULO DOS LIMITES DA DESPESA COM PESSOAL (VII) = (IV - V - VI)", // 2020 to 2023
            "= RECEITA CORRENTE LÍQUIDA AJUSTADA PARA CÁLCULO DOS LIMITES DA DESPESA COM PESSOAL (V)", // 2024 and 2025
        ),
        years = PERSONNEL_ADJUSTED..Int.MAX_VALUE,
    ),
    RgfLine(
        "personnel-executive", PERSONNEL, AMOUNT, AMOUNT, "Despesa Total com Pessoal do Poder Executivo",
        "Total personnel expenditure of the executive branch in the year, as counted for its limit", "DespesaComPessoalTotal", DTP,
    ),
    RgfLine(
        "personnel-executive-ratio-2015-2016", PERSONNEL, OVER_REVENUE, OVER_REVENUE, "Despesa Total com Pessoal do Poder Executivo sobre a RCL",
        "Personnel expenditure of the executive branch as a share of net current revenue (reports until 2016)", "DespesaComPessoalTotal", DTP,
        percent = true, years = FIRST_REPORTS until PERSONNEL_ADJUSTED,
    ),
    RgfLine(
        "personnel-executive-ratio", PERSONNEL, OVER_ADJUSTED, OVER_ADJUSTED, "Despesa Total com Pessoal do Poder Executivo sobre a RCL ajustada",
        "Personnel expenditure of the executive branch as a share of net current revenue adjusted for the limits on it", "DespesaComPessoalTotal", DTP,
        percent = true, years = PERSONNEL_ADJUSTED..Int.MAX_VALUE,
    ),
)

/**
 * The year's last report of each state's executive branch.
 *
 * A report comes every four months, and [Frequency] has no such step. The third one stands for the year by itself: debt is the
 * position at 31 December, and revenue and personnel expenditure are sums over twelve months, which there are those of the year.
 * The first two reports of a year are left out, because their twelve months are not those of any period we can name.
 */
internal fun fiscalReports(url: String): PortfolioPart {
    val api = Distribution("stn-siconfi-rgf-api", SICONFI_RGF.id, "Siconfi API, endpoint rgf", url)
    val all = STATES.flatMap { state -> RGF_LINES.map { state to it } }
    // The law gives thirty days. Minas Gerais delivered 2024 on 2025-01-30. The range, and how often reports are corrected, are our
    // estimates: Rio de Janeiro's report for 2024 was corrected on 2025-06-18, and São Paulo's on 2025-05-28.
    val descriptors = all.map { (state, line) ->
        SeriesDescriptor(
            line.series(state.first), api.id, YearsFrom(line.years.first), AfterPeriodEnds(Duration.ofDays(20), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(FIRST_REPORTS, 1, 1), line.years.last.takeIf { it != Int.MAX_VALUE }?.let { LocalDate.of(it, 1, 1) }),
            RevisionPolicy(RevisionScope.Latest(3), Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(SICONFI_RGF),
        distributions = listOf(api),
        indicators = RGF_LINES.map {
            Indicator(
                "state-${it.slug}", "STATE_${it.slug.uppercase().replace('-', '_')}", it.name, STN.id,
                "${it.title}: a state's figure at the end of the year, by the rules of that year, as declared in the fiscal management report of its executive branch",
            )
        },
        series = all.map { (state, line) ->
            val (code, name) = state
            Series(
                line.series(code), "${line.externalCode}/$code", "$name: ${line.title}, from the year's last fiscal management report", "state-${line.slug}", SICONFI_RGF.id,
                Frequency.YEARLY, Transformation.NONE, if (line.percent) Units.percent else reais,
                listOf(Dimension.geography(GeographyScheme.STATE, code, name), Dimension("institutional-sector", "observatorio-sector", "state-governments", "Governos Estaduais")),
            )
        },
        services = listOf(SiconfiRgfService(SICONFI_RGF, api, descriptors)),
        onRequest = true,
    )
}

/**
 * One state's report for the last four months of one year per request, with all annexes: about 180 to 1,900 rows.
 *
 * - Without the filter by annex one request answers for both annexes that we read. The rows are the same as with it.
 * - Figures are left out by some states. In 2017 Amapá's deductions exceeded its debt, and its net debt is not in the report. It
 *   is reported as missing and not worked out from the others.
 * - Each report also repeats the position of the year before, sometimes corrected. We keep what the year's own report says.
 */
internal class SiconfiRgfService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>) :
    SiconfiService(dataset, distribution, series, "stn-siconfi-rgf", RGF_LINES, FIRST_REPORTS, "fiscal management report") {
    override fun path(year: Int, state: String) =
        "/rgf?an_exercicio=$year&in_periodicidade=Q&nr_periodo=3&co_tipo_demonstrativo=RGF&co_poder=E&id_ente=$state"

    override fun isAsked(item: JsonNode) = item.path("periodicidade").asText() == "Q" && item.path("periodo").asText() == "3" && item.path("co_poder").asText() == "E"

    /** Most reports until 2016 have no label. */
    override fun oddity(item: JsonNode) = "A label we do not know".takeIf { item.path("rotulo").let { !it.isNull && it.asText() != "Padrão" } }
}
