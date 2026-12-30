package observatorio.connectors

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
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/** IBGE's tables, read through the SIDRA API. Each table is a dataset, with a distribution of its own for states. */
internal fun ibgeSidra(url: String): PortfolioPart {
    val tables = labour(url) + nationalAccounts(url) + activity(url) + prices(url) + yearly(url)
    return PortfolioPart(
        sources = listOf(IBGE),
        datasets = tables.map { it.dataset }.distinct(),
        distributions = tables.map { it.distribution },
        indicators = tables.flatMap { it.indicators }.distinct(),
        series = tables.flatMap { it.series },
        services = listOf(SidraService(tables.map { it.sidra() })),
    )
}

// Every publication delay and revision habit below is our estimate. IBGE does not document them here.

private fun after(earliest: Long, latest: Long) = AfterPeriodEnds(Duration.ofDays(earliest), Duration.ofDays(latest), KNOWLEDGE_ZONE)

private val PRICES_OUT = after(5, 15)
private val ACTIVITY_OUT = after(30, 50)
private val LABOUR_OUT = after(40, 60)
private val ACCOUNTS_OUT = after(55, 75)

private val RECENT_YEAR = RevisionPolicy(RevisionScope.Latest(13), Duration.ofDays(30))
private val RECENT_QUARTERS = RevisionPolicy(RevisionScope.Latest(8), Duration.ofDays(30))
private val ALL_EVERY_30_DAYS = RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30))
private val ALL_EVERY_90_DAYS = RevisionPolicy(RevisionScope.Everything, Duration.ofDays(90))

private object SidraUnits {
    val reais = MeasurementUnit("brl", "Reais", "R$")
    val reaisPerSquareMetre = MeasurementUnit("brl-per-m2", "Reais per square metre", "R$/m²")
    val reaisThousand = MeasurementUnit("brl-thousand", "Thousands of reais", "R$ mil")
    val people = MeasurementUnit("people", "People", "people")
    val peopleThousand = MeasurementUnit("thousand-people", "Thousands of people", "thousand people")
    val count = MeasurementUnit("count", "Count", "units")
    val index1993 = MeasurementUnit("index-1993-12", "Index, December 1993 = 100", "index")
    val index1995 = MeasurementUnit("index-1995-100", "Index, 1995 average = 100", "index")
    val index2022 = MeasurementUnit("index-2022-100", "Index, 2022 average = 100", "index")
}

internal val ADJUSTED = Dimension("adjustment", "observatorio-adjustment", "seasonally-adjusted", "Seasonally adjusted")
internal val UNADJUSTED = Dimension("adjustment", "observatorio-adjustment", "unadjusted", "Not seasonally adjusted")

internal val STATES = listOf(
    "11" to "Rondônia", "12" to "Acre", "13" to "Amazonas", "14" to "Roraima", "15" to "Pará", "16" to "Amapá", "17" to "Tocantins",
    "21" to "Maranhão", "22" to "Piauí", "23" to "Ceará", "24" to "Rio Grande do Norte", "25" to "Paraíba", "26" to "Pernambuco",
    "27" to "Alagoas", "28" to "Sergipe", "29" to "Bahia", "31" to "Minas Gerais", "32" to "Espírito Santo", "33" to "Rio de Janeiro",
    "35" to "São Paulo", "41" to "Paraná", "42" to "Santa Catarina", "43" to "Rio Grande do Sul", "50" to "Mato Grosso do Sul",
    "51" to "Mato Grosso", "52" to "Goiás", "53" to "Distrito Federal",
)

private fun indicator(id: String, name: String, description: String) =
    Indicator(id, id.uppercase().replace('-', '_'), name, "ibge", description)

private val IPCA = Indicator("ipca", "IPCA", "Índice Nacional de Preços ao Consumidor Amplo", "ibge", "Consumer price inflation")

/** A variable of a table, as we describe it. [sidraUnit] is what the API calls its unit. */
private data class Measure(
    val code: Int,
    val sidraUnit: String,
    val unit: MeasurementUnit,
    val indicator: Indicator,
    val title: String,
    val revisions: RevisionPolicy,
    val transformation: Transformation = Transformation.NONE,
    val adjustment: Dimension? = null,
    /** If the variable starts later than its table. */
    val from: LocalDate? = null,
)

