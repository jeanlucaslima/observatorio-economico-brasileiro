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

/**
 * The 26 state capitals, by the 7-digit codes and names that the API's `/entes` marks as capitals. It also marks Brasília, whose
 * figures are held as those of the Federal District.
 */
internal val SICONFI_CAPITALS: List<Pair<String, String>> = listOf(
    "1100205" to "Porto Velho", "1200401" to "Rio Branco", "1302603" to "Manaus", "1400100" to "Boa Vista", "1501402" to "Belém",
    "1600303" to "Macapá", "1721000" to "Palmas", "2111300" to "São Luís", "2211001" to "Teresina", "2304400" to "Fortaleza",
    "2408102" to "Natal", "2507507" to "João Pessoa", "2611606" to "Recife", "2704302" to "Maceió", "2800308" to "Aracaju",
    "2927408" to "Salvador", "3106200" to "Belo Horizonte", "3205309" to "Vitória", "3304557" to "Rio de Janeiro",
    "3550308" to "São Paulo", "4106902" to "Curitiba", "4205407" to "Florianópolis", "4314902" to "Porto Alegre",
    "5002704" to "Campo Grande", "5103403" to "Cuiabá", "5208707" to "Goiânia",
)

/** We did not find a statement of the data's licence. */
internal val SICONFI_DCA_CAPITALS = Dataset(
    "stn-siconfi-dca-capitals", "DCA_CAPITAIS", "Siconfi: Declaração de Contas Anuais das capitais dos estados", STN.id, "https://siconfi.tesouro.gov.br",
)

internal val SICONFI_RGF_CAPITALS = Dataset(
    "stn-siconfi-rgf-capitals", "RGF_CAPITAIS", "Siconfi: Relatório de Gestão Fiscal do Poder Executivo das capitais dos estados", STN.id,
    "https://siconfi.tesouro.gov.br",
)

/** The taxes of a state, and nothing a city collects. */
private val STATE_ONLY = listOf("revenue-icms", "revenue-ipva", "revenue-itcd")

private fun account(code: String, name: String) = "RO$code" to "$code - $name"

private const val FPM = "Cota-Parte do Fundo de Participação dos Municípios"

/**
 * The FPM is stated whole until 2017 and from 2022. From 2018 to 2021 the accounts have its monthly quota and each of its extra
 * ones apart, and no line for the whole, which is not summed here. The monthly quota goes on from 2018.
 */
private val FPM_LINES: List<DcaLine> = listOf(
    DcaLine(
        "revenue-fpm-2013-2017", DcaStatement.REVENUE, "FPM", "Revenue from the share of the FPM, the Union's fund for municipalities (classification until 2017)",
        listOf("RO1.7.2.1.01.02.00" to "1.7.2.1.01.02.00 - $FPM ¿ FPM"), 2013..2017,
    ),
    DcaLine(
        "revenue-fpm-monthly", DcaStatement.REVENUE, "FPM, cota mensal", "Revenue from the monthly quota of the FPM, without its extra quotas (classification from 2018)",
        listOf(
            "RO1.7.1.8.01.2.0" to "1.7.1.8.01.2.0 $FPM - Cota Mensal",
            account("1.7.1.8.01.2.0", "$FPM - Cota Mensal"),
            account("1.7.1.1.51.1.0", "$FPM - Cota Mensal"),
        ),
        2018..Int.MAX_VALUE,
    ),
    DcaLine(
        "revenue-fpm", DcaStatement.REVENUE, "FPM", "Revenue from the share of the FPM, the Union's fund for municipalities, extra quotas included (from 2022)",
        listOf("RO1.7.1.1.51.0.0" to "1.7.1.1.51.0.0 -$FPM - FPM"), // no space in the source
        2022..Int.MAX_VALUE,
    ),
)

/**
 * The lines of the states' accounts that a city has, and in the place of the states' taxes its own and what it gets of others'.
 * Names as seen in the accounts of São Paulo for every year from 2013 to 2025, of Manaus and Porto Alegre for 2014, 2018 and
 * 2024, and of seven other capitals for one year each.
 */
