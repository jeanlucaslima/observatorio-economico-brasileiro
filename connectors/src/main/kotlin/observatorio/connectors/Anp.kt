package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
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
import observatorio.knowledge.GeographyScheme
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

internal val ANP = Source("anp", "ANP", "Agência Nacional do Petróleo, Gás Natural e Biocombustíveis", "https://www.gov.br/anp")

private const val ANP_PAGE = "https://www.gov.br/anp/pt-br/centrais-de-conteudo/dados-abertos/vendas-de-derivados-de-petroleo-e-biocombustiveis"

/**
 * The footer of that page states Creative Commons Atribuição-SemDerivações 3.0 for all content of the site, and the
 * data dictionary states no licence. NoDerivatives needs a human decision before transformed data is republished.
 */
private val ANP_SALES = Dataset("anp-fuel-sales", "ANP_VENDAS_DERIVADOS", "Vendas de derivados de petróleo e etanol", ANP.id, ANP_PAGE, "CC BY-ND 3.0")

internal val CUBIC_METRES = MeasurementUnit("cubic-metres", "Cubic metres", "m³")

/** [name] is the file's, in the column `PRODUTO`. */
internal class AnpProduct(val name: String, val slug: String, val title: String)

internal val ANP_PRODUCTS = listOf(
    AnpProduct("GASOLINA C", "gasolina-c", "gasoline C"),
    AnpProduct("ETANOL HIDRATADO", "etanol-hidratado", "hydrated ethanol"),
    AnpProduct("ÓLEO DIESEL", "oleo-diesel", "diesel oil"),
    AnpProduct("GLP", "glp", "liquefied petroleum gas"),
    AnpProduct("QUEROSENE DE AVIAÇÃO", "querosene-de-aviacao", "aviation kerosene"),
    AnpProduct("ÓLEO COMBUSTÍVEL", "oleo-combustivel", "fuel oil"),
    AnpProduct("GASOLINA DE AVIAÇÃO", "gasolina-de-aviacao", "aviation gasoline"),
    AnpProduct("QUEROSENE ILUMINANTE", "querosene-iluminante", "illuminating kerosene"),
)

/** The states as the file writes them, with their IBGE codes. */
internal val ANP_STATES = mapOf(
    "RONDÔNIA" to "11", "ACRE" to "12", "AMAZONAS" to "13", "RORAIMA" to "14", "PARÁ" to "15", "AMAPÁ" to "16", "TOCANTINS" to "17",
    "MARANHÃO" to "21", "PIAUÍ" to "22", "CEARÁ" to "23", "RIO GRANDE DO NORTE" to "24", "PARAÍBA" to "25", "PERNAMBUCO" to "26",
    "ALAGOAS" to "27", "SERGIPE" to "28", "BAHIA" to "29", "MINAS GERAIS" to "31", "ESPÍRITO SANTO" to "32", "RIO DE JANEIRO" to "33",
    "SÃO PAULO" to "35", "PARANÁ" to "41", "SANTA CATARINA" to "42", "RIO GRANDE DO SUL" to "43", "MATO GROSSO DO SUL" to "50",
    "MATO GROSSO" to "51", "GOIÁS" to "52", "DISTRITO FEDERAL" to "53",
)

internal val ANP_MONTHS = mapOf(
    "JAN" to 1, "FEV" to 2, "MAR" to 3, "ABR" to 4, "MAI" to 5, "JUN" to 6,
    "JUL" to 7, "AGO" to 8, "SET" to 9, "OUT" to 10, "NOV" to 11, "DEZ" to 12,
)

private val ANP_HEADER = listOf("ANO", "MÊS", "GRANDE REGIÃO", "UNIDADE DA FEDERAÇÃO", "PRODUTO", "VENDAS")

private val ANP_FIRST: YearMonth = YearMonth.of(1990, 1)

internal fun anpSeriesId(product: AnpProduct, state: String) = "anp-sales-${product.slug}-uf$state"

/**
 * Monthly sales of fuels by distributors, by state, from the ANP's open data.
 *
 * The file's name says 1990-2025, but on 2026-12-30 it held January 1990 to November 2026, and the page that links to
 * it says 1990-2026. An address with 2026 did not exist. If the ANP renames the file, the fetch fails and the address
 * here has to be changed. If it instead publishes a new file and leaves this one, the series stop without an error.
 */