/** A category of a classification. A [total] is all of the classification, so it is not part of a series' identity. */
private data class Category(val classification: Int, val id: Long, val name: String, val title: String?, val total: Boolean = false)

private class Table(
    val number: Int,
    val dataset: Dataset,
    url: String,
    val period: SidraPeriod,
    val publication: AfterPeriodEnds,
    val from: LocalDate,
    byState: Boolean,
) {
    val distribution = Distribution("${dataset.id}-api${if (byState) "-uf" else ""}", dataset.id, if (byState) "SIDRA API, states" else "SIDRA API", url)
    val series = mutableListOf<Series>()
    val indicators = mutableListOf<Indicator>()
    private val descriptors = mutableListOf<SeriesDescriptor>()
    private val variables = mutableMapOf<String, SidraVariable>()

    fun add(measure: Measure, category: Category? = null, state: Pair<String, String>? = null) {
        val part = category?.takeUnless { it.total }
        val id = "${dataset.id}-${measure.code}" + (part?.let { "-c${it.classification}-${it.id}" } ?: "") + (state?.let { "-uf${it.first}" } ?: "")
        val place = state?.let { listOf(Dimension.geography(GeographyScheme.STATE, it.first, it.second)) } ?: BRAZIL
        val classified = part?.let { Dimension("ibge-c${it.classification}", "ibge-sidra-c${it.classification}", "${it.id}", it.name) }
        val title = listOfNotNull(measure.title, category?.title, state?.second).joinToString(", ")
        val (frequency, calendar) = when (period) {
            SidraPeriod.MONTH -> Frequency.MONTHLY to EveryMonths.MONTHLY
            SidraPeriod.QUARTER -> Frequency.QUARTERLY to EveryMonths.QUARTERLY
            SidraPeriod.YEAR -> Frequency.YEARLY to EveryMonths.YEARLY
        }
        indicators += measure.indicator
        series += Series(
            id, "${measure.code}", title, measure.indicator.id, dataset.id, frequency, measure.transformation, measure.unit,
            place + listOfNotNull(classified, measure.adjustment),
        )
        descriptors += SeriesDescriptor(
            id, distribution.id, calendar, publication, HistoricalCoverage(measure.from ?: from), measure.revisions, Duration.ofHours(6),
        )
        variables[id] = SidraVariable(
            measure.code, measure.sidraUnit, category?.let { mapOf(it.classification to it.id) } ?: emptyMap(), state?.first,
        )
    }

    fun sidra() = SidraTable(number, dataset, distribution, descriptors, variables, period)
}

private fun dataset(number: Int, title: String) =
    Dataset("ibge-sidra-$number", "SIDRA $number", title, "ibge", "https://sidra.ibge.gov.br/tabela/$number")

