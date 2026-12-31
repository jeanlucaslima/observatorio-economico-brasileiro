package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneOffset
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
import observatorio.knowledge.Source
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
 * Ipeadata republishes the series of many producers, and figures are to be read from their producer. So only series
 * whose stated source is Ipea itself are read here, and only those Ipea computes: none of them is independent
 * evidence of the figures of IBGE or others that they are computed from.
 *
 * One exception: the national admissions, separations and balance of the Novo CAGED. The Ministry of Labour's
 * workbooks after May 2024 are only on Google Drive, whose robots.txt forbids fetching them, so Ipea's republication
 * is read. Their indicators name the Ministry as producer; Ipea is the publisher of the dataset they are read in.
 * Ipea's metadata state the source as "Min. Economia/SEPRT/Novo Caged", the Ministry's former name. The series start
 * in January 2020 and are not to be joined to the old CAGED.
 *
 * "Com ajuste" and "sem ajuste" there are not seasonal adjustment: the adjusted figures count the declarations
 * employers delivered late ("Os valores ajustados consideram as declarações entregues fora do prazo").
 *
 * Terms, as the portal states them: "Os dados disponibilizados no Ipeadata são de uso público. É permitida sua
 * reprodução e utilização em tabelas, gráficos, mapas e textos, desde que o Ipeadata seja citado."
 *
 * Ipea's own notes on the industrial indicators say that updates may change earlier figures.
 */

private val IPEA = Source("ipea", "IPEA", "Instituto de Pesquisa Econômica Aplicada", "https://www.ipea.gov.br")

private val DATASET = Dataset(
    "ipea-ipeadata", "IPEADATA", "Ipeadata, séries elaboradas pelo Ipea", IPEA.id, "https://www.ipeadata.gov.br",
    "Uso público; reprodução e utilização permitidas desde que o Ipeadata seja citado",
)

private object IpeaUnits {
    val reais = MeasurementUnit("brl", "Reais", "R$")
    val peopleThousand = MeasurementUnit("thousand-people", "Thousands of people", "thousand people")
    val index1995 = MeasurementUnit("index-1995-100", "Index, 1995 average = 100", "index")
    val index2012 = MeasurementUnit("index-2012-100", "Index, 2012 average = 100", "index")
    val indexDecember2012 = MeasurementUnit("index-2012-12", "Index, December 2012 = 100", "index")
    val giniPoints = MeasurementUnit("gini-0-100", "Gini coefficient, from 0 to 100", "Gini")
    val ratio = MeasurementUnit("ratio", "Ratio", "ratio")
    val dollarsPpp = MeasurementUnit("usd-ppp", "US dollars at purchasing power parity", "US$ PPP")

    // The source moves the price base forward as time passes and restates the whole series.
    val reaisOfLatestMonth = MeasurementUnit("brl-latest-month-prices", "Reais at prices of the latest month, restated by the source", "R$")
    val reaisOfLatestYear = MeasurementUnit("brl-latest-year-prices", "Reais at prices of the latest year, restated by the source", "R$")
    val reaisMillionOfLatestYear =
        MeasurementUnit("brl-million-latest-year-prices", "Millions of reais at prices of the latest year, restated by the source", "R$ mi")
}

/** What Ipea's metadata says of a series' unit and multiplier (UNINOME and MULNOME, blank for none), and what we record. */
internal class IpeaUnit(val unit: MeasurementUnit, val stated: Regex, val multiplier: String = "")

private fun stated(unit: MeasurementUnit, text: String, multiplier: String = "") = IpeaUnit(unit, Regex(Regex.escape(text)), multiplier)

private val NO_UNIT = "-"
private val INDEX_1995 = stated(IpeaUnits.index1995, NO_UNIT)
private val INDEX_2012 = stated(IpeaUnits.index2012, NO_UNIT)
private val PERCENT = stated(Units.percent, "(%)")
private val PERCENT_A_MONTH = stated(Units.percentPerMonth, "(% a.m.)")
private val REAIS_A_YEAR_STATED = Regex("""R\$ de \d{4}""")