internal fun anp(
    url: String = "https://www.gov.br/anp/pt-br/centrais-de-conteudo/dados-abertos/arquivos/vdpb/vendas-derivados-petroleo-e-etanol/vendas-combustiveis-m3-1990-2025.csv",
    priceUrl: String = "https://www.gov.br/anp/pt-br/assuntos/precos-e-defesa-da-concorrencia/precos/precos-revenda-e-de-distribuicao-combustiveis/shlp/mensal",
): PortfolioPart {
    val distribution = Distribution("anp-fuel-sales-csv", ANP_SALES.id, "One CSV file with the whole history, overwritten each month", url)
    val names = STATES.toMap()
    val series = ANP_PRODUCTS.flatMap { product ->
        ANP_STATES.values.map { state ->
            val name = names.getValue(state)
            Series(
                anpSeriesId(product, state), "${product.name}/$state", "Sales of ${product.title} by distributors, $name",
                "anp-sales-${product.slug}", ANP_SALES.id, Frequency.MONTHLY, Transformation.NONE, CUBIC_METRES,
                listOf(Dimension.geography(GeographyScheme.STATE, state, name), Dimension("fuel", "anp-product", product.slug, product.name)),
            )
        }
    }
    // The delay is our estimate. The page says each month is out by the end of the next one.
    val descriptors = series.map {
        SeriesDescriptor(
            it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(30), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(ANP_FIRST.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    val prices = anpPrices(priceUrl)
    return PortfolioPart(
        sources = listOf(ANP),
        datasets = listOf(ANP_SALES) + prices.datasets,
        distributions = listOf(distribution) + prices.distributions,
        indicators = prices.indicators + ANP_PRODUCTS.map {
            Indicator(
                "anp-sales-${it.slug}", "ANP_SALES_${it.slug.uppercase().replace('-', '_')}", "Sales of ${it.title}", ANP.id,
                "Volume of ${it.title} (\"${it.name}\") sold by distributors in the month, in cubic metres. Until 2006 it includes " +
                    "the distributors' own consumption",
            )
        },
        series = series + prices.series,
        services = listOf(AnpSalesService(distribution, descriptors)) + prices.services,
    )
}

/**
 * The ANP's sales file: one line per month, state and product, in no particular order.
 *
 * - UTF-8 with a byte order mark, `;` between columns, CRLF after every line. The header must be the one we know.
 * - Numbers have a decimal comma and no thousands separator. A few tiny ones are written as `1,5534E-05`, and a few are
 *   negative: both are read as stated. Anything else is refused.
 * - Nothing is summed: there are no national or regional totals, because the file states none.
 * - An empty value says nothing. A month, state and product stated twice has no value.
 * - A product or state that we do not know is a warning, once for each name.
 * - The column of the region is not read.
 */
internal class AnpSalesService(private val distribution: Distribution, series: List<SeriesDescriptor>) : SourceService {
    override val interpreter = Interpreter("anp-fuel-sales", "1")
    override val datasets = listOf(DatasetDescriptor(ANP_SALES, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    private class Row(val line: Int, val value: String)

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(artifact.bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            return unusable("anp.layout", artifact, "Not UTF-8")
        }
        val lines = text.removeSuffix("\r\n").split("\r\n")
        if (lines.first().split(";") != ANP_HEADER) return unusable("anp.layout", artifact, "Not the known columns")
        // The file ends its last line. Without that, the last number may have been cut short.
        if (!text.endsWith("\r\n") || lines.size == 1) return unusable("anp.layout", artifact, "The file is cut short")

        val problems = mutableListOf<Finding>()
        val unknown = mutableSetOf<String>()
        val products = ANP_PRODUCTS.associateBy { it.name }
        val rows = linkedMapOf<Pair<String, YearMonth>, MutableList<Row>>()
        for (index in 1 until lines.size) {
            val line = index + 1
            val content = lines[index]
            val cells = content.split(";")
            val year = cells[0].takeIf { YEAR.matches(it) }?.toInt()
            val number = cells.getOrNull(1)?.let(ANP_MONTHS::get)
            val month = if (year != null && number != null) YearMonth.of(year, number) else null
            fun refuse(rule: String, message: String) {
                problems += problem("anp.$rule", artifact, "$message: ${content.take(200)}", "line=$line", period = month?.atDay(1))
            }
            if (cells.size != ANP_HEADER.size) {
                refuse("columns", "Not ${ANP_HEADER.size} columns")
                continue
            }
            if (month == null || month < ANP_FIRST) {
                refuse("month", "No readable month from $ANP_FIRST on")
                continue
            }
            val (state, name) = cells[3] to cells[4]
            val code = ANP_STATES[state]
            val product = products[name]
            if (code == null || product == null) {
                val column = if (product == null) "PRODUTO" else "UNIDADE DA FEDERAÇÃO"
                val what = if (product == null) "product '$name'" else "state '$state'"
                if (unknown.add(what)) {
                    problems += problem("anp.${if (product == null) "product" else "state"}", artifact, "Unknown $what", "line=$line&column=$column")
                        .copy(severity = Severity.WARNING)
                }
                continue
            }
            rows.getOrPut(anpSeriesId(product, code) to month) { mutableListOf() } += Row(line, cells[5])
        }

        val candidates = mutableListOf<ObservationCandidate>()
        for ((key, stated) in rows) {
            val (series, month) = key
            val row = stated.first()
            val locator = "line=${row.line}&column=VENDAS"
            fun refuse(rule: String, message: String) {
                problems += problem("anp.$rule", artifact, message, locator, series, month.atDay(1))
            }
            if (stated.size > 1) {
                refuse("duplicate", "$month is stated on lines ${stated.joinToString { "${it.line}" }}")
                continue
            }
            if (row.value.isEmpty()) continue
            val value = if (NUMBER.matches(row.value)) BigDecimal(row.value.replace(',', '.')) else null
            if (value == null) {
                refuse("value", "No readable value: ${row.value.take(200)}")
                continue
            }
            candidates += ObservationCandidate(
                series, ReferencePeriod.month(month), value, ValueKind.OBSERVED,
                listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
            )
        }
        val covers = rows.keys.groupBy({ it.first }, { it.second }).map { (series, months) ->
            val from: LocalDate = months.min().atDay(1)
            StatedCoverage(series, from, months.max().atDay(1))
        }
        return Interpretation(candidates.sortedWith(compareBy({ it.seriesId }, { it.period.start })), covers, problems)
    }

    private companion object {
        val YEAR = Regex("""\d{4}""")

        /** A decimal comma, and for the tiny values a negative exponent of two digits. No thousands separator. */
        val NUMBER = Regex("""-?\d+(,\d+)?|\d,\d+E-\d{2}""")
    }
}