private fun labour(url: String): List<Table> {
    fun quarterly(dataset: Dataset, number: Int, byState: Boolean = false, fill: Table.() -> Unit) =
        Table(number, dataset, url, SidraPeriod.QUARTER, LABOUR_OUT, LocalDate.of(2012, 1, 1), byState).apply(fill)

    fun rate(code: Int, indicator: Indicator, title: String, from: LocalDate? = null) =
        Measure(code, "%", Units.percent, indicator, title, RECENT_QUARTERS, from = from)

    fun persons(code: Int, indicator: Indicator, title: String, from: LocalDate? = null) =
        Measure(code, "Mil pessoas", SidraUnits.peopleThousand, indicator, title, RECENT_QUARTERS, from = from)

    val unemployment = rate(
        4099, indicator("unemployment-rate", "Taxa de desocupação", "Unemployed as a share of the labour force, aged 14 or over (PNAD Contínua)"),
        "Unemployment rate",
    )
    val underutilisation = rate(
        4118,
        indicator(
            "labour-underutilisation-rate", "Taxa composta de subutilização da força de trabalho",
            "Composite rate of labour underutilisation, aged 14 or over (PNAD Contínua)",
        ),
        "Composite labour underutilisation rate",
    )
    // Informality is only published from the fourth quarter of 2015. Earlier quarters are served as "...".
    val informalFrom = LocalDate.of(2015, 10, 1)
    val informality = rate(
        12466,
        indicator("labour-informality-rate", "Taxa de informalidade", "Informal workers as a share of the employed, aged 14 or over (PNAD Contínua)"),
        "Informality rate", informalFrom,
    )
    val participation = rate(
        4096,
        indicator(
            "labour-force-participation-rate", "Taxa de participação na força de trabalho",
            "Labour force as a share of people aged 14 or over (PNAD Contínua)",
        ),
        "Labour force participation rate",
    )
    val employmentLevel = rate(
        4097, indicator("employment-level", "Nível da ocupação", "Employed as a share of people aged 14 or over (PNAD Contínua)"),
        "Employment-to-population ratio",
    )
    val labourForce = persons(
        4088, indicator("labour-force", "Pessoas na força de trabalho", "People aged 14 or over in the labour force (PNAD Contínua)"),
        "Labour force",
    )
    val employed = persons(
        4090, indicator("employed-persons", "Pessoas ocupadas", "Employed people aged 14 or over (PNAD Contínua)"), "Employed people",
    )
    val unemployed = persons(
        4092, indicator("unemployed-persons", "Pessoas desocupadas", "Unemployed people aged 14 or over (PNAD Contínua)"), "Unemployed people",
    )
    val informalWorkers = persons(
        4723,
        indicator(
            "informal-employed-persons", "Pessoas ocupadas em situação de informalidade",
            "Employed people aged 14 or over in informal work (PNAD Contínua)",
        ),
        "Informal workers", informalFrom,
    )

    fun income(code: Int, id: String, name: String, kind: String) = Measure(
        code, "Reais", SidraUnits.reais,
        indicator(id, name, "Real average monthly labour income $kind received from all jobs, in reais deflated by IBGE (PNAD Contínua)"),
        "Real average monthly income $kind received, all jobs", RECENT_QUARTERS,
    )
    val usualIncome = income(5933, "real-usual-labour-income", "Rendimento médio real habitualmente recebido", "usually")
    val effectiveIncome = income(5935, "real-effective-labour-income", "Rendimento médio real efetivamente recebido", "effectively")

    val rates = dataset(
        4099,
        "Taxas de desocupação e de subutilização da força de trabalho, na semana de referência, das pessoas de 14 anos ou mais de idade",
    )
    val status = dataset(
        4093,
        "Pessoas de 14 anos ou mais de idade, total, na força de trabalho, ocupadas, desocupadas, fora da força de trabalho, " +
            "em situação de informalidade e respectivas taxas e níveis, por sexo",
    )
    // The source lacks the second to fourth quarters of 2020, all of 2021 and the first quarter of 2022.
    // Absent periods are simply not served.
    val incomes = dataset(
        5436,
        "Rendimento médio mensal real das pessoas de 14 anos ou mais de idade ocupadas na semana de referência com rendimento " +
            "de trabalho, habitualmente e efetivamente recebidos no trabalho principal e em todos os trabalhos, por sexo",
    )
    val bothSexes = Category(2, 6794, "Total", title = null, total = true)

    return listOf(
        quarterly(rates, 4099) {
            add(unemployment)
            add(underutilisation)
        },
        quarterly(rates, 4099, byState = true) { STATES.forEach { add(unemployment, state = it) } },
        quarterly(status, 4093) {
            listOf(participation, employmentLevel, informality, labourForce, employed, unemployed, informalWorkers).forEach { add(it, bothSexes) }
        },
        quarterly(status, 4093, byState = true) { STATES.forEach { add(informality, bothSexes, it) } },
        quarterly(incomes, 5436) {
            add(usualIncome, bothSexes)
            add(effectiveIncome, bothSexes)
        },
        quarterly(incomes, 5436, byState = true) { STATES.forEach { add(usualIncome, bothSexes, it) } },
    )
}