/** A series. [name] is SERNOME as Ipea wrote it on 2026-12-30, and [from] the first period it served then. */
internal class IpeaEntry(
    val code: String,
    val name: String,
    val indicator: Indicator,
    val title: String,
    val unit: IpeaUnit,
    val dimensions: List<Dimension>,
    val from: String,
    val frequency: Frequency = Frequency.MONTHLY,
    val transformation: Transformation = Transformation.NONE,
    /** The usual days from the end of a period to its publication. Our estimate. */
    val lag: LongRange,
    /** FNTSIGLA, the source Ipea's metadata state: Ipea itself unless the series is one of the exceptions above. */
    val source: String = "IPEA",
) {
    val id = "ipea-" + code.lowercase().replace(Regex("[^a-z0-9]"), "-")
}

private fun indicator(id: String, name: String, description: String) = Indicator(id, id.uppercase().replace('-', '_'), name, IPEA.id, description)

private val CAPITAL_FORMATION = indicator(
    "ipea-gfcf-indicator", "Indicador Ipea de Formação Bruta de Capital Fixo",
    "Ipea's monthly volume indicator of gross fixed capital formation: the apparent consumption of capital goods and an " +
        "indicator of construction, weighted",
)
private val APPARENT_CONSUMPTION = indicator(
    "ipea-apparent-consumption", "Consumo aparente de bens industriais",
    "Ipea's volume index of apparent consumption: domestic production plus imports less exports",
)
private val INFLATION_BY_INCOME = indicator(
    "ipea-inflation-by-income", "Inflação por faixa de renda",
    "Ipea's monthly inflation for six brackets of family income, from IBGE's price changes weighted by the budgets of each bracket. " +
        "The brackets are stated in family income of June 2021, from below R$ 1,808.79 (very low) to above R$ 17,764.49 (high)",
)
private val REAL_MINIMUM_WAGE = indicator(
    "ipea-real-minimum-wage", "Salário mínimo real",
    "The minimum wage deflated by Ipea to reais of the latest month (INPC since April 1979, older price indexes before). " +
        "Where regions had different minimum wages, the highest",
)
private val MINIMUM_WAGE_PPP = indicator(
    "ipea-minimum-wage-ppp", "Salário mínimo em paridade do poder de compra (PPC)",
    "What the goods bought with a Brazilian minimum wage cost in the United States, by Ipea's conversion on the World Bank's 2011 rate",
)
private val ICTI = indicator(
    "ipea-it-cost-index", "Índice de Custo da Tecnologia da Informação (ICTI)",
    "Ipea's index of the costs of the information technology sector",
)
private const val SURVEYS = "Estimated by Ipea from IBGE's PNAD, spliced to the PNAD Contínua from 2012; 2000 and 2010 are not given"
private val GINI = indicator(
    "ipea-gini-household-income", "Coeficiente de Gini da renda domiciliar per capita",
    "Gini coefficient, times 100, of household income per head from all sources. $SURVEYS",
)
private val PALMA = indicator(
    "ipea-palma-household-income", "Razão de Palma da renda domiciliar per capita",
    "Income share of the richest 10% over that of the poorest 40%. $SURVEYS",
)
private val POVERTY = indicator(
    "ipea-poverty-headcount", "Proporção de pessoas abaixo da linha de pobreza",
    "Share of people whose household income per head is under an international line in dollars a day at 2021 purchasing power parity. $SURVEYS",
)
private val MEAN_INCOME = indicator(
    "ipea-mean-household-income", "Média da renda domiciliar per capita",
    "Mean monthly household income per head from all sources, at prices of the latest year. $SURVEYS",
)
private const val CAPITAL = "Ipea's estimate (Texto para discussão 2580), in reais of the latest year by the deflator of capital formation"
private val CAPITAL_STOCK = indicator("ipea-net-capital-stock", "Estoque líquido de capital fixo", "Net fixed capital stock. $CAPITAL")
private val GROSS_INVESTMENT = indicator("ipea-gross-fixed-investment", "Investimento bruto em capital fixo", "Gross fixed investment. $CAPITAL")
private val DEPRECIATION = indicator("ipea-capital-depreciation", "Depreciação do capital fixo", "Depreciation of fixed capital. $CAPITAL")
private val NET_INVESTMENT = indicator("ipea-net-fixed-investment", "Investimento líquido em capital fixo", "Net fixed investment. $CAPITAL")

