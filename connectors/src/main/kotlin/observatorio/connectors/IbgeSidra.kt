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
import observatorio.knowledge.MeasuredThrough
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Series
import observatorio.knowledge.Transformation
import observatorio.source.AfterPeriodEnds
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor

/** IBGE's tables, read through the SIDRA API. Each table is a dataset, with a distribution of its own for states or municipalities. */
internal fun ibgeSidra(url: String): PortfolioPart {
    val tables = labour(url) + nationalAccounts(url) + activity(url) + prices(url) + yearly(url) + income(url) + surveys(url) + construction(url) +
        companies(url) + censuses(url) + livestock(url)
    return PortfolioPart(
        sources = listOf(IBGE),
        datasets = tables.map { it.dataset }.distinct(),
        distributions = tables.map { it.distribution },
        indicators = tables.flatMap { it.indicators }.distinct(),
        series = tables.flatMap { it.series },
        // A run has few requests to spare. Tables that have ended never change, and others are asked for by name.
        seriesOnRequest = tables.filter { it.onRequest || it.through != null }.flatMap { table -> table.series.map { it.id } }.toSet() +
            tables.flatMap { it.namedOnly },
        services = listOf(SidraService(tables.map { it.sidra() })),
    )
}

// Every publication delay and revision habit below is our estimate. IBGE does not document them here.

private fun after(earliest: Long, latest: Long, measuredThrough: MeasuredThrough? = null) =
    AfterPeriodEnds(Duration.ofDays(earliest), Duration.ofDays(latest), KNOWLEDGE_ZONE, measuredThrough)

private val PRICES_OUT = after(5, 15)
private val ACTIVITY_OUT = after(30, 50)
private val LABOUR_OUT = after(40, 60)
private val ACCOUNTS_OUT = after(55, 75)
private val HOUSEHOLD_INCOME_OUT = after(100, 150)
private val SURVEYS_OUT = after(480, 620)
// IPCA-15 compares prices collected until about the 15th, and comes out about a week before its month ends.
private val PREVIEW_OUT = after(6, 16, MeasuredThrough(day = 15))
private val PRODUCER_PRICES_OUT = after(25, 45)
private val LIVESTOCK_OUT = after(65, 100)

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
    val head = MeasurementUnit("head", "Head of animals", "head")
    val kilograms = MeasurementUnit("kg", "Kilograms", "kg")
    val litresThousand = MeasurementUnit("thousand-litres", "Thousands of litres", "mil l")
    val dozensThousand = MeasurementUnit("thousand-dozens", "Thousands of dozens", "mil dz")
    val index1993 = MeasurementUnit("index-1993-12", "Index, December 1993 = 100", "index")
    val index1995 = MeasurementUnit("index-1995-100", "Index, 1995 average = 100", "index")
    val index2018 = MeasurementUnit("index-2018-12", "Index, December 2018 = 100", "index")
    val index2022 = MeasurementUnit("index-2022-100", "Index, 2022 average = 100", "index")
    val reaisMillion1995 = MeasurementUnit("brl-million-1995", "Millions of reais at 1995 prices", "R$ mi (1995)")
    val gini = MeasurementUnit("gini", "Gini coefficient, from 0 to 1", "Gini")
    val minimumWages = MeasurementUnit("minimum-wages", "Minimum wages", "minimum wages")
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