private fun nationalAccounts(url: String): List<Table> {
    fun sector(id: Long, name: String, title: String, total: Boolean = false) = Category(11255, id, name, title, total)

    val gdp = sector(90707, "PIB a preços de mercado", "GDP at market prices", total = true)
    val demand = listOf(
        sector(93404, "Despesa de consumo das famílias", "household consumption"),
        sector(93405, "Despesa de consumo da administração pública", "government consumption"),
        sector(93406, "Formação bruta de capital fixo", "gross fixed capital formation"),
    )
    val inventories = sector(102880, "Variação de estoque", "change in inventories")
    val trade = listOf(
        sector(93407, "Exportação de bens e serviços", "exports of goods and services"),
        sector(93408, "Importação de bens e serviços (-)", "imports of goods and services"),
    )
    val sectors = listOf(
        sector(90687, "Agropecuária - total", "agriculture"),
        sector(90691, "Indústria - total", "industry"),
        sector(90696, "Serviços - total", "services"),
    )
    val supply = listOf(
        sector(90705, "Valor adicionado a preços básicos", "value added at basic prices"),
        sector(90706, "Impostos líquidos sobre produtos", "net taxes on products"),
    )
    val volumeCategories = listOf(gdp) + demand + trade + sectors

    val atCurrentPrices = indicator(
        "gdp-quarterly-current-prices", "PIB trimestral a preços correntes",
        "Quarterly GDP and its components at current prices (Quarterly National Accounts)",
    )
    val volume = indicator(
        "gdp-quarterly-volume-index", "Índice de volume do PIB trimestral",
        "Chained quarterly volume index of GDP and its components, 1995 average = 100 (Quarterly National Accounts)",
    )

    fun quarterly(number: Int, title: String, fill: Table.() -> Unit) =
        Table(number, dataset(number, title), url, SidraPeriod.QUARTER, ACCOUNTS_OUT, LocalDate.of(1996, 1, 1), byState = false).apply(fill)

    // National accounts are revised far back, so all of them are looked at again.
    val revisions = ALL_EVERY_30_DAYS

    fun growth(code: Int, title: String, transformation: Transformation, adjustment: Dimension) =
        Measure(code, "%", Units.percent, volume, title, revisions, transformation, adjustment)

    return listOf(
        quarterly(1846, "Valores a preços correntes") {
            val value = Measure(585, "Milhões de Reais", Units.brlMillion, atCurrentPrices, "Quarterly value at current prices", revisions)
            (listOf(gdp) + demand + inventories + trade + sectors + supply).forEach { add(value, it) }
        },
        quarterly(1621, "Série encadeada do índice de volume trimestral com ajuste sazonal (Base: média 1995 = 100)") {
            val index = Measure(
                584, "Número-índice", SidraUnits.index1995, volume, "Quarterly volume index, seasonally adjusted", revisions,
                adjustment = ADJUSTED,
            )
            volumeCategories.forEach { add(index, it) }
        },
        quarterly(1620, "Série encadeada do índice de volume trimestral (Base: média 1995 = 100)") {
            val index = Measure(583, "Número-índice", SidraUnits.index1995, volume, "Quarterly volume index", revisions, adjustment = UNADJUSTED)
            volumeCategories.forEach { add(index, it) }
        },
        quarterly(5932, "Taxa de variação do índice de volume trimestral") {
            add(growth(6561, "Change on the same quarter a year earlier", Transformation.CHANGE_OVER_12_MONTHS, UNADJUSTED), gdp)
            add(growth(6564, "Change on the previous quarter, seasonally adjusted", Transformation.CHANGE_ON_PREVIOUS_PERIOD, ADJUSTED), gdp)
        },
    )
}