private const val MONTHLY_ESTIMATE = "Ipea's unofficial estimate for exact calendar months, from the PNAD Contínua's moving quarters (Nota técnica 62)"
private val UNEMPLOYMENT = indicator("ipea-monthly-unemployment-rate", "Taxa de desocupação mensalizada", "Unemployment rate. $MONTHLY_ESTIMATE")
private val EMPLOYED = indicator("ipea-monthly-employed", "Pessoas ocupadas, série mensalizada", "People in work. $MONTHLY_ESTIMATE")
private val PARTICIPATION = indicator(
    "ipea-monthly-participation-rate", "Taxa de participação na força de trabalho mensalizada", "Labour force participation rate. $MONTHLY_ESTIMATE",
)
private val MEAN_EARNINGS = indicator(
    "ipea-monthly-mean-earnings", "Rendimento médio habitual mensalizado",
    "Mean usual earnings from all jobs, in current reais. $MONTHLY_ESTIMATE",
)
private val EARNINGS_MASS = indicator(
    "ipea-monthly-earnings-mass", "Massa de rendimento habitual mensalizada",
    "Sum of the usual earnings from all jobs, in current reais. $MONTHLY_ESTIMATE",
)

private val CAGED_NOTE =
    "Employees hired under the CLT, for an indefinite or fixed term, including probation and intermittent work, as the " +
        "Ministry of Labour records them in the Novo CAGED. A count of hirings and separations, not of persons. Republished by Ipeadata"

private fun cagedIndicator(id: String, name: String, what: String) = Indicator(id, id.uppercase().replace('-', '_'), name, MTE.id, "$what. $CAGED_NOTE")

private val CAGED_ADMISSIONS = cagedIndicator("caged-admissions", "Admissões (Novo Caged)", "Admissions to formal employment in the month")
private val CAGED_SEPARATIONS = cagedIndicator("caged-separations", "Desligamentos (Novo Caged)", "Separations from formal employment in the month")
private val CAGED_BALANCE = cagedIndicator("caged-balance", "Saldo de empregos formais (Novo Caged)", "Admissions less separations in the month")

private const val CAGED_SOURCE = "Min. Economia/SEPRT/Novo Caged"

/** A flow of the month, on time (`N12`, "sem ajuste") and with the late declarations (`NAJU12`, "com ajuste"). */
private fun caged(stem: String, word: String, indicator: Indicator, what: String) = listOf(
    Triple("N12", "sem", "without-late" to "Sem declarações fora do prazo"),
    Triple("NAJU12", "com", "with-late" to "Com declarações fora do prazo"),
).map { (suffix, ajuste, declarations) ->
    val (code, label) = declarations
    IpeaEntry(
        "CAGED12_$stem$suffix", "Empregados - $word - $ajuste ajuste - novo Caged", indicator,
        "$what (Novo Caged, Ministry of Labour), ${if (ajuste == "com") "including" else "without"} late declarations, not seasonally adjusted",
        stated(Units.count, "Pessoa"),
        listOf(Dimension("declarations", "observatorio-caged-declarations", code, label), UNADJUSTED),
        "2020-01", lag = 25L..70L, source = CAGED_SOURCE,
    )
}

private fun dimension(name: String, code: String, label: String) = Dimension(name, "observatorio-ipea-$name", code, label)

private fun investment(code: String, name: String, what: String, component: Dimension, adjustment: Dimension) = IpeaEntry(
    code, name, CAPITAL_FORMATION, "Ipea indicator of gross fixed capital formation, $what", INDEX_1995,
    listOf(component, adjustment), "1996-01", lag = 35L..100L,
)