internal val CAPITAL_DCA_LINES: List<DcaLine> = buildList {
    val shared = DCA_LINES.filterNot { line -> STATE_ONLY.any { line.slug.startsWith(it) } }
    val (expenditure, revenue) = shared.partition { it.statement == DcaStatement.EXPENDITURE }
    addAll(revenue)
    addAll(
        reclassified(
            "revenue-iss", "ISS", "Revenue from ISS, the tax on services",
            "RO1.1.1.3.05.00.00" to "1.1.1.3.05.00.00 - Imposto sobre Serviços de Qualquer Natureza ¿ ISSQN",
            listOf(
                "RO1.1.1.8.02.3.0" to "1.1.1.8.02.3.0 Imposto sobre Serviços de Qualquer Natureza",
                account("1.1.1.8.02.3.0", "Imposto sobre Serviços de Qualquer Natureza"),
                account("1.1.1.4.51.1.0", "Imposto sobre Serviços de Qualquer Natureza - ISSQN"),
            ),
        ),
    )
    addAll(
        reclassified(
            "revenue-iptu", "IPTU", "Revenue from IPTU, the tax on urban property",
            "RO1.1.1.2.02.00.00" to "1.1.1.2.02.00.00 - Imposto sobre a Propriedade Predial e Territorial Urbana ¿ IPTU",
            tax("Imposto sobre a Propriedade Predial e Territorial Urbana", "1.1.1.8.01.1.0", "1.1.1.2.50.0.0"),
        ),
    )
    addAll(
        reclassified(
            "revenue-itbi", "ITBI", "Revenue from ITBI, the tax on sales of real estate",
            "RO1.1.1.2.08.00.00" to "1.1.1.2.08.00.00 - Imposto sobre Transmissão \"Inter Vivos\" de Bens Imóveis e de Direitos Reais sobre Imóveis ¿ ITBI",
            listOf(
                "RO1.1.1.8.01.4.0" to "1.1.1.8.01.4.0 Imposto sobre Transmissão ¿Inter Vivos¿ de Bens Imóveis e de Direitos Reais sobre Imóveis",
                account("1.1.1.8.01.4.0", "Imposto sobre Transmissão ¿Inter Vivos¿ de Bens Imóveis e de Direitos Reais sobre Imóveis"),
                account("1.1.1.2.53.0.0", "Impostos sobre Transmissão \"Inter Vivos\" de Bens Imóveis e de Direitos Reais sobre Imóveis"),
            ),
        ),
    )
    addAll(FPM_LINES)
    addAll(
        reclassified(
            "revenue-icms-share", "Cota-Parte do ICMS", "Revenue from the municipality's share of the state's ICMS",
            "RO1.7.2.2.01.01.00" to "1.7.2.2.01.01.00 - Cota-Parte do ICMS",
            tax("Cota-Parte do ICMS", "1.7.2.8.01.1.0", "1.7.2.1.50.0.0"),
        ),
    )
    addAll(expenditure)
}

private val MUNICIPAL = Dimension("institutional-sector", "observatorio-sector", "municipal-governments", "Governos municipais")

private fun place(code: String, name: String) = listOf(Dimension.geography(GeographyScheme.MUNICIPALITY, code, name), MUNICIPAL)

/**
 * What the capitals declared to the National Treasury: their yearly accounts, and their fiscal management reports.
 *
 * They are datasets of their own, apart from the states'. A whole history is one request per capital and year for each of the two:
 * 364 and 312 by 2026, more than a run may make at once.
 */
internal fun siconfiCapitals(url: String = "https://apidatalake.tesouro.gov.br/ords/siconfi/tt"): PortfolioPart {
    val accounts = capitalAccounts(url)
    val reports = capitalReports(url)
    return PortfolioPart(
        sources = accounts.sources,
        datasets = accounts.datasets + reports.datasets,
        distributions = accounts.distributions + reports.distributions,
        indicators = accounts.indicators + reports.indicators,
        series = accounts.series + reports.series,
        services = accounts.services + reports.services,
        onRequest = true,
    )
}