private fun activity(url: String): List<Table> {
    fun monthly(dataset: Dataset, number: Int, from: LocalDate, byState: Boolean = false, fill: Table.() -> Unit) =
        Table(number, dataset, url, SidraPeriod.MONTH, ACTIVITY_OUT, from, byState).apply(fill)

    // Seasonal adjustment revises the whole history. Unadjusted indices mostly change in the last year.
    fun unadjusted(code: Int, indicator: Indicator, title: String) =
        Measure(code, "Número-índice", SidraUnits.index2022, indicator, title, RECENT_YEAR, adjustment = UNADJUSTED)

    fun adjusted(code: Int, indicator: Indicator, title: String) =
        Measure(code, "Número-índice", SidraUnits.index2022, indicator, "$title, seasonally adjusted", ALL_EVERY_30_DAYS, adjustment = ADJUSTED)

    fun index(id: String, name: String, what: String) = indicator(id, name, "$what, index with 2022 average = 100")

    val industry = index("industrial-production-index", "Índice de produção física industrial", "Physical industrial production (PIM-PF)")
    val industryMeasures = listOf(
        unadjusted(12606, industry, "Industrial production index"),
        adjusted(12607, industry, "Industrial production index"),
    )
    val industries = listOf(
        Category(544, 129314, "1 Indústria geral", "general industry", total = true),
        Category(544, 129315, "2 Indústrias extrativas", "mining and quarrying"),
        Category(544, 129316, "3 Indústrias de transformação", "manufacturing"),
    )

    fun kind(id: Long, name: String, title: String) = Category(11046, id, name, title)

    /** A category of a sales or services table, with what it measures. */
    data class Flow(val category: Category, val indicator: Indicator, val title: String)

    val retail = listOf(
        Flow(
            kind(56734, "Índice de volume de vendas no comércio varejista", "volume"),
            index("retail-sales-volume-index", "Índice de volume de vendas no varejo", "Volume of retail sales (PMC)"), "Retail sales index",
        ),
        Flow(
            kind(56733, "Índice de receita nominal de vendas no comércio varejista", "nominal revenue"),
            index("retail-sales-nominal-revenue-index", "Índice de receita nominal de vendas no varejo", "Nominal revenue of retail sales (PMC)"),
            "Retail sales index",
        ),
    )
    val extended = listOf(
        Flow(
            kind(56736, "Índice de volume de vendas no comércio varejista ampliado", "volume"),
            index(
                "extended-retail-sales-volume-index", "Índice de volume de vendas no varejo ampliado",
                "Volume of extended retail sales, which include vehicles and building materials (PMC)",
            ),
            "Extended retail sales index",
        ),
        Flow(
            kind(56735, "Índice de receita nominal de vendas no comércio varejista ampliado", "nominal revenue"),
            index(
                "extended-retail-sales-nominal-revenue-index", "Índice de receita nominal de vendas no varejo ampliado",
                "Nominal revenue of extended retail sales, which include vehicles and building materials (PMC)",
            ),
            "Extended retail sales index",
        ),
    )
    val services = listOf(
        Flow(
            kind(56726, "Índice de volume de serviços", "volume"),
            index("services-volume-index", "Índice de volume de serviços", "Volume of services (PMS)"), "Services index",
        ),
        Flow(
            kind(56725, "Índice de receita nominal de serviços", "nominal revenue"),
            index("services-nominal-revenue-index", "Índice de receita nominal de serviços", "Nominal revenue of services (PMS)"),
            "Services index",
        ),
    )

    fun Table.national(flows: List<Flow>, unadjustedCode: Int, adjustedCode: Int) = flows.forEach {
        add(unadjusted(unadjustedCode, it.indicator, it.title), it.category)
        add(adjusted(adjustedCode, it.indicator, it.title), it.category)
    }

    /** States get the seasonally adjusted volume only. */
    fun Table.states(flow: Flow, adjustedCode: Int) =
        STATES.forEach { add(adjusted(adjustedCode, flow.indicator, flow.title), flow.category, it) }

    val production = dataset(8888, "Produção Física Industrial, por seções e atividades industriais")
    val retailData = dataset(8880, "Índice e variação da receita nominal e do volume de vendas no comércio varejista (2022 = 100)")
    val extendedData = dataset(8881, "Índice e variação da receita nominal e do volume de vendas no comércio varejista ampliado (2022 = 100)")
    val servicesData = dataset(5906, "Índice e variação da receita nominal e do volume de serviços (2022 = 100)")
    val retailFrom = LocalDate.of(2000, 1, 1)
    val servicesFrom = LocalDate.of(2011, 1, 1)

    return listOf(
        monthly(production, 8888, LocalDate.of(2002, 1, 1)) { industries.forEach { category -> industryMeasures.forEach { add(it, category) } } },
        monthly(retailData, 8880, retailFrom) { national(retail, 7169, 7170) },
        monthly(retailData, 8880, retailFrom, byState = true) { states(retail.first(), 7170) },
        monthly(extendedData, 8881, LocalDate.of(2003, 1, 1)) { national(extended, 7169, 7170) },
        monthly(servicesData, 5906, servicesFrom) { national(services, 7167, 7168) },
        monthly(servicesData, 5906, servicesFrom, byState = true) { states(services.first(), 7168) },
    )
}