/** The capitals of the states, in the order of [STATES]. */
internal val CAPITALS = listOf(
    "1100205" to "Porto Velho", "1200401" to "Rio Branco", "1302603" to "Manaus", "1400100" to "Boa Vista", "1501402" to "Belém",
    "1600303" to "Macapá", "1721000" to "Palmas", "2111300" to "São Luís", "2211001" to "Teresina", "2304400" to "Fortaleza",
    "2408102" to "Natal", "2507507" to "João Pessoa", "2611606" to "Recife", "2704302" to "Maceió", "2800308" to "Aracaju",
    "2927408" to "Salvador", "3106200" to "Belo Horizonte", "3205309" to "Vitória", "3304557" to "Rio de Janeiro",
    "3550308" to "São Paulo", "4106902" to "Curitiba", "4205407" to "Florianópolis", "4314902" to "Porto Alegre",
    "5002704" to "Campo Grande", "5103403" to "Cuiabá", "5208707" to "Goiânia", "5300108" to "Brasília",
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
    /** If it ends, such as a single census. */
    val through: LocalDate? = null,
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
    capitals: Boolean = false,
    /** The last day of a table that has ended. Its series are ingested by name only. */
    val through: LocalDate? = null,
    /** All its series are ingested by name only. */
    val onRequest: Boolean = false,
) {
    val distribution = Distribution(
        "${dataset.id}-api${if (byState) "-uf" else if (capitals) "-mun" else ""}", dataset.id,
        if (byState) "SIDRA API, states" else if (capitals) "SIDRA API, state capitals" else "SIDRA API", url,
    )
    val series = mutableListOf<Series>()
    /** Series ingested by name only, in a table whose others are not. */
    val namedOnly = mutableSetOf<String>()
    val indicators = mutableListOf<Indicator>()
    private val descriptors = mutableListOf<SeriesDescriptor>()
    private val variables = mutableMapOf<String, SidraVariable>()

    /** A series is narrowed to one of [categories] in each classification of the table. */
    fun add(
        measure: Measure, vararg categories: Category, state: Pair<String, String>? = null, capital: Pair<String, String>? = null,
        byName: Boolean = false,
    ) {
        // In the order of their classifications, which is how they are asked for.
        val ordered = categories.sortedBy { it.classification }
        val parts = ordered.filterNot { it.total }
        val id = "${dataset.id}-${measure.code}" + parts.joinToString("") { "-c${it.classification}-${it.id}" } +
            (state?.let { "-uf${it.first}" } ?: "") + (capital?.let { "-mun${it.first}" } ?: "")
        val place = state?.let { listOf(Dimension.geography(GeographyScheme.STATE, it.first, it.second)) }
            ?: capital?.let { listOf(Dimension.geography(GeographyScheme.MUNICIPALITY, it.first, it.second)) }
            ?: BRAZIL
        val classified = parts.map { Dimension("ibge-c${it.classification}", "ibge-sidra-c${it.classification}", "${it.id}", it.name) }
        val title = (listOf(measure.title) + ordered.mapNotNull { it.title } + listOfNotNull(state?.second, capital?.let { "municipality of ${it.second}" })).joinToString(", ")
        val (frequency, calendar) = when (period) {
            SidraPeriod.MONTH -> Frequency.MONTHLY to EveryMonths.MONTHLY
            SidraPeriod.QUARTER -> Frequency.QUARTERLY to EveryMonths.QUARTERLY
            SidraPeriod.YEAR -> Frequency.YEARLY to EveryMonths.YEARLY
        }
        if (byName) namedOnly += id
        indicators += measure.indicator
        series += Series(
            id, "${measure.code}", title, measure.indicator.id, dataset.id, frequency, measure.transformation, measure.unit,
            place + classified + listOfNotNull(measure.adjustment), publication.measuredThrough,
        )
        descriptors += SeriesDescriptor(
            id, distribution.id, calendar, publication, HistoricalCoverage(measure.from ?: from, measure.through ?: through), measure.revisions, Duration.ofHours(6),
        )
        variables[id] = SidraVariable(
            measure.code, measure.sidraUnit, ordered.associate { it.classification to it.id }, state?.first, capital?.first,
        )
    }

    fun sidra() = SidraTable(number, dataset, distribution, descriptors, variables, period, through)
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
    val underemployment = rate(
        4114,
        indicator(
            "unemployment-and-underemployment-rate", "Taxa combinada de desocupação e de subocupação por insuficiência de horas",
            "Unemployed and time-underemployed as a share of the labour force, aged 14 or over (PNAD Contínua)",
        ),
        "Combined rate of unemployment and time-related underemployment",
    )
    val potential = rate(
        4116,
        indicator(
            "unemployment-and-potential-labour-force-rate", "Taxa combinada de desocupação e força de trabalho potencial",
            "Unemployed and potential labour force as a share of the extended labour force, aged 14 or over (PNAD Contínua)",
        ),
        "Combined rate of unemployment and potential labour force",
    )
    val slack = listOf(unemployment, underutilisation, underemployment, potential)
    // Informality is only published from the fourth quarter of 2015. Earlier quarters are served as "...".
    // Table 4093, which is by sex, serves "..." from the second quarter of 2020 to the first of 2022 for the states,
    // for every variable. Table 4099 has the states' rates for those quarters.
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
        indicator(id, name, "Real average monthly labour income $kind received from all jobs, in reais deflated by IBGE (PNAD Contínua). IBGE restates the whole history at the prices of the newest quarter with each release, so every release revises every quarter"),
        "Real average monthly income $kind received, all jobs", ALL_EVERY_30_DAYS,
    )
    val usualIncome = income(5933, "real-usual-labour-income", "Rendimento médio real habitualmente recebido", "usually")
    val effectiveIncome = income(5935, "real-effective-labour-income", "Rendimento médio real efetivamente recebido", "effectively")

    val statuses = listOf(participation, employmentLevel, informality, labourForce, employed, unemployed, informalWorkers)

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

    // Positions nest: an employee "with a formal contract" is also counted in the sector above it.
    fun position(id: Long, name: String, title: String) = Category(11913, id, name, title)
    val privateSector = "Empregado no setor privado, exclusive trabalhador doméstico"
    val domestic = "Trabalhador doméstico"
    val publicSector = "Empregado no setor público"
    val publicContract = "$publicSector, exclusive militar e funcionário público estatutário"
    val positions = listOf(
        position(31721, privateSector, "private sector employees"),
        position(31722, "$privateSector - com carteira de trabalho assinada", "private sector employees with a formal contract"),
        position(31723, "$privateSector - sem carteira de trabalho assinada", "private sector employees without a formal contract"),
        position(31724, domestic, "domestic workers"),
        position(31725, "$domestic - com carteira de trabalho assinada", "domestic workers with a formal contract"),
        position(31726, "$domestic - sem carteira de trabalho assinada", "domestic workers without a formal contract"),
        position(31727, publicSector, "public sector employees"),
        position(31728, "$publicContract - com carteira de trabalho assinada", "public sector employees with a formal contract"),
        position(31729, "$publicContract - sem carteira de trabalho assinada", "public sector employees without a formal contract"),
        position(31730, "$publicSector - militar e funcionário público estatutário", "military and statutory civil servants"),
        position(96170, "Empregador", "employers"),
        position(96171, "Conta própria", "own-account workers"),
        position(31731, "Trabalhador familiar auxiliar", "contributing family workers"),
    )
    val byPosition = dataset(
        4097,
        "Pessoas de 14 anos ou mais de idade, ocupadas na semana de referência, por posição na ocupação e categoria do emprego no trabalho principal",
    )

    fun wageBill(code: Int, id: String, name: String, kind: String) = Measure(
        code, "Milhões de Reais", Units.brlMillion,
        indicator(id, name, "Real monthly mass of labour income $kind received from all jobs, deflated by IBGE (PNAD Contínua). IBGE restates the whole history at the prices of the newest quarter with each release, so every release revises every quarter"),
        "Real monthly wage bill $kind received, all jobs", ALL_EVERY_30_DAYS,
    )
    val wageBills = dataset(
        5606,
        "Massa de rendimento mensal real das pessoas de 14 anos ou mais de idade ocupadas na semana de referência com rendimento " +
            "de trabalho, habitualmente e efetivamente recebidos em todos os trabalhos",
    )

    val bills = listOf(
        wageBill(6293, "real-usual-labour-income-mass", "Massa de rendimento real habitualmente recebido", "usually"),
        wageBill(6295, "real-effective-labour-income-mass", "Massa de rendimento real efetivamente recebido", "effectively"),
    )

    // Calendar quarters of the capitals. The moving quarters are other tables, which are not read.
    fun capitals(data: Dataset, number: Int, onRequest: Boolean, fill: Table.() -> Unit) = Table(
        number, data, url, SidraPeriod.QUARTER, LABOUR_OUT, LocalDate.of(2012, 1, 1), byState = false, capitals = true, onRequest = onRequest,
    ).apply(fill)

    return listOf(
        // Rates and levels of the second quarter of 2020 to the first of 2022 are served as "..." for the capitals.
        capitals(rates, 4099, onRequest = false) { CAPITALS.forEach { add(unemployment, capital = it) } },
        capitals(status, 4093, onRequest = true) {
            listOf(participation, employmentLevel).forEach { measure -> CAPITALS.forEach { add(measure, bothSexes, capital = it) } }
        },
        capitals(incomes, 5436, onRequest = true) { CAPITALS.forEach { add(usualIncome, bothSexes, capital = it) } },
        quarterly(rates, 4099) { slack.forEach { add(it) } },
        quarterly(rates, 4099, byState = true) { slack.forEach { measure -> STATES.forEach { add(measure, state = it) } } },
        quarterly(status, 4093) { statuses.forEach { add(it, bothSexes) } },
        quarterly(status, 4093, byState = true) { statuses.forEach { measure -> STATES.forEach { add(measure, bothSexes, state = it) } } },
        quarterly(incomes, 5436) {
            add(usualIncome, bothSexes)
            add(effectiveIncome, bothSexes)
        },
        quarterly(incomes, 5436, byState = true) {
            listOf(usualIncome, effectiveIncome).forEach { measure -> STATES.forEach { add(measure, bothSexes, state = it) } }
        },
        quarterly(byPosition, 4097) { positions.forEach { add(employed, it) } },
        quarterly(wageBills, 5606) { bills.forEach { add(it) } },
        quarterly(wageBills, 5606, byState = true) { bills.forEach { measure -> STATES.forEach { add(measure, state = it) } } },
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

    fun account(code: Int, id: String, name: String, title: String) = Measure(
        code, "Milhões de Reais", Units.brlMillion,
        indicator(id, name, "$title at current prices, from the quarterly economic accounts (Quarterly National Accounts)"),
        "$title, quarterly", revisions,
    )
    // Variable 933 is GDP, which table 1846 already gives.
    val accounts = listOf(
        account(934, "net-compensation-from-abroad", "Salários líquidos recebidos do exterior", "Net compensation of employees from abroad"),
        account(935, "net-property-income-from-abroad", "Rendas de propriedade líquidas recebidas do exterior", "Net property income from abroad"),
        account(936, "gross-national-income", "Renda nacional bruta", "Gross national income"),
        account(
            937, "net-current-transfers-from-abroad", "Outras transferências correntes líquidas recebidas do exterior",
            "Net other current transfers from abroad",
        ),
        account(938, "gross-national-disposable-income", "Renda nacional disponível bruta", "Gross national disposable income"),
        account(939, "final-consumption-expenditure", "Despesa de consumo final", "Final consumption expenditure"),
        account(940, "gross-saving", "Poupança bruta", "Gross saving"),
        account(941, "gross-capital-formation", "Formação bruta de capital", "Gross capital formation"),
        account(
            6596, "net-acquisition-of-non-produced-assets", "Cessão de ativos não financeiros não produzidos (aquisições líquidas)",
            "Non-produced non-financial assets, net",
        ),
        account(942, "net-capital-transfers-from-abroad", "Transferências de capital líquidas recebidas do exterior", "Net capital transfers from abroad"),
        account(943, "net-lending", "Capacidade ou necessidade líquida de financiamento", "Net lending or borrowing"),
    )

    val chained = indicator(
        "gdp-quarterly-chained-1995", "PIB trimestral em valores encadeados a preços de 1995",
        "Chain-linked quarterly values of GDP and its components at 1995 prices, which do not add up (Quarterly National Accounts)",
    )

    fun chainedValue(code: Int, title: String, adjustment: Dimension) =
        Measure(code, "Milhões de Reais", SidraUnits.reaisMillion1995, chained, title, revisions, adjustment = adjustment)

    val chainedCategories = volumeCategories + supply.first()

    return listOf(
        quarterly(6612, "Valores encadeados a preços de 1995") {
            val value = chainedValue(9318, "Quarterly value at 1995 prices", UNADJUSTED)
            chainedCategories.forEach { add(value, it) }
        },
        quarterly(6613, "Valores encadeados a preços de 1995 com ajuste sazonal") {
            val value = chainedValue(9319, "Quarterly value at 1995 prices, seasonally adjusted", ADJUSTED)
            chainedCategories.forEach { add(value, it) }
        },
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
            (demand + trade).forEach {
                add(growth(6561, "Change on the same quarter a year earlier", Transformation.CHANGE_OVER_12_MONTHS, UNADJUSTED), it)
                // The first quarter of the table has nothing before it.
                val previous = growth(6564, "Change on the previous quarter, seasonally adjusted", Transformation.CHANGE_ON_PREVIOUS_PERIOD, ADJUSTED)
                add(previous.copy(from = LocalDate.of(1996, 4, 1)), it)
            }
        },
        Table(
            2072, dataset(2072, "Contas econômicas trimestrais"), url, SidraPeriod.QUARTER, ACCOUNTS_OUT, LocalDate.of(2000, 1, 1),
            byState = false,
        ).apply { accounts.forEach { add(it) } },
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

    fun division(id: Long, name: String, what: String) = Category(544, id, name, "manufacture of $what")
    // Two divisions are served as "-" before 2012.
    val since2012 = LocalDate.of(2012, 1, 1)
    val divisions = listOf(
        division(129317, "3.10 Fabricação de produtos alimentícios", "food products") to null,
        division(129318, "3.11 Fabricação de bebidas", "beverages") to null,
        division(129319, "3.12 Fabricação de produtos do fumo", "tobacco products") to null,
        division(129320, "3.13 Fabricação de produtos têxteis", "textiles") to null,
        division(129321, "3.14 Confecção de artigos do vestuário e acessórios", "wearing apparel") to null,
        division(129322, "3.15 Preparação de couros e fabricação de artefatos de couro, artigos para viagem e calçados", "leather and footwear") to null,
        division(129323, "3.16 Fabricação de produtos de madeira", "wood products") to null,
        division(129324, "3.17 Fabricação de celulose, papel e produtos de papel", "pulp and paper") to null,
        Category(544, 129325, "3.18 Impressão e reprodução de gravações", "printing and reproduction of recordings") to since2012,
        division(129326, "3.19 Fabricação de coque, de produtos derivados do petróleo e de biocombustíveis", "coke, oil products and biofuels") to null,
        division(56689, "3.20 Fabricação de produtos químicos", "chemicals") to null,
        division(129330, "3.21 Fabricação de produtos farmoquímicos e farmacêuticos", "pharmaceuticals") to null,
        division(129331, "3.22 Fabricação de produtos de borracha e de material plástico", "rubber and plastic products") to null,
        division(129332, "3.23 Fabricação de produtos de minerais não metálicos", "non-metallic mineral products") to null,
        division(129333, "3.24 Metalurgia", "basic metals") to null,
        division(129334, "3.25 Fabricação de produtos de metal, exceto máquinas e equipamentos", "metal products") to null,
        division(129335, "3.26 Fabricação de equipamentos de informática, produtos eletrônicos e ópticos", "computer, electronic and optical products") to null,
        division(129336, "3.27 Fabricação de máquinas, aparelhos e materiais elétricos", "electrical equipment") to null,
        division(129337, "3.28 Fabricação de máquinas e equipamentos", "machinery and equipment") to null,
        division(129338, "3.29 Fabricação de veículos automotores, reboques e carrocerias", "motor vehicles and trailers") to null,
        division(129339, "3.30 Fabricação de outros equipamentos de transporte, exceto veículos automotores", "other transport equipment") to null,
        division(129340, "3.31 Fabricação de móveis", "furniture") to null,
        division(129341, "3.32 Fabricação de produtos diversos", "other products") to null,
        Category(544, 129342, "3.33 Manutenção, reparação e instalação de máquinas e equipamentos", "repair and installation of machinery") to since2012,
    )

    fun use(id: Long, name: String, title: String) = Category(543, id, name, title)
    val uses = listOf(
        use(129278, "1 Bens de capital", "capital goods"),
        use(129283, "2 Bens intermediários", "intermediate goods"),
        use(129300, "3 Bens de consumo", "consumer goods"),
        use(129301, "31 Bens de consumo duráveis", "durable consumer goods"),
        use(129305, "32 Bens de consumo semiduráveis e não duráveis", "semi-durable and non-durable consumer goods"),
    )
    // Their seasonally adjusted index is served as "-" throughout.
    val unadjustedUses = listOf(
        use(129306, "321 Bens de consumo semiduráveis", "semi-durable consumer goods"),
        use(129307, "322 Bens de consumo não duráveis", "non-durable consumer goods"),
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

    /** States get the volume only, unadjusted and adjusted. */
    fun Table.states(flow: Flow, unadjustedCode: Int, adjustedCode: Int) = STATES.forEach {
        add(unadjusted(unadjustedCode, flow.indicator, flow.title), flow.category, state = it)
        add(adjusted(adjustedCode, flow.indicator, flow.title), flow.category, state = it)
    }

    val production = dataset(8888, "Produção Física Industrial, por seções e atividades industriais")
    val productionByUse = dataset(8887, "Produção Física Industrial, por grandes categorias econômicas")
    val retailData = dataset(8880, "Índice e variação da receita nominal e do volume de vendas no comércio varejista (2022 = 100)")
    val extendedData = dataset(8881, "Índice e variação da receita nominal e do volume de vendas no comércio varejista ampliado (2022 = 100)")
    val servicesData = dataset(5906, "Índice e variação da receita nominal e do volume de serviços (2022 = 100)")
    val retailFrom = LocalDate.of(2000, 1, 1)
    val servicesFrom = LocalDate.of(2011, 1, 1)

    // The states the survey covers. Three of them have no seasonally adjusted index at all, and four start late.
    fun only(vararg codes: String) = STATES.filter { it.first in codes }
    val unadjustedOnly = only("21", "24", "50")
    val surveyed = only("13", "15", "23", "26", "29", "31", "32", "33", "35", "41", "42", "43", "51", "52")
    fun productionFrom(state: String) = when (state) {
        "51" -> LocalDate.of(2012, 1, 1)
        "21", "24", "50" -> LocalDate.of(2022, 1, 1)
        else -> null
    }

    fun part(id: Long, name: String, title: String) = Category(85, id, name, title)
    fun service(id: Long, name: String, title: String) = Category(12355, id, name, title)
    val since2003 = LocalDate.of(2003, 1, 1)
    val retailActivities = listOf(
        part(90671, "Combustíveis e lubrificantes", "fuels and lubricants") to null,
        part(90672, "Hipermercados, supermercados, produtos alimentícios, bebidas e fumo", "supermarkets, food, beverages and tobacco") to null,
        part(90673, "Tecidos, vestuário e calçados", "fabrics, clothing and footwear") to null,
        part(2759, "Móveis e eletrodomésticos", "furniture and home appliances") to null,
        part(
            103155, "Artigos farmacêuticos, médicos, ortopédicos, de perfumaria e cosméticos", "pharmaceutical, medical and cosmetic articles",
        ) to since2003,
        part(103158, "Outros artigos de uso pessoal e doméstico", "other personal and household articles") to since2003,
    )
    // Only the extended trade has these two.
    val extendedActivities = listOf(
        part(103159, "Veículos, motocicletas, partes e peças", "vehicles, motorcycles and parts") to null,
        part(2762, "Material de construção", "building materials") to since2003,
    )
    val serviceActivities = listOf(
        service(106869, "1. Serviços prestados às famílias", "services to households"),
        service(106874, "2. Serviços de informação e comunicação", "information and communication services"),
        service(31399, "3. Serviços profissionais, administrativos e complementares", "professional and administrative services"),
        service(106876, "4. Transportes, serviços auxiliares aos transportes e correio", "transport and mail services"),
        service(31426, "5. Outros serviços", "other services"),
    )

    /** One index of each activity, unadjusted and adjusted. */
    fun Table.activities(flow: Flow, activities: List<Pair<Category, LocalDate?>>, unadjustedCode: Int, adjustedCode: Int) =
        activities.forEach { (activity, from) ->
            add(unadjusted(unadjustedCode, flow.indicator, flow.title).copy(from = from), flow.category, activity)
            add(adjusted(adjustedCode, flow.indicator, flow.title).copy(from = from), flow.category, activity)
        }

    val retailByActivity = dataset(8882, "Índice e variação da receita nominal e do volume de vendas no comércio varejista, por atividades (2022 = 100)")
    val extendedByActivity = dataset(
        8883, "Índice e variação da receita nominal e do volume de vendas no comércio varejista ampliado, por atividades (2022 = 100)",
    )
    val servicesByActivity = dataset(
        8688, "Índice e variação da receita nominal e do volume de serviços, por atividades de serviços e suas subdivisões (2022 = 100)",
    )

    return listOf(
        monthly(production, 8888, LocalDate.of(2002, 1, 1)) {
            industries.forEach { category -> industryMeasures.forEach { add(it, category) } }
            divisions.forEach { (category, from) -> industryMeasures.forEach { add(it.copy(from = from), category) } }
        },
        monthly(productionByUse, 8887, LocalDate.of(2002, 1, 1)) {
            uses.forEach { category -> industryMeasures.forEach { add(it, category) } }
            unadjustedUses.forEach { add(industryMeasures.first(), it) }
        },
        monthly(production, 8888, LocalDate.of(2002, 1, 1), byState = true) {
            val (raw, smoothed) = industryMeasures
            val general = industries.first()
            (surveyed + unadjustedOnly).forEach { add(raw.copy(from = productionFrom(it.first)), general, state = it) }
            surveyed.forEach { add(smoothed.copy(from = productionFrom(it.first)), general, state = it) }
        },
        monthly(retailByActivity, 8882, retailFrom) { retail.forEach { activities(it, retailActivities, 7169, 7170) } },
        // Nominal revenue of these two is served as "..." in every month.
        monthly(extendedByActivity, 8883, retailFrom) { activities(extended.first(), extendedActivities, 7169, 7170) },
        monthly(servicesByActivity, 8688, servicesFrom) {
            services.forEach { flow -> activities(flow, serviceActivities.map { it to null }, 7167, 7168) }
        },
        monthly(retailData, 8880, retailFrom) { national(retail, 7169, 7170) },
        monthly(retailData, 8880, retailFrom, byState = true) { states(retail.first(), 7169, 7170) },
        monthly(extendedData, 8881, LocalDate.of(2003, 1, 1)) { national(extended, 7169, 7170) },
        // The states are served as "..." throughout 2003.
        monthly(extendedData, 8881, LocalDate.of(2004, 1, 1), byState = true) { states(extended.first(), 7169, 7170) },
        monthly(servicesData, 5906, servicesFrom) { national(services, 7167, 7168) },
        monthly(servicesData, 5906, servicesFrom, byState = true) { states(services.first(), 7167, 7168) },
    )
}

private fun prices(url: String): List<Table> {
    fun monthly(
        dataset: Dataset, number: Int, from: LocalDate, publication: AfterPeriodEnds = PRICES_OUT, byState: Boolean = false,
        fill: Table.() -> Unit,
    ) = Table(number, dataset, url, SidraPeriod.MONTH, publication, from, byState).apply(fill)

    fun change(code: Int, indicator: Indicator, title: String, transformation: Transformation) =
        Measure(code, "%", Units.percent, indicator, title, RECENT_YEAR, transformation)

    fun level(code: Int, indicator: Indicator, title: String, sidraUnit: String, unit: MeasurementUnit) =
        Measure(code, sidraUnit, unit, indicator, title, RECENT_YEAR)

    val weight = indicator("ipca-weight", "Peso mensal no IPCA", "Monthly weight of a group of goods and services in the IPCA basket")
    val inpc = indicator(
        "inpc", "Índice Nacional de Preços ao Consumidor",
        "Consumer price inflation for lower-income households",
    )
    val inpcWeight = indicator("inpc-weight", "Peso mensal no INPC", "Monthly weight of a group of goods and services in the INPC basket")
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

    val ipca15 = indicator("ipca-15", "IPCA-15", "Consumer price inflation measured from mid-month to mid-month, a preview of the IPCA")
    val producer = indicator(
        "ipp", "Índice de Preços ao Produtor",
        "Producer prices at the factory gate, extractive and manufacturing industries (IPP)",
    )
    // General and extractive industry start in December 2013, manufacturing four years earlier. Before that IBGE serves "-".
    fun industry(id: Long, name: String, title: String, total: Boolean = false) = Category(842, id, name, title, total)
    val producers = listOf(
        industry(46608, "Indústria Geral", "general industry", total = true) to LocalDate.of(2013, 12, 1),
        industry(46609, "B Indústrias Extrativas", "mining and quarrying") to LocalDate.of(2013, 12, 1),
        industry(46610, "C Indústrias de Transformação", "manufacturing") to LocalDate.of(2009, 12, 1),
    )
    val cost = level(48, construction, "Construction cost per square metre", "Reais", SidraUnits.reaisPerSquareMetre)
    val costChange = change(1196, construction, "Construction cost per square metre, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD)
    val constructionData = dataset(2296, "Custo médio m² em moeda corrente e variações percentuais no mês, no ano e em doze meses")

    val currentIpca = dataset(
        7060,
        "IPCA - Variação mensal, acumulada no ano, acumulada em 12 meses e peso mensal, para o índice geral, grupos, " +
            "subgrupos, itens e subitens de produtos e serviços (a partir de janeiro/2020)",
    )
    val currentInpc = dataset(
        7063,
        "INPC - Variação mensal, acumulada no ano, acumulada em 12 meses e peso mensal, para o índice geral, grupos, " +
            "subgrupos, itens e subitens de produtos e serviços (a partir de janeiro/2020)",
    )

    // The six surveyed municipalities, and the month each entered the index. IBGE's ten metropolitan regions are its
    // territorial level 7, which we have no geography for, so they are not read.
    val surveyed = mapOf(
        "5208707" to LocalDate.of(2012, 1, 1), "5300108" to LocalDate.of(2012, 1, 1), "5002704" to LocalDate.of(2014, 1, 1),
        "1200401" to LocalDate.of(2018, 5, 1), "2111300" to LocalDate.of(2018, 5, 1), "2800308" to LocalDate.of(2018, 5, 1),
    )
    val cities = CAPITALS.filter { it.first in surveyed }

    /** The general index and the monthly change of each group, of one index in each surveyed municipality. */
    fun municipal(data: Dataset, number: Int, indicator: Indicator, name: String, codes: List<Int>, through: LocalDate? = null): Table {
        val (monthlyCode, yearToDateCode, yearlyCode) = codes
        val start = LocalDate.of(if (through == null) 2020 else 2012, 1, 1)
        return Table(number, data, url, SidraPeriod.MONTH, PRICES_OUT, start, byState = false, capitals = true, through = through).apply {
            val general = listOf(
                change(monthlyCode, indicator, "$name, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD),
                // The first eleven months of the current tables are served as "...".
                change(yearlyCode, indicator, "$name, 12-month change", Transformation.CHANGE_OVER_12_MONTHS),
                change(yearToDateCode, indicator, "$name, year-to-date change", Transformation.CHANGE_YEAR_TO_DATE),
            )
            val byGroup = change(monthlyCode, indicator, "$name by group, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD)
            cities.forEach { city ->
                val from = maxOf(start, surveyed.getValue(city.first))
                general.forEach { add(it.copy(from = from), groups.first(), capital = city) }
                groups.drop(1).forEach { add(byGroup.copy(from = from), it, capital = city) }
            }
        }
    }

    val oldEnd = LocalDate.of(2019, 12, 31)
    val ipcaCodes = listOf(63, 69, 2265)
    val inpcCodes = listOf(44, 68, 2292)
    // As with the national groups, the tables of 2012 to 2019 are datasets of their own and are not spliced.
    val municipalPrices = listOf(
        municipal(currentIpca, 7060, IPCA, "IPCA", ipcaCodes),
        municipal(currentInpc, 7063, inpc, "INPC", inpcCodes),
        municipal(
            dataset(
                1419,
                "IPCA - Variação mensal, acumulada no ano, acumulada em 12 meses e peso mensal, para o índice geral, grupos, " +
                    "subgrupos, itens e subitens de produtos e serviços (de janeiro/2012 até dezembro/2019)",
            ),
            1419, IPCA, "IPCA", ipcaCodes, oldEnd,
        ),
        municipal(
            dataset(
                1100,
                "INPC - Variação mensal, acumulada no ano, acumulada em 12 meses e peso mensal, para o índice geral, grupos, " +
                    "subgrupos, itens e subitens de produtos e serviços (de janeiro/2012 até dezembro/2019)",
            ),
            1100, inpc, "INPC", inpcCodes, oldEnd,
        ),
    )

    return municipalPrices + listOf(
        monthly(
            dataset(
                3065,
                "IPCA15 - Série histórica com número-índice, variação mensal e variações acumuladas em 3 meses, em 6 meses, no ano " +
                    "e em 12 meses (a partir de maio/2000)",
            ),
            3065, LocalDate.of(2000, 5, 1), PREVIEW_OUT,
        ) {
            add(change(355, ipca15, "IPCA-15, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD))
            add(change(1120, ipca15, "IPCA-15, 12-month change", Transformation.CHANGE_OVER_12_MONTHS))
            add(change(356, ipca15, "IPCA-15, year-to-date change", Transformation.CHANGE_YEAR_TO_DATE))
            add(level(1117, ipca15, "IPCA-15, index level", "Número-índice", SidraUnits.index1993))
        },
        monthly(
            dataset(
                6903,
                "Índice de Preços ao Produtor, por tipo de índice, indústria geral, indústrias extrativas e indústrias de " +
                    "transformação e atividades (dezembro de 2018 = 100)",
            ),
            6903, LocalDate.of(2009, 12, 1), PRODUCER_PRICES_OUT,
        ) {
            producers.forEach { (category, indexFrom) ->
                val index = level(10008, producer, "Producer price index", "Número-índice", SidraUnits.index2018)
                val monthly = change(1396, producer, "Producer prices, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD)
                val yearly = change(1394, producer, "Producer prices, 12-month change", Transformation.CHANGE_OVER_12_MONTHS)
                add(index.copy(from = indexFrom), category)
                add(monthly.copy(from = indexFrom.plusMonths(1)), category)
                add(yearly.copy(from = indexFrom.plusMonths(12)), category)
            }
        },
        monthly(dataset(1737, "IPCA: série histórica"), 1737, LocalDate.of(1979, 12, 1)) {
            add(change(2265, IPCA, "IPCA, 12-month change", Transformation.CHANGE_OVER_12_MONTHS))
            add(change(63, IPCA, "IPCA, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD))
            add(change(69, IPCA, "IPCA, year-to-date change", Transformation.CHANGE_YEAR_TO_DATE))
            add(level(2266, IPCA, "IPCA, index level", "Número-índice", SidraUnits.index1993))
        },
        // Weights and groups since 2020. A dataset of its own, not to be spliced with table 1737.
        monthly(currentIpca, 7060, LocalDate.of(2020, 1, 1)) {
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
            // The year 1979 is served without year-to-date changes.
            add(change(68, inpc, "INPC, year-to-date change", Transformation.CHANGE_YEAR_TO_DATE).copy(from = LocalDate.of(1980, 1, 1)))
            add(level(2289, inpc, "INPC, index level", "Número-índice", SidraUnits.index1993))
        },
        // The same groups for the INPC, also since 2020.
        monthly(currentInpc, 7063, LocalDate.of(2020, 1, 1)) {
            val measures = listOf(
                change(44, inpc, "INPC by group, monthly change", Transformation.CHANGE_ON_PREVIOUS_PERIOD),
                // The first eleven months of the table are served as "...".
                change(2292, inpc, "INPC by group, 12-month change", Transformation.CHANGE_OVER_12_MONTHS).copy(from = LocalDate.of(2020, 12, 1)),
                level(45, inpcWeight, "INPC by group, monthly weight", "%", Units.percent),
            )
            groups.forEach { group -> measures.forEach { add(it, group) } }
        },
        monthly(constructionData, 2296, LocalDate.of(1986, 3, 1)) {
            add(cost)
            add(costChange)
            // Served as "..." until September 2012.
            val since = LocalDate.of(2012, 9, 1)
            fun component(code: Int, id: String, name: String, title: String) = level(
                code,
                indicator(id, name, "Average construction cost per square metre of $title in current reais (SINAPI)"),
                "Construction cost per square metre, $title", "Reais", SidraUnits.reaisPerSquareMetre,
            ).copy(from = since)
            listOf(
                component(
                    2119, "construction-material-cost-per-m2", "Custo médio da construção por metro quadrado, componente material (SINAPI)",
                    "materials",
                ),
                component(
                    2120, "construction-labour-cost-per-m2", "Custo médio da construção por metro quadrado, componente mão de obra (SINAPI)",
                    "labour",
                ),
                change(1197, construction, "Construction cost per square metre, year-to-date change", Transformation.CHANGE_YEAR_TO_DATE)
                    .copy(from = since),
                change(1198, construction, "Construction cost per square metre, 12-month change", Transformation.CHANGE_OVER_12_MONTHS)
                    .copy(from = since),
            ).forEach { add(it, byName = true) }
        },
        // States are served as "..." until September 2012.
        monthly(constructionData, 2296, LocalDate.of(2012, 9, 1), byState = true) {
            STATES.forEach {
                add(cost, state = it)
                add(costChange, state = it)
            }
        },
    )
}

private fun yearly(url: String): List<Table> {
    fun table(dataset: Dataset, number: Int, from: LocalDate, publication: AfterPeriodEnds, byState: Boolean = false, fill: Table.() -> Unit) =
        Table(number, dataset, url, SidraPeriod.YEAR, publication, from, byState).apply(fill)

    // The estimate for a year is of 1 July, and comes out around the end of August.
    val populationOut = after(50, 100, MeasuredThrough(day = 1, month = 7))
    val accountsOut = after(330, 400)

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

    // Value added by sector is served as "..." for 2022 and 2023, where GDP and the share of Brazil are there.
    fun valueAdded(code: Int, id: String, name: String, title: String) = Measure(
        code, "Mil Reais", SidraUnits.reaisThousand,
        indicator(id, name, "$title at current prices, 2010 reference (GDP of Municipalities)"), title, ALL_EVERY_90_DAYS,
    )
    val valueAddedBySector = listOf(
        valueAdded(498, "gross-value-added", "Valor adicionado bruto total", "Gross value added"),
        valueAdded(513, "gross-value-added-agriculture", "Valor adicionado bruto da agropecuária", "Gross value added of agriculture"),
        valueAdded(517, "gross-value-added-industry", "Valor adicionado bruto da indústria", "Gross value added of industry"),
        valueAdded(
            6575, "gross-value-added-private-services",
            "Valor adicionado bruto dos serviços, exclusive administração, defesa, educação e saúde públicas e seguridade social",
            "Gross value added of services other than public administration, defence, education, health and social security",
        ),
        valueAdded(
            525, "gross-value-added-public-administration",
            "Valor adicionado bruto da administração, defesa, educação e saúde públicas e seguridade social",
            "Gross value added of public administration, defence, education, health and social security",
        ),
    )
    val shareOfBrazil = Measure(
        496, "%", Units.percent,
        indicator("gdp-share-of-brazil", "Participação no PIB do Brasil", "Share of a state in the GDP of Brazil, at current prices"),
        "Share of Brazil's GDP", ALL_EVERY_90_DAYS,
    )

    // The annual National Accounts. Their GDP is another publication than the regional one of table 5938.
    fun annual(code: Int, sidraUnit: String, unit: MeasurementUnit, id: String, name: String, title: String, change: Boolean = false) = Measure(
        code, sidraUnit, unit, indicator(id, name, "$title, from the annual accounts (National Accounts)"), title, ALL_EVERY_90_DAYS,
        if (change) Transformation.CHANGE_ON_PREVIOUS_PERIOD else Transformation.NONE,
    )
    val annualAccounts = listOf(
        annual(9808, "Milhões de Reais", Units.brlMillion, "gdp-national-accounts-current-prices", "PIB anual a preços correntes", "GDP at current prices"),
        annual(9810, "%", Units.percent, "gdp-annual-volume-change", "Variação em volume do PIB anual", "GDP, change in volume", change = true),
        annual(9811, "%", Units.percent, "gdp-annual-deflator-change", "Deflator do PIB, variação anual", "GDP deflator, annual change", change = true),
        annual(9812, "Reais", SidraUnits.reais, "gdp-per-capita-current-prices", "PIB per capita a preços correntes", "GDP per capita at current prices"),
        annual(
            9814, "%", Units.percent, "gdp-per-capita-volume-change", "Variação em volume do PIB per capita", "GDP per capita, change in volume",
            change = true,
        ),
    )

    // One census, not a yearly series: it ends with the year it was taken.
    val census = Measure(
        93, "Pessoas", SidraUnits.people,
        indicator("census-population", "População residente no Censo Demográfico", "Resident population counted by the 2022 census"),
        "Census resident population", ALL_EVERY_90_DAYS, through = LocalDate.of(2022, 12, 31),
    )
    val everyone = arrayOf(
        Category(2, 6794, "Total", title = null, total = true),
        Category(286, 113635, "Total", title = null, total = true),
        Category(287, 100362, "Total", title = null, total = true),
    )
    val counted = dataset(9514, "População residente, por sexo, idade e forma de declaração da idade")

    // The source has no estimates for 2007, 2010, 2022 and 2023.
    val estimates = dataset(6579, "População residente estimada")
    val regional = dataset(
        5938,
        "Produto interno bruto a preços correntes, impostos, líquidos de subsídios, sobre produtos a preços correntes e valor " +
            "adicionado bruto a preços correntes total e por atividade econômica, e respectivas participações - Referência 2010",
    )
    return listOf(
        table(counted, 9514, LocalDate.of(2022, 1, 1), after(150, 400)) { add(census, *everyone) },
        table(counted, 9514, LocalDate.of(2022, 1, 1), after(150, 400), byState = true) {
            STATES.forEach { add(census, *everyone, state = it) }
        },
        table(estimates, 6579, LocalDate.of(2001, 1, 1), populationOut) { add(population) },
        table(estimates, 6579, LocalDate.of(2001, 1, 1), populationOut, byState = true) { STATES.forEach { add(population, state = it) } },
        table(regional, 5938, LocalDate.of(2002, 1, 1), accountsOut) { (listOf(gdp) + valueAddedBySector).forEach { add(it) } },
        table(regional, 5938, LocalDate.of(2002, 1, 1), accountsOut, byState = true) {
            (listOf(gdp) + valueAddedBySector + shareOfBrazil).forEach { measure -> STATES.forEach { add(measure, state = it) } }
        },
        // The table has every municipality. We ask for the capitals. It has no GDP per capita.
        Table(5938, regional, url, SidraPeriod.YEAR, accountsOut, LocalDate.of(2002, 1, 1), byState = false, capitals = true).apply {
            (listOf(gdp) + valueAddedBySector).forEach { measure -> CAPITALS.forEach { add(measure, capital = it) } }
        },
        table(
            dataset(6784, "Produto Interno Bruto, Produto Interno Bruto per capita, População residente e Deflator"),
            6784, LocalDate.of(1996, 1, 1), after(300, 750),
        ) {
            annualAccounts.forEach { add(it) }
        },
        // The capitals' estimates, from the same table as Brazil's and the states'.
        Table(
            6579, estimates, url, SidraPeriod.YEAR, populationOut, LocalDate.of(2001, 1, 1), byState = false, capitals = true,
            onRequest = true,
        ).apply { CAPITALS.forEach { add(population, capital = it) } },
    )
}

/**
 * The Central Register of Enterprises (CEMPRE). The tables from 2022 on and table 1685, of 2006 to 2021, are different
 * series and are not spliced. Section T, served as "-" everywhere, and section U, mostly "-" or withheld, are not read.
 */
private fun companies(url: String): List<Table> {
    val registerOut = after(180, 400)
    val oldEnd = LocalDate.of(2021, 12, 31)

    fun register(code: Int, sidraUnit: String, unit: MeasurementUnit, id: String, name: String, title: String) = Measure(
        code, sidraUnit, unit, indicator(id, name, "$title in the Central Register of Enterprises (CEMPRE)"), title, ALL_EVERY_90_DAYS,
    )

    val localUnits = register(706, "Unidades", SidraUnits.count, "local-units", "Número de unidades locais", "Local units")
    val active = register(
        367, "Unidades", SidraUnits.count, "active-enterprises", "Número de empresas e outras organizações atuantes",
        "Active enterprises and other organisations",
    )
    val persons = register(707, "Pessoas", SidraUnits.people, "register-employed-persons", "Pessoal ocupado total", "Persons employed")
    val salaried = register(
        708, "Pessoas", SidraUnits.people, "register-salaried-persons", "Pessoal ocupado assalariado", "Salaried persons employed",
    )
    val wages = register(
        662, "Mil Reais", SidraUnits.reaisThousand, "register-wages", "Salários e outras remunerações", "Wages and other pay",
    )
    val wageInMinimumWages = register(
        1606, "Salários mínimos", SidraUnits.minimumWages, "register-average-wage-in-minimum-wages",
        "Salário médio mensal em salários mínimos", "Average monthly wage in minimum wages",
    )
    val wageInReais = register(
        10143, "Reais", SidraUnits.reais, "register-average-wage", "Salário médio mensal em reais", "Average monthly wage",
    )
    val totals = listOf(localUnits, active, persons, salaried, wages, wageInMinimumWages, wageInReais)

    // The count by section that IBGE states. It is below the "atuantes" of tables 9509 and 1685, and another indicator.
    val organisations = register(
        2585, "Unidades", SidraUnits.count, "register-organisations", "Número de empresas e outras organizações",
        "Enterprises and other organisations",
    )

    fun section(id: Long, name: String, title: String) = Category(12762, id, name, title)
    val sections = listOf(
        section(116830, "A Agricultura, pecuária, produção florestal, pesca e aquicultura", "agriculture, forestry and fishing"),
        section(116880, "B Indústrias extrativas", "mining and quarrying"),
        section(116910, "C Indústrias de transformação", "manufacturing"),
        section(117296, "D Eletricidade e gás", "electricity and gas"),
        section(117307, "E Água, esgoto, atividades de gestão de resíduos e descontaminação", "water, sewerage and waste management"),
        section(117329, "F Construção", "construction"),
        section(117363, "G Comércio; reparação de veículos automotores e motocicletas", "trade and repair of motor vehicles"),
        section(117484, "H Transporte, armazenagem e correio", "transport, storage and mail"),
        section(117543, "I Alojamento e alimentação", "accommodation and food"),
        section(117555, "J Informação e comunicação", "information and communication"),
        section(117608, "K Atividades financeiras, de seguros e serviços relacionados", "finance and insurance"),
        section(117666, "L Atividades imobiliárias", "real estate"),
        section(117673, "M Atividades profissionais, científicas e técnicas", "professional, scientific and technical activities"),
        section(117714, "N Atividades administrativas e serviços complementares", "administrative and support services"),
        section(117774, "O Administração pública, defesa e seguridade social", "public administration, defence and social security"),
        section(117788, "P Educação", "education"),
        section(117810, "Q Saúde humana e serviços sociais", "health and social work"),
        section(117838, "R Artes, cultura, esporte e recreação", "arts, culture, sport and recreation"),
        section(117861, "S Outras atividades de serviços", "other services"),
    )
    val allSections = Category(12762, 117897, "Total", title = null, total = true)

    val enterprises = dataset(
        9509,
        "Unidades locais, empresas e outras organizações atuantes, pessoal ocupado total, pessoal ocupado assalariado, " +
            "pessoal assalariado médio, salários e outras remunerações e salário médio mensal",
    )
    // The title's limit to the larger municipalities is for level 6: its totals for Brazil and states are those of table 9509.
    val bySection = dataset(
        9510,
        "Unidades locais, empresas e outras organizações atuantes, pessoal ocupado total, pessoal ocupado assalariado, " +
            "pessoal assalariado médio, salários e outras remunerações e salário médio mensal, por seção e divisão da " +
            "classificação de atividades (CNAE 2.0), para os municípios com 50.000 habitantes ou mais",
    )
    val counts = dataset(
        9418,
        "Empresas e outras organizações, pessoal ocupado total, pessoal ocupado assalariado, salários e outras remunerações, " +
            "por seção, divisão, grupo e classe da classificação de atividades (CNAE 2.0)",
    )
    val before = dataset(
        1685,
        "Unidades locais, empresas e outras organizações atuantes, pessoal ocupado total, pessoal ocupado assalariado, " +
            "pessoal assalariado médio, salários e outras remunerações e salário médio mensal – série encerrada em 2021",
    )

    fun table(
        data: Dataset, number: Int, byState: Boolean, onRequest: Boolean = true, from: Int = 2022, through: LocalDate? = null,
        fill: Table.() -> Unit,
    ) = Table(
        number, data, url, SidraPeriod.YEAR, registerOut, LocalDate.of(from, 1, 1), byState, through = through, onRequest = onRequest,
    ).apply(fill)

    // The table has no section of its own for the active enterprises: they are served as "-" below the total.
    val sectionMeasures = totals - active
    val closed = totals.map { it.copy(through = oldEnd, title = "${it.title} (series closed in 2021, not comparable with the one from 2022)") }

    return listOf(
        // Brazil's totals share one request, which the nightly run already made for three of them.
        table(enterprises, 9509, byState = false, onRequest = false) { totals.forEach { add(it) } },
        table(enterprises, 9509, byState = true) { totals.forEach { measure -> STATES.forEach { add(measure, state = it) } } },
        table(bySection, 9510, byState = false) { sectionMeasures.forEach { measure -> sections.forEach { add(measure, it) } } },
        table(bySection, 9510, byState = true) {
            sectionMeasures.forEach { measure -> sections.forEach { section -> STATES.forEach { add(measure, section, state = it) } } }
        },
        table(counts, 9418, byState = false) { (listOf(allSections) + sections).forEach { add(organisations, it) } },
        table(counts, 9418, byState = true) {
            (listOf(allSections) + sections).forEach { section -> STATES.forEach { add(organisations, section, state = it) } }
        },
        table(before, 1685, byState = false, from = 2006, through = oldEnd) { closed.forEach { add(it) } },
        table(before, 1685, byState = true, from = 2006, through = oldEnd) {
            closed.forEach { measure -> STATES.forEach { add(measure, state = it) } }
        },
    )
}

/**
 * Stated totals of the demographic censuses: residents of 1970 to 2010 (table 202, not spliced with 2022), and residents
 * by urban or rural situation and households by tenure in 2022.
 */
private fun censuses(url: String): List<Table> {
    val residents = indicator(
        "census-population-by-situation", "População residente nos Censos Demográficos, por situação do domicílio",
        "Resident population counted by a demographic census, in all and in urban or rural households. A state has the territory it had at each census: " +
            "in 1970 Rio de Janeiro is without Guanabara, which the table does not serve among today's states, so the states of 1970 add to less than Brazil; " +
            "Mato Grosso includes Mato Grosso do Sul until it appears in 1980, and Goiás includes Tocantins until 1991",
    )
    val households = indicator(
        "census-households-by-tenure", "Domicílios particulares permanentes ocupados, por condição de ocupação",
        "Occupied permanent private households by tenure, counted by the 2022 census. The categories nest (owned and lent each have parts of their own), so they must not all be added",
    )

    fun situation(classification: Long, name: String, title: String?, total: Boolean = false) = Category(1, classification, name, title, total)
    fun situations(all: Long) = listOf(
        situation(all, "Total", title = null, total = true),
        situation(1, "Urbana", "urban households"),
        situation(2, "Rural", "rural households"),
    )
    val bothSexes = Category(2, 0, "Total", title = null, total = true)

    fun tenure(id: Long, name: String, title: String?, total: Boolean = false) = Category(63, id, name, title, total)
    val tenures = listOf(
        tenure(95826, "Total", title = null, total = true),
        tenure(73554, "Próprio de algum morador", "owned by a resident"),
        tenure(73126, "Próprio de algum morador - já pago, herdado ou ganho", "owned by a resident: paid off, inherited or given"),
        tenure(4343, "Próprio de algum morador - ainda pagando", "owned by a resident: still being paid for"),
        tenure(1055, "Alugado", "rented"),
        tenure(73553, "Cedido ou emprestado", "lent or ceded"),
        tenure(73127, "Cedido ou emprestado - por empregador", "lent by an employer"),
        tenure(73128, "Cedido ou emprestado - por familiar", "lent by a relative"),
        tenure(73129, "Cedido ou emprestado - outra forma", "lent in another way"),
        tenure(1058, "Outra condição", "other tenure"),
    )
    val anyAdults = Category(1986, 73103, "Total", title = null, total = true)
    val anyChildren = Category(1988, 73108, "Total", title = null, total = true)

    fun both(number: Int, title: String, from: Int, through: Int, fill: Table.(Pair<String, String>?, LocalDate) -> Unit): List<Table> {
        val data = dataset(number, title)
        val end = LocalDate.of(through, 12, 31)
        fun table(byState: Boolean) = Table(
            number, data, url, SidraPeriod.YEAR, after(150, 400), LocalDate.of(from, 1, 1), byState, through = end,
        )
        return listOf(
            table(byState = false).apply { fill(null, end) },
            table(byState = true).apply { STATES.forEach { fill(it, end) } },
        )
    }

    fun persons(end: LocalDate, censuses: String) =
        Measure(93, "Pessoas", SidraUnits.people, residents, "Census resident population, $censuses", ALL_EVERY_90_DAYS, through = end)

    // A state that did not yet exist is served as "..." by table 202.
    return both(202, "População residente, por sexo e situação do domicílio", 1970, 2010) { state, end ->
        situations(all = 0).forEach { add(persons(end, "censuses of 1970 to 2010"), it, bothSexes, state = state) }
    } + both(9923, "População residente, por situação do domicílio", 2022, 2022) { state, end ->
        situations(all = 6795).forEach { add(persons(end, "census of 2022"), it, state = state) }
    } + both(
        9929,
        "Domicílios particulares permanentes ocupados, por condição de ocupação do domicílio, segundo o número de moradores " +
            "com 15 anos ou mais de idade e número de moradores com 14 anos ou menos de idade",
        2022, 2022,
    ) { state, end ->
        val count = Measure(
            381, "Unidades", SidraUnits.count, households, "Census occupied private households", ALL_EVERY_90_DAYS, through = end,
        )
        tenures.forEach { add(count, it, anyAdults, anyChildren, state = state) }
    }
}

/** Income from all sources, from the yearly visits of the PNAD Contínua. */
private fun income(url: String): List<Table> {
    val perCapita = Measure(
        10816, "Reais", SidraUnits.reais,
        indicator(
            "household-income-per-capita", "Rendimento médio mensal real domiciliar per capita",
            "Real average monthly household income per person, from all sources, at average prices of the latest year (PNAD Contínua)",
        ),
        // Each new year moves the prices that all years are stated in.
        "Real average monthly household income per capita, at the latest year's prices", ALL_EVERY_90_DAYS,
    )
    val gini = Measure(
        10681, "Índice", SidraUnits.gini,
        indicator(
            "household-income-gini", "Índice de Gini do rendimento domiciliar per capita",
            "Gini index of household income per person, from all sources (PNAD Contínua)",
        ),
        "Gini index of household income per capita", ALL_EVERY_90_DAYS,
    )
    val everyone = Category(1019, 49243, "Total", title = null, total = true)

    fun both(number: Int, title: String, measure: Measure, vararg categories: Category): List<Table> {
        val data = dataset(number, title)
        fun table(byState: Boolean) = Table(number, data, url, SidraPeriod.YEAR, HOUSEHOLD_INCOME_OUT, LocalDate.of(2012, 1, 1), byState)
        return listOf(
            table(byState = false).apply { add(measure, *categories) },
            table(byState = true).apply { STATES.forEach { add(measure, *categories, state = it) } },
        )
    }

    return both(
        7533,
        "Rendimento médio mensal real domiciliar per capita, a preços médios do último ano, por classes simples de percentual " +
            "das pessoas em ordem crescente de rendimento domiciliar per capita",
        perCapita, everyone,
    ) + both(7435, "Índice de Gini do rendimento domiciliar per capita, a preços médios do ano", gini)
}

/**
 * The annual surveys of industry (PIA), services (PAS) and trade (PAC). IBGE began a "série nova" of each with 2024,
 * in tables of its own. They are not spliced with the tables that end in 2023.
 */
private fun surveys(url: String): List<Table> {
    fun survey(data: Dataset, number: Int, from: Int, byState: Boolean, fill: Table.() -> Unit) =
        Table(number, data, url, SidraPeriod.YEAR, SURVEYS_OUT, LocalDate.of(from, 1, 1), byState).apply(fill)

    val oldEnd = LocalDate.of(2023, 12, 31)

    fun measure(code: Int, sidraUnit: String, unit: MeasurementUnit, indicator: Indicator, title: String) =
        Measure(code, sidraUnit, unit, indicator, title, ALL_EVERY_90_DAYS)
    fun money(code: Int, indicator: Indicator, title: String) = measure(code, "Mil Reais", SidraUnits.reaisThousand, indicator, title)

    val industry = money(
        811,
        indicator(
            "industrial-transformation-value", "Valor da transformação industrial",
            "Value of industrial transformation of local units of industrial enterprises with 5 or more people employed (PIA-Empresa)",
        ),
        "Value of industrial transformation",
    )

    fun services(id: String, name: String, what: String) = indicator(id, name, "$what, non-financial business services (PAS)")
    val serviceEnterprises = measure(
        630, "Unidades", SidraUnits.count, services("services-enterprises", "Número de empresas de serviços", "Enterprises"),
        "Service enterprises",
    )
    val serviceWorkers = measure(
        631, "Pessoas", SidraUnits.people,
        services("services-employed-persons", "Pessoal ocupado nas empresas de serviços", "People employed on 31 December"),
        "People employed in services",
    )
    val serviceRevenue = money(
        672, services("services-gross-revenue", "Receita bruta de serviços", "Gross revenue from services"), "Gross service revenue",
    )
    val serviceWages = services("services-wages", "Salários, retiradas e outras remunerações nos serviços", "Wages and other pay")

    fun trade(id: String, name: String, what: String) = indicator(id, name, "$what, trade enterprises (PAC)")
    val traders = measure(
        310, "Unidades", SidraUnits.count, trade("trade-enterprises", "Número de empresas comerciais", "Enterprises"), "Trade enterprises",
    )
    val tradeMeasures = listOf(
        measure(
            368, "Unidades", SidraUnits.count,
            trade("trade-local-units", "Número de unidades locais com receita de revenda", "Local units with revenue from resale"),
            "Trade local units",
        ),
        measure(
            312, "Pessoas", SidraUnits.people,
            trade("trade-employed-persons", "Pessoal ocupado nas empresas comerciais", "People employed on 31 December"),
            "People employed in trade",
        ),
        money(314, trade("trade-wages", "Salários, retiradas e outras remunerações no comércio", "Wages and other pay"), "Wages in trade"),
        money(503, trade("trade-margin", "Margem de comercialização", "Trade margin"), "Trade margin"),
        money(866, trade("trade-gross-resale-revenue", "Receita bruta de revenda de mercadorias", "Gross revenue from resale"), "Gross resale revenue"),
    )

    val industryBefore = dataset(
        5603,
        "Dados gerais das unidades locais industriais de empresas industriais com 5 ou mais pessoas ocupadas, segundo as " +
            "Grandes Regiões e as Unidades da Federação (CNAE 2.0)",
    )
    val industryNow = dataset(
        10455,
        "Dados gerais das unidades locais industriais de empresas industriais com 5 ou mais pessoas ocupadas, segundo as " +
            "Grandes Regiões e as Unidades da Federação (CNAE 2.0) (série nova)",
    )
    val servicesBefore = dataset(
        2715,
        "Dados regionalizados do segmento empresarial não-financeiro, segundo as grandes regiões, as unidades da federação e " +
            "as atividades - CNAE 2.0",
    )
    val servicesNow = dataset(
        10762,
        "Dados regionalizados do segmento empresarial não-financeiro, segundo as grandes regiões, as unidades da federação e " +
            "as atividades - CNAE 2.0 (série nova)",
    )
    val tradeBefore = dataset(
        1407,
        "Dados gerais das empresas comerciais por grandes regiões e unidades da federação de atuação das empresas e divisão " +
            "de comércio e grupo de atividade",
    )
    val tradeNow = dataset(
        10653,
        "Dados gerais das empresas comerciais por grandes regiões e unidades da federação de atuação das empresas e divisão " +
            "de comércio e grupo de atividade (série nova)",
    )

    // The tables that end have the states as a classification, not as a territorial level. Only Brazil is read from them.
    val brazil = Category(12354, 106802, "Brasil", title = null, total = true)
    val allServices = Category(12355, 107071, "Total", title = null, total = true)
    val allTrade = Category(11066, 90071, "1. Total", title = null, total = true)

    val servicesMeasuresBefore = listOf(serviceEnterprises, serviceWorkers, serviceRevenue, money(673, serviceWages, "Wages in services"))
    // The new table has another code for wages.
    val servicesMeasuresNow = listOf(serviceEnterprises, serviceWorkers, serviceRevenue, money(857, serviceWages, "Wages in services"))

    fun Table.states(measures: List<Measure>, vararg categories: Category) =
        measures.forEach { measure -> STATES.forEach { add(measure, *categories, state = it) } }

    return listOf(
        survey(industryBefore, 5603, 2007, byState = false) { add(industry.copy(through = oldEnd)) },
        survey(industryBefore, 5603, 2007, byState = true) { states(listOf(industry.copy(through = oldEnd))) },
        survey(industryNow, 10455, 2024, byState = false) { add(industry) },
        survey(industryNow, 10455, 2024, byState = true) { states(listOf(industry)) },
        survey(servicesBefore, 2715, 2007, byState = false) {
            servicesMeasuresBefore.forEach { add(it.copy(through = oldEnd), brazil, allServices) }
        },
        survey(servicesNow, 10762, 2024, byState = false) { servicesMeasuresNow.forEach { add(it, allServices) } },
        survey(servicesNow, 10762, 2024, byState = true) { states(servicesMeasuresNow, allServices) },
        survey(tradeBefore, 1407, 2007, byState = false) { tradeMeasures.forEach { add(it.copy(through = oldEnd), brazil, allTrade) } },
        survey(tradeNow, 10653, 2024, byState = false) { (listOf(traders) + tradeMeasures).forEach { add(it, allTrade) } },
        survey(tradeNow, 10653, 2024, byState = true) { states(listOf(traders) + tradeMeasures, allTrade) },
    )
}

/**
 * The annual survey of the construction industry (PAIC). Its "série nova" begins with 2024, in a table of its own that
 * is not spliced with the one of 2007 to 2023. States are those of the head office, and have values only for enterprises
 * with 5 or more people employed. With the smaller ones included they are served as "-", so Brazil is read both ways.
 */
private fun construction(url: String): List<Table> {
    fun measure(code: Int, sidraUnit: String, unit: MeasurementUnit, id: String, name: String, title: String, what: String) = Measure(
        code, sidraUnit, unit, indicator(id, name, "$what, construction enterprises (PAIC)"), title, ALL_EVERY_90_DAYS,
    )
    val measures = listOf(
        // Variable 630, all enterprises and not only the active ones, is served as "..." after 2008.
        measure(
            410, "Unidades", SidraUnits.count, "construction-enterprises", "Número de empresas de construção ativas",
            "Active construction enterprises", "Active enterprises",
        ),
        measure(
            631, "Pessoas", SidraUnits.people, "construction-employed-persons", "Pessoal ocupado nas empresas de construção",
            "People employed in construction", "People employed on 31 December",
        ),
        measure(
            673, "Mil Reais", SidraUnits.reaisThousand, "construction-wages",
            "Salários, retiradas e outras remunerações na construção", "Wages in construction", "Wages and other pay",
        ),
        measure(
            1241, "Mil Reais", SidraUnits.reaisThousand, "construction-value-of-works",
            "Valor das incorporações, obras e/ou serviços da construção", "Value of construction developments, works and services",
            "Value of developments, works and services",
        ),
    )
    val everyone = Category(319, 104029, "Total", title = null, total = true)
    val fiveOrMore = Category(319, 104030, "5 ou mais pessoas", "enterprises with 5 or more people employed")

    fun vintage(data: Dataset, number: Int, from: Int, through: LocalDate?): List<Table> {
        fun table(byState: Boolean) = Table(
            number, data, url, SidraPeriod.YEAR, SURVEYS_OUT, LocalDate.of(from, 1, 1), byState, through = through, onRequest = true,
        )
        val ending = measures.map { it.copy(through = through) }
        return listOf(
            table(byState = false).apply { ending.forEach { add(it, everyone); add(it, fiveOrMore) } },
            table(byState = true).apply { ending.forEach { measure -> STATES.forEach { add(measure, fiveOrMore, state = it) } } },
        )
    }

    return vintage(
        dataset(1757, "Dados gerais das empresas de construção, segundo as faixas de pessoal ocupado"),
        1757, 2007, LocalDate.of(2023, 12, 31),
    ) + vintage(
        dataset(10441, "Dados gerais das empresas de construção, segundo as faixas de pessoal ocupado (série nova)"),
        10441, 2024, through = null,
    )
}

/**
 * IBGE's quarterly livestock surveys, for Brazil only, where no total is zero. The months inside a quarter are a
 * classification of these tables, not periods of their own, and only the quarter's total is asked for, as are the
 * totals of every other classification. Egg production is read from table 7524: table 915 is closed at the first
 * quarter of 2024 and differs from it.
 */
private fun livestock(url: String): List<Table> {
    fun total(classification: Int, id: Long) = Category(classification, id, "Total", title = null, total = true)
    val quarter = Category(12716, 115236, "Total do trimestre", title = null, total = true)
    val inspection = total(12529, 118225)

    fun measure(code: Int, sidraUnit: String, unit: MeasurementUnit, id: String, name: String, title: String, what: String) =
        Measure(code, sidraUnit, unit, indicator(id, name, what), title, ALL_EVERY_30_DAYS)

    fun table(number: Int, title: String, from: Int = 1997, onRequest: Boolean = false, fill: Table.() -> Unit) = Table(
        number, dataset(number, title), url, SidraPeriod.QUARTER, LIVESTOCK_OUT, LocalDate.of(from, 1, 1), byState = false,
        onRequest = onRequest,
    ).apply(fill)

    fun slaughter(number: Int, animal: String, animais: String, one: String, vararg categories: Category) =
        table(number, "Abate de $animais, por trimestre") {
            val survey = "under federal, state or municipal inspection (Pesquisa Trimestral do Abate de Animais)"
            add(
                measure(
                    284, "Cabeças", SidraUnits.head, "$one-slaughtered", "Abate de $animais: animais abatidos",
                    "$animal slaughtered in the quarter", "$animal slaughtered $survey",
                ),
                *categories, inspection, quarter,
            )
            add(
                measure(
                    285, "Quilogramas", SidraUnits.kilograms, "$one-carcass-weight", "Abate de $animais: peso total das carcaças",
                    "Carcass weight of ${animal.lowercase()} slaughtered in the quarter",
                    "Total carcass weight of ${animal.lowercase()} slaughtered $survey",
                ),
                *categories, inspection, quarter,
            )
        }

    return listOf(
        slaughter(1092, "Cattle", "bovinos", "cattle", total(18, 992)),
        slaughter(1093, "Pigs", "suínos", "pig"),
        slaughter(1094, "Chickens", "frangos", "chicken"),
        table(1086, "Leite cru adquirido e industrializado, por trimestre") {
            fun milk(code: Int, id: String, name: String, kind: String) = measure(
                code, "Mil litros", SidraUnits.litresThousand, id, name, "Raw milk $kind in the quarter",
                "Raw milk $kind by dairies under federal, state or municipal inspection (Pesquisa Trimestral do Leite)",
            )
            add(milk(282, "raw-milk-acquired", "Leite cru adquirido", "acquired"), inspection, quarter)
            add(milk(283, "raw-milk-industrialised", "Leite cru industrializado", "industrialised"), inspection, quarter)
        },
        table(1088, "Couro cru inteiro de bovino adquirido para curtimento, por trimestre", from = 1999, onRequest = true) {
            add(
                measure(
                    622, "Unidades", SidraUnits.count, "cattle-hides-acquired", "Couro cru de bovino adquirido para curtimento",
                    "Whole raw cattle hides acquired by tanneries in the quarter",
                    "Whole raw cattle hides acquired for tanning, from all origins (Pesquisa Trimestral do Couro)",
                ),
                total(11531, 119293), quarter,
            )
        },
        table(7524, "Ovos de galinha produzidos, por trimestre", from = 1987, onRequest = true) {
            add(
                measure(
                    29, "Mil dúzias", SidraUnits.dozensThousand, "hen-eggs-produced", "Produção de ovos de galinha",
                    "Hen eggs produced in the quarter",
                    "Hen eggs produced, for consumption and for hatching (Produção de Ovos de Galinha)",
                ),
                total(1835, 72208), quarter,
            )
        },
    )
}