private val ALL_INVESTMENT = dimension("capital-formation-component", "total", "Total")
private val CONSTRUCTION = dimension("capital-formation-component", "construction", "Construção civil")

/** The index of a group of goods, not adjusted and adjusted. The code of the second is that of the first with DESSAZ. */
private fun consumption(stem: String, group: String, label: String, what: String, name: String, from: String, adjustedName: String) =
    listOf(
        Triple("GAC12_${stem}12", "$name - índice real (média 2012 = 100)", UNADJUSTED),
        Triple("GAC12_${stem}DESSAZ12", adjustedName, ADJUSTED),
    ).map { (code, stated, adjustment) ->
        IpeaEntry(
            code, stated, APPARENT_CONSUMPTION,
            "Apparent consumption, $what, ${if (adjustment == ADJUSTED) "seasonally adjusted" else "not seasonally adjusted"}",
            INDEX_2012, listOf(dimension("goods-group", group, label), adjustment), from, lag = 35L..100L,
        )
    }

/**
 * The name of three adjusted series says "média 2002 = 100", against their own comment and figures, whose 2012 average
 * is 100 (99.8 to 100.0 on 2026-12-30). [nameYear] is what the name says.
 */
private fun consumptionOf(stem: String, group: String, label: String, what: String, name: String, from: String, nameYear: Int = 2012) =
    consumption(stem, group, label, what, name, from, "$name - índice real dessazonalizado (média $nameYear = 100)")

private fun inflation(bracket: Int, code: String, label: String, what: String) = IpeaEntry(
    "DIMAC12_INF$bracket", "Inflação - faixa de renda - renda ${label.lowercase()}", INFLATION_BY_INCOME,
    "Monthly inflation of families of $what income", PERCENT_A_MONTH, listOf(dimension("income-bracket", code, "Renda ${label.lowercase()}")),
    "2006-07", transformation = Transformation.CHANGE_ON_PREVIOUS_PERIOD, lag = 8L..60L,
)

private fun yearly(
    code: String, name: String, indicator: Indicator, title: String, unit: IpeaUnit, from: String, lag: LongRange,
    dimensions: List<Dimension> = emptyList(),
) = IpeaEntry(code, name, indicator, title, unit, dimensions, from, Frequency.YEARLY, lag = lag)

private val SURVEY_LAG = 100L..280L

private fun social(code: String, name: String, indicator: Indicator, title: String, unit: IpeaUnit, dimensions: List<Dimension> = emptyList()) =
    yearly(code, name, indicator, title, unit, "1995-01", SURVEY_LAG, dimensions)

private fun capital(code: String, name: String, indicator: Indicator, title: String, from: String = "1947-01") = yearly(
    "DIMAC_CF$code", "Capital fixo – $name – total", indicator, title,
    IpeaUnit(IpeaUnits.reaisMillionOfLatestYear, REAIS_A_YEAR_STATED, "milhões"), from, 150L..320L,
)

private fun survey(
    code: String, name: String, indicator: Indicator, title: String, unit: IpeaUnit, adjustment: Dimension,
) = IpeaEntry(
    code, name, indicator, "$title, Ipea's unofficial monthly estimate from IBGE's quarterly survey, ${if (adjustment == ADJUSTED) "seasonally adjusted" else "not seasonally adjusted"}",
    unit, listOf(adjustment), "2012-01", lag = 25L..80L,
)