private fun capitalAccounts(url: String): PortfolioPart {
    val api = Distribution("stn-siconfi-dca-capitals-api", SICONFI_DCA_CAPITALS.id, "Siconfi API, endpoint dca, of the capitals", url)
    val all = SICONFI_CAPITALS.flatMap { capital -> CAPITAL_DCA_LINES.map { capital to it } }
    val first = CAPITAL_DCA_LINES.minOf { it.years.first }
    // The range, and how often accounts are corrected, are the estimates made for the states.
    val descriptors = all.map { (capital, line) ->
        SeriesDescriptor(
            line.series(capital.first), api.id, YearsFrom(line.years.first), AfterPeriodEnds(Duration.ofDays(120), Duration.ofDays(240), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(first, 1, 1), line.years.last.takeIf { it != Int.MAX_VALUE }?.let { LocalDate.of(it, 1, 1) }),
            RevisionPolicy(RevisionScope.Latest(3), Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(SICONFI_DCA_CAPITALS),
        distributions = listOf(api),
        indicators = CAPITAL_DCA_LINES.map {
            Indicator(
                "municipal-${it.slug}", "MUNICIPAL_${it.slug.uppercase().replace('-', '_')}", it.name, STN.id,
                "${it.title}: ${it.statement.label} of a municipal government, as declared in its yearly accounts",
            )
        },
        series = all.map { (capital, line) ->
            val (code, name) = capital
            Series(
                line.series(code), "${line.statement.annex}/${line.accounts.last().first}/$code", "Município de $name: ${line.title}, ${line.statement.label}",
                "municipal-${line.slug}", SICONFI_DCA_CAPITALS.id, Frequency.YEARLY, Transformation.NONE, reais, place(code, name),
            )
        },
        services = listOf(SiconfiCapitalDcaService(SICONFI_DCA_CAPITALS, api, descriptors)),
    )
}

/** The states' lines of the report: a city's has the same codes, names and columns. */
private fun capitalReports(url: String): PortfolioPart {
    val api = Distribution("stn-siconfi-rgf-capitals-api", SICONFI_RGF_CAPITALS.id, "Siconfi API, endpoint rgf, of the capitals", url)
    val all = SICONFI_CAPITALS.flatMap { capital -> RGF_LINES.map { capital to it } }
    val first = RGF_LINES.minOf { it.years.first }
    val descriptors = all.map { (capital, line) ->
        SeriesDescriptor(
            line.series(capital.first), api.id, YearsFrom(line.years.first), AfterPeriodEnds(Duration.ofDays(20), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(first, 1, 1), line.years.last.takeIf { it != Int.MAX_VALUE }?.let { LocalDate.of(it, 1, 1) }),
            RevisionPolicy(RevisionScope.Latest(3), Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(SICONFI_RGF_CAPITALS),
        distributions = listOf(api),
        indicators = RGF_LINES.map {
            Indicator(
                "municipal-${it.slug}", "MUNICIPAL_${it.slug.uppercase().replace('-', '_')}", it.name, STN.id,
                "${it.title}: a municipality's figure at the end of the year, by the rules of that year, as declared in the fiscal management report of its executive branch",
            )
        },
        series = all.map { (capital, line) ->
            val (code, name) = capital
            Series(
                line.series(code), "${line.externalCode}/$code", "Município de $name: ${line.title}, from the year's last fiscal management report",
                "municipal-${line.slug}", SICONFI_RGF_CAPITALS.id, Frequency.YEARLY, Transformation.NONE, if (line.percent) Units.percent else reais, place(code, name),
            )
        },
        services = listOf(SiconfiCapitalRgfService(SICONFI_RGF_CAPITALS, api, descriptors)),
    )
}

/** One capital's accounts of one year per request. The answers we saw had 1,411 to 3,714 rows. */
internal class SiconfiCapitalDcaService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>) :
    SiconfiService(dataset, distribution, series, "stn-siconfi-dca-capitals", CAPITAL_DCA_LINES, CAPITAL_DCA_LINES.minOf { it.years.first }, "accounts", CAPITALS) {
    override fun path(year: Int, state: String) = "/dca?an_exercicio=$year&id_ente=$state"
}

/**
 * The report of one capital's mayor's office for the last four months of one year per request.
 *
 * A municipality of under 50,000 people may report by half-year (Complementary Law 101, article 63). No capital is that small.
 */
internal class SiconfiCapitalRgfService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>) :
    SiconfiService(dataset, distribution, series, "stn-siconfi-rgf-capitals", RGF_LINES, RGF_LINES.minOf { it.years.first }, "fiscal management report", CAPITALS) {
    override fun path(year: Int, state: String) =
        "/rgf?an_exercicio=$year&in_periodicidade=Q&nr_periodo=3&co_tipo_demonstrativo=RGF&co_esfera=M&co_poder=E&id_ente=$state"

    override fun isAsked(item: JsonNode) =
        item.path("periodicidade").asText() == "Q" && item.path("periodo").asText() == "3" && item.path("co_poder").asText() == "E" && item.path("esfera").asText() == "M"

    override fun oddity(item: JsonNode) = "A label we do not know".takeIf { item.path("rotulo").let { !it.isNull && it.asText() != "Padrão" } }
}