private fun prices(url: String): List<Table> {
    fun monthly(dataset: Dataset, number: Int, from: LocalDate, fill: Table.() -> Unit) =
        Table(number, dataset, url, SidraPeriod.MONTH, PRICES_OUT, from, byState = false).apply(fill)

    fun change(code: Int, indicator: Indicator, title: String, transformation: Transformation) =
        Measure(code, "%", Units.percent, indicator, title, RECENT_YEAR, transformation)

    fun level(code: Int, indicator: Indicator, title: String, sidraUnit: String, unit: MeasurementUnit) =
        Measure(code, sidraUnit, unit, indicator, title, RECENT_YEAR)

    val weight = indicator("ipca-weight", "Peso mensal no IPCA", "Monthly weight of a group of goods and services in the IPCA basket")
    val inpc = indicator(
        "inpc", "Índice Nacional de Preços ao Consumidor",
        "Consumer price inflation for lower-income households",
    )
    val construction = indicator(
        "construction-cost-per-m2", "Custo médio da construção por metro quadrado (SINAPI)",
        "Average construction cost per square metre in current reais (SINAPI)",
    )
    val groups = listOf(
        Category(315, 7169, "Índice geral", "all items", total = true),
        Category(315, 7170, "1.Alimentação e bebidas", "food and beverages"),
        Category(315, 7445, "2.Habitação", "housing"),
        Category(315, 7486, "3.Artigos de residência", "household articles"),
        Category(315, 7558, "4.Vestuário", "clothing"),
        Category(315, 7625, "5.Transportes", "transport"),
        Category(315, 7660, "6.Saúde e cuidados pessoais", "health and personal care"),
        Category(315, 7712, "7.Despesas pessoais", "personal expenses"),
        Category(315, 7766, "8.Educação", "education"),
        Category(315, 7786, "9.Comunicação", "communication"),
    )

    return listOf(
        monthly(dataset(1737, "IPCA: série histórica"), 1737, LocalDate.of(1979, 12, 1)) {
            add(change(2265, IPCA, "IPCA, 12-month change", Transformation.CHANGE_OVER_12_MONTHS))
            add(change(63, IPCA, "IPCA, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD))
            add(change(69, IPCA, "IPCA, year-to-date change", Transformation.CHANGE_YEAR_TO_DATE))
            add(level(2266, IPCA, "IPCA, index level", "Número-índice", SidraUnits.index1993))
        },
        // Weights and groups since 2020. A dataset of its own, not to be spliced with table 1737.
        monthly(
            dataset(
                7060,
                "IPCA - Variação mensal, acumulada no ano, acumulada em 12 meses e peso mensal, para o índice geral, grupos, " +
                    "subgrupos, itens e subitens de produtos e serviços (a partir de janeiro/2020)",
            ),
            7060, LocalDate.of(2020, 1, 1),
        ) {
            val measures = listOf(
                change(63, IPCA, "IPCA by group, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD),
                change(2265, IPCA, "IPCA by group, 12-month change", Transformation.CHANGE_OVER_12_MONTHS),
                level(66, weight, "IPCA by group, monthly weight", "%", Units.percent),
            )
            groups.forEach { group -> measures.forEach { add(it, group) } }
        },
        monthly(
            dataset(
                1736,
                "INPC - Série histórica com número-índice, variação mensal e variações acumuladas em 3 meses, em 6 meses, " +
                    "no ano e em 12 meses (a partir de abril/1979)",
            ),
            1736, LocalDate.of(1979, 3, 1),
        ) {
            add(change(44, inpc, "INPC, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD))
            add(change(2292, inpc, "INPC, 12-month change", Transformation.CHANGE_OVER_12_MONTHS))
        },
        monthly(dataset(2296, "Custo médio m² em moeda corrente e variações percentuais no mês, no ano e em doze meses"), 2296, LocalDate.of(1986, 3, 1)) {
            add(level(48, construction, "Construction cost per square metre", "Reais", SidraUnits.reaisPerSquareMetre))
            add(change(1196, construction, "Construction cost per square metre, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD))
        },
    )
}

private fun yearly(url: String): List<Table> {
    fun table(dataset: Dataset, number: Int, from: LocalDate, publication: AfterPeriodEnds, byState: Boolean = false, fill: Table.() -> Unit) =
        Table(number, dataset, url, SidraPeriod.YEAR, publication, from, byState).apply(fill)

    // Population estimates for a year come out during it, so they can be there as soon as it ends.
    val populationOut = after(0, 30)
    val accountsOut = after(330, 400)
    val registerOut = after(180, 400)

    val population = Measure(
        9324, "Pessoas", SidraUnits.people,
        indicator("population-estimate", "População residente estimada", "Estimated resident population (IBGE population estimates)"),
        "Estimated resident population", ALL_EVERY_90_DAYS,
    )
    val gdp = Measure(
        37, "Mil Reais", SidraUnits.reaisThousand,
        indicator(
            "gdp-annual-current-prices", "Produto Interno Bruto anual a preços correntes",
            "Annual GDP at current prices, 2010 reference (GDP of Municipalities)",
        ),
        "Annual GDP at current prices", ALL_EVERY_90_DAYS,
    )

    fun register(code: Int, sidraUnit: String, unit: MeasurementUnit, id: String, name: String, title: String) = Measure(
        code, sidraUnit, unit, indicator(id, name, "$title in the Central Register of Enterprises (CEMPRE)"), title, ALL_EVERY_90_DAYS,
    )

    // The source has no estimates for 2007, 2010, 2022 and 2023.
    val estimates = dataset(6579, "População residente estimada")
    val regional = dataset(
        5938,
        "Produto interno bruto a preços correntes, impostos, líquidos de subsídios, sobre produtos a preços correntes e valor " +
            "adicionado bruto a preços correntes total e por atividade econômica, e respectivas participações - Referência 2010",
    )
    val enterprises = dataset(
        9509,
        "Unidades locais, empresas e outras organizações atuantes, pessoal ocupado total, pessoal ocupado assalariado, " +
            "pessoal assalariado médio, salários e outras remunerações e salário médio mensal",
    )

    return listOf(
        table(estimates, 6579, LocalDate.of(2001, 1, 1), populationOut) { add(population) },
        table(estimates, 6579, LocalDate.of(2001, 1, 1), populationOut, byState = true) { STATES.forEach { add(population, state = it) } },
        table(regional, 5938, LocalDate.of(2002, 1, 1), accountsOut) { add(gdp) },
        table(regional, 5938, LocalDate.of(2002, 1, 1), accountsOut, byState = true) { STATES.forEach { add(gdp, state = it) } },
        table(enterprises, 9509, LocalDate.of(2022, 1, 1), registerOut) {
            add(register(706, "Unidades", SidraUnits.count, "local-units", "Número de unidades locais", "Local units"))
            add(
                register(
                    367, "Unidades", SidraUnits.count, "active-enterprises", "Número de empresas e outras organizações atuantes",
                    "Active enterprises and other organisations",
                ),
            )
            add(register(707, "Pessoas", SidraUnits.people, "register-employed-persons", "Pessoal ocupado total", "Persons employed"))
        },
    )
}