internal val IPEA_SERIES: List<IpeaEntry> = buildList {
    addAll(caged("ADMIS", "admissões", CAGED_ADMISSIONS, "Formal job admissions"))
    addAll(caged("DESLIG", "demissões", CAGED_SEPARATIONS, "Formal job separations"))
    addAll(caged("SALDO", "saldo", CAGED_BALANCE, "Net formal jobs, admissions less separations"))

    add(investment("GAC12_INDFBCF12", "Indicador IPEA de FBCF - índice real (média 1995 = 100)", "total, not seasonally adjusted", ALL_INVESTMENT, UNADJUSTED))
    add(
        investment(
            "GAC12_INDFBCFDESSAZ12", "Indicador IPEA de FBCF - índice real dessazonalizado (média 1995 = 100)", "total, seasonally adjusted",
            ALL_INVESTMENT, ADJUSTED,
        ),
    )
    add(
        investment(
            "GAC12_INDFBCFCC12", "Indicador IPEA de FBCF - construção civil - índice real (média1995 = 100)",
            "construction, not seasonally adjusted", CONSTRUCTION, UNADJUSTED,
        ),
    )
    add(
        investment(
            "GAC12_INDFBCFCCDESSAZ12", "Indicador IPEA de FBCF - construção civil - índice real dessazonalizado (média 1995 = 100)",
            "construction, seasonally adjusted", CONSTRUCTION, ADJUSTED,
        ),
    )

    addAll(
        consumption(
            "FBKFCAMI", "capital-goods", "Bens de capital", "capital goods (machinery and equipment)", "Consumo aparente - bens de capital",
            "1995-01", "Consumo aparente - bens de capital - índice dessazonalizado (média 2012 = 100)",
        ),
    )
    addAll(consumptionOf("CAIG", "general-industry", "Indústria geral", "all industry", "Consumo aparente - indústria geral", "1998-01"))
    addAll(consumptionOf("CAIT", "manufacturing", "Indústria de transformação", "manufactures", "Consumo aparente - indústria de transformação", "1998-01", 2002))
    addAll(consumptionOf("CAIEX", "mining", "Indústria extrativa", "mining and quarrying", "Consumo aparente - indústria extrativa", "1998-01", 2002))
    addAll(consumptionOf("CABC", "consumer-goods", "Bens de consumo", "consumer goods", "Consumo aparente - bens de consumo", "1995-01"))
    addAll(consumptionOf("CABCD", "durable-consumer-goods", "Bens de consumo duráveis", "durable consumer goods", "Consumo aparente - bens de consumo duráveis", "1995-01"))
    addAll(
        consumptionOf(
            "CABCND", "non-durable-consumer-goods", "Bens de consumo semi e não duráveis", "semi-durable and non-durable consumer goods",
            "Consumo aparente - bens de consumo semi e não duráveis", "1995-01", 2002,
        ),
    )
    addAll(consumptionOf("CABI", "intermediate-goods", "Bens intermediários", "intermediate goods", "Consumo aparente - bens intermediários", "1995-01"))

    add(inflation(1, "very-low", "muito baixa", "very low"))
    add(inflation(2, "low", "baixa", "low"))
    add(inflation(3, "lower-middle", "média-baixa", "lower middle"))
    add(inflation(4, "middle", "média", "middle"))
    add(inflation(5, "upper-middle", "média-alta", "upper middle"))
    add(inflation(6, "high", "alta", "high"))

    add(
        IpeaEntry(
            "GAC12_SALMINRE12", "Salário mínimo real", REAL_MINIMUM_WAGE, "Real minimum wage, at prices of the latest month",
            stated(IpeaUnits.reaisOfLatestMonth, "R$ (do último mês)"), emptyList(), "1940-07", lag = 5L..45L,
        ),
    )
    add(
        IpeaEntry(
            "GAC12_SALMINDOL12", "Salário mínimo - paridade do poder de compra (PPC)", MINIMUM_WAGE_PPP,
            "Minimum wage in dollars at purchasing power parity", stated(IpeaUnits.dollarsPpp, "US$"), emptyList(), "1940-07", lag = 5L..60L,
        ),
    )
    add(
        IpeaEntry(
            "DIMAC12_ICTI2", "Índice de custos da tecnologia da informação (ICTI) -  taxa de variação", ICTI,
            "IT cost index (ICTI), monthly change", PERCENT_A_MONTH, emptyList(), "2013-01",
            transformation = Transformation.CHANGE_ON_PREVIOUS_PERIOD, lag = 10L..70L,
        ),
    )
    add(
        IpeaEntry(
            "DIMAC12_ICTI3", "Índice de custo da tecnologia da informação (ICTI) - índice (dez.2012 = 100)", ICTI,
            "IT cost index (ICTI)", stated(IpeaUnits.indexDecember2012, NO_UNIT), emptyList(), "2013-01", lag = 10L..70L,
        ),
    )

    add(social("PNADS_GINI", "Coeficiente de Gini da renda domiciliar per capita de todas as fontes", GINI, "Gini coefficient of household income per head", stated(IpeaUnits.giniPoints, NO_UNIT)))
    add(social("PNADS_PALMA", "Razão de Palma da renda domiciliar per capita de todas as fontes", PALMA, "Palma ratio of household income per head", stated(IpeaUnits.ratio, NO_UNIT)))
    listOf("300" to "3.00", "830" to "8.30").forEach { (code, line) ->
        add(
            social(
                "PNADS_PERCPOBRE$code", "Proporção de pessoas abaixo da linha de pobreza de PPC$${line.replace('.', ',')}", POVERTY,
                "Share of people under the poverty line of PPP$ $line a day", PERCENT,
                listOf(dimension("poverty-line", "ppp2021-$code", "PPC$ $line por dia (2021)")),
            ),
        )
    }
    add(
        social(
            "PNADS_RENDAMEDIA", "Média da renda domiciliar per capita de todas as fontes", MEAN_INCOME,
            "Mean monthly household income per head, at prices of the latest year", stated(IpeaUnits.reaisOfLatestYear, "R$ (último ano)"),
        ),
    )

    add(capital("ELCTOT", "estoque líquido de capital", CAPITAL_STOCK, "Net fixed capital stock"))
    add(capital("INVBRTOT", "investimento bruto", GROSS_INVESTMENT, "Gross fixed investment (Ipea capital stock accounts)", "1980-01"))
    add(capital("DPRTOT", "depreciação", DEPRECIATION, "Depreciation of fixed capital"))
    add(capital("INVLQTOT", "investimento líquido", NET_INVESTMENT, "Net fixed investment"))

    add(survey("PNADC12_TDESOCM12", "Taxa de desocupação - mensalizada", UNEMPLOYMENT, "Unemployment rate", PERCENT, UNADJUSTED))
    add(survey("PNADC12_TDESOCMD12", "Taxa de desocupação - mensalizada dessazonalizada", UNEMPLOYMENT, "Unemployment rate", PERCENT, ADJUSTED))
    add(survey("PNADC12_POMD12", "Pessoas ocupadas - mensalizada dessazonalizada", EMPLOYED, "People in work", stated(IpeaUnits.peopleThousand, "Pessoa", "mil"), ADJUSTED))
    add(survey("PNADC12_TPARTMD12", "Taxa de participação na força de trabalho - mensalizada dessazonalizada", PARTICIPATION, "Labour force participation rate", PERCENT, ADJUSTED))
    add(
        survey(
            "PNADC12_RTHMD12", "Rendimento médio de todos os trabalhos habituais mensais - mensalizada dessazonalizada", MEAN_EARNINGS,
            "Mean usual earnings, current prices", stated(IpeaUnits.reais, "R$"), ADJUSTED,
        ),
    )
    add(
        survey(
            "PNADC12_MRTHMD12", "Massa de rendimento de todos os trabalhos habituais mensais - mensalizada dessazonalizada", EARNINGS_MASS,
            "Total usual earnings, current prices", stated(Units.brlMillion, "R$", "milhões"), ADJUSTED,
        ),
    )
}

internal fun ipeadata(url: String = "https://www.ipeadata.gov.br/api/odata4"): PortfolioPart {
    val api = Distribution("ipeadata-odata", DATASET.id, "Ipeadata OData service", url)
    val descriptors = IPEA_SERIES.map {
        SeriesDescriptor(
            it.id, api.id, if (it.frequency == Frequency.YEARLY) EveryMonths.YEARLY else EveryMonths.MONTHLY,
            AfterPeriodEnds(Duration.ofDays(it.lag.first), Duration.ofDays(it.lag.last), KNOWLEDGE_ZONE),
            HistoricalCoverage(YearMonth.parse(it.from).atDay(1)),
            RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(24),
        )
    }
    return PortfolioPart(
        sources = listOf(IPEA, MTE),
        datasets = listOf(DATASET),
        distributions = listOf(api),
        indicators = IPEA_SERIES.map { it.indicator }.distinct(),
        series = IPEA_SERIES.map {
            Series(it.id, it.code, it.title, it.indicator.id, DATASET.id, it.frequency, it.transformation, it.unit.unit, BRAZIL + it.dimensions)
        },
        services = listOf(IpeadataService(DATASET, api, descriptors, IPEA_SERIES)),
        // Two requests a series, and the figures change monthly at most.
        onRequest = true,
    )
}

/**
 * Two requests a series: `Metadados('CODE')`, which says the source, periodicity, unit and multiplier, and
 * `ValoresSerie(SERCODIGO='CODE')`, which gives the whole history. The second says none of those, and the service fails
 * (500) when asked to expand one into the other.
 *
 * - `VALDATA` is the first day of the period, at midnight of Brazil, with an offset of -03:00 or -02:00 (summer time).
 * - `NIVNOME` and `TERCODIGO` are empty in the series read here, which are of the whole country.
 * - A null `VALVALOR` is taken as no value. None was seen on 2026-12-30, and the source does not say what it means.
 */
internal class IpeadataService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val entries: List<IpeaEntry>,
) : SourceService {
    override val interpreter = Interpreter("ipeadata", "2")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    private fun metadata(entry: IpeaEntry) = URI("${distribution.url}/Metadados('${entry.code}')")

    private fun values(entry: IpeaEntry) = URI("${distribution.url}/ValoresSerie(SERCODIGO='${entry.code}')")

    override fun plan(need: SyncNeed): List<RequestGroup> = entries.filter { it.id in need.seriesIds }.map {
        RequestGroup(listOf(it.id), need.from, need.to, listOf(SourceRequest(distribution.id, metadata(it)), SourceRequest(distribution.id, values(it))))
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val entry = entries.firstOrNull { entry -> artifacts.any { it.retrieval.requestUrl == values(entry).toString() } }
        val about = artifacts.singleOrNull { entry != null && it.retrieval.requestUrl == metadata(entry).toString() }
        val figures = artifacts.singleOrNull { entry != null && it.retrieval.requestUrl == values(entry).toString() }
        if (entry == null || about == null || figures == null) {
            return unusable("ipeadata.layout", artifacts.first(), "Not the metadata and values of one series we know")
        }

        val problems = mutableListOf<Finding>()
        val described = rows(about)?.singleOrNull()
            ?: return unusable("ipeadata.layout", about, "Not the metadata of one series")
        mismatch(entry, described)?.let { return unusable("ipeadata.metadata", about, "${entry.code}: $it") }
        if (described.path("SERSTATUS").textValue() != "A") {
            problems += problem("ipeadata.inactive", about, "Ipea no longer marks ${entry.code} as active", series = entry.id)
                .copy(severity = Severity.WARNING)
        }

        val rows = rows(figures)
        if (rows == null || rows.isEmpty()) return unusable("ipeadata.layout", figures, "Not a list of values")
        val periods = rows.mapIndexed { i, row ->
            if (row.fieldNames().asSequence().toSet() != FIELDS || row.path("SERCODIGO").textValue() != entry.code) {
                return unusable("ipeadata.layout", figures, "Row $i is not a value of ${entry.code}")
            }
            if (row.path("NIVNOME").textValue() != "" || row.path("TERCODIGO").textValue() != "") {
                return unusable("ipeadata.territory", figures, "Row $i of ${entry.code} is of a territory, not of the country")
            }
            periodStarting(row["VALDATA"], entry.frequency)
                ?: return unusable("ipeadata.date", figures, "Row $i of ${entry.code} does not start a ${entry.frequency} period")
        }

        val candidates = mutableListOf<ObservationCandidate>()
        // A period not yet over when the answer was fetched is left out.
        val today = figures.retrieval.retrievedAt.atZone(KNOWLEDGE_ZONE).toLocalDate()
        val ended = rows.indices.filter { periods[it].end < today }.groupBy { periods[it] }
        for ((period, found) in ended) {
            val i = found.first()
            val value = rows[i]["VALVALOR"]
            when {
                found.size > 1 -> problems += problem(
                    "ipeadata.duplicate", figures, "${found.size} values of ${entry.code} for ${period.start}",
                    "/value/${found[1]}", entry.id, period.start,
                )
                value.isNull -> Unit
                !value.isNumber -> problems += problem(
                    "ipeadata.value", figures, "Not a number: ${rows[i].toString().take(200)}", "/value/$i/VALVALOR", entry.id, period.start,
                )
                else -> candidates += ObservationCandidate(
                    entry.id, period, value.decimalValue(), if (entry.code.startsWith("PNADC12_")) ValueKind.ESTIMATED else ValueKind.OBSERVED,
                    listOf(Evidence(figures.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/value/$i/VALVALOR")),
                )
            }
        }
        val covers = if (ended.isEmpty()) emptyList() else listOf(StatedCoverage(entry.id, ended.keys.min().start, ended.keys.max().start))
        return Interpretation(candidates, covers, problems)
    }

    /** The rows of an OData answer, or null if it is not one that is complete. */
    private fun rows(artifact: Artifact): List<JsonNode>? {
        val root = try {
            exactJson.readTree(artifact.bytes)
        } catch (_: JsonProcessingException) {
            null
        }
        val rows = root?.path("value")
        return if (rows == null || !rows.isArray || root.has("@odata.nextLink")) null else rows.toList()
    }

    /** What the metadata says that is not what we read the series as, or null. */
    private fun mismatch(entry: IpeaEntry, described: JsonNode): String? {
        fun said(field: String) = described.path(field).textValue().orEmpty().trim()
        val periodicity = if (entry.frequency == Frequency.YEARLY) "Anual" else "Mensal"
        return when {
            said("SERCODIGO") != entry.code -> "the metadata are of '${said("SERCODIGO")}'"
            said("FNTSIGLA") != entry.source -> "the source is '${said("FNTSIGLA")}', not ${entry.source}"
            said("PERNOME") != periodicity -> "periodicity '${said("PERNOME")}', not $periodicity"
            !entry.unit.stated.matches(said("UNINOME")) -> "unit '${said("UNINOME")}'"
            said("MULNOME") != entry.unit.multiplier -> "multiplier '${said("MULNOME")}', not '${entry.unit.multiplier}'"
            // The base of an index is stated only in the name.
            base(said("SERNOME")) != base(entry.name) -> "index base of '${said("SERNOME")}'"
            else -> null
        }
    }

    private fun base(name: String) = BASE.find(name)?.value?.replace(" ", "")

    private fun periodStarting(node: JsonNode, frequency: Frequency): ReferencePeriod? {
        val date = runCatching { OffsetDateTime.parse(node.textValue()) }.getOrNull() ?: return null
        if (date.toLocalTime() != LocalTime.MIDNIGHT || date.offset !in OFFSETS || date.dayOfMonth != 1) return null
        return when (frequency) {
            Frequency.YEARLY -> if (date.monthValue == 1) ReferencePeriod(LocalDate.of(date.year, 1, 1), LocalDate.of(date.year, 12, 31)) else null
            else -> ReferencePeriod.month(YearMonth.of(date.year, date.monthValue))
        }
    }

    private companion object {
        val FIELDS = setOf("SERCODIGO", "VALDATA", "VALVALOR", "NIVNOME", "TERCODIGO")
        val OFFSETS = setOf(ZoneOffset.ofHours(-3), ZoneOffset.ofHours(-2))
        val BASE = Regex("""\([^()]*=\s*100\)""")
    }
}
