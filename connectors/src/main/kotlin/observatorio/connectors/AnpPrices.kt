package observatorio.connectors

import java.net.URI
import java.text.Normalizer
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

/** The licence is the one the footer of the ANP's site states, as for the sales. See `Anp.kt`. */
private val ANP_PRICES = Dataset(
    "anp-fuel-prices", "ANP_LEVANTAMENTO_PRECOS", "Série histórica do levantamento de preços de combustíveis", ANP.id,
    "https://www.gov.br/anp/pt-br/assuntos/precos-e-defesa-da-concorrencia/precos/precos-revenda-e-de-distribuicao-combustiveis/serie-historica-do-levantamento-de-precos",
    "CC BY-ND 3.0",
)

internal val BRL_PER_LITRE = MeasurementUnit("brl-per-litre", "Brazilian reais per litre", "R$/l")
internal val BRL_PER_CYLINDER = MeasurementUnit("brl-per-13kg", "Brazilian reais per 13 kg cylinder", "R$/13 kg")
internal val BRL_PER_CUBIC_METRE = MeasurementUnit("brl-per-cubic-metre", "Brazilian reais per cubic metre", "R$/m³")

/** [name] is the file's, in the column `PRODUTO`, and [written] the ways it writes the unit of that product. */
internal class AnpPriced(val name: String, val slug: String, val title: String, val unit: MeasurementUnit, val written: Set<String>)

private fun perLitre(name: String, slug: String, title: String) = AnpPriced(name, slug, title, BRL_PER_LITRE, setOf("R$/l"))

internal val ANP_PRICED = listOf(
    perLitre("GASOLINA COMUM", "gasolina-comum", "regular gasoline"),
    perLitre("GASOLINA ADITIVADA", "gasolina-aditivada", "gasoline with additives"),
    perLitre("ETANOL HIDRATADO", "etanol-hidratado", "hydrated ethanol"),
    perLitre("OLEO DIESEL", "oleo-diesel", "diesel oil (B S500)"),
    perLitre("OLEO DIESEL S10", "oleo-diesel-s10", "diesel oil S10"),
    AnpPriced("GLP", "glp", "liquefied petroleum gas, 13 kg cylinder", BRL_PER_CYLINDER, setOf("R$/13kg")),
    AnpPriced("GNV", "gnv", "vehicle natural gas", BRL_PER_CUBIC_METRE, setOf("R$/m3", "R$/m³")),
)

/** One of the two workbooks. [states] says whether it has a line for each state or for Brazil. */
internal class AnpPriceTable(val slug: String, val file: String, val sheet: String, val states: Boolean) {
    val header = listOf("MÊS", "PRODUTO") + (if (states) listOf("REGIÃO", "ESTADO") else emptyList()) + listOf(
        "NÚMERO DE POSTOS PESQUISADOS", "UNIDADE DE MEDIDA", "PREÇO MÉDIO REVENDA", "DESVIO PADRÃO REVENDA", "PREÇO MÍNIMO REVENDA",
        "PREÇO MÁXIMO REVENDA", "MARGEM MÉDIA REVENDA", "COEF DE VARIAÇÃO REVENDA", "PREÇO MÉDIO DISTRIBUIÇÃO", "DESVIO PADRÃO DISTRIBUIÇÃO",
        "PREÇO MÍNIMO DISTRIBUIÇÃO", "PREÇO MÁXIMO DISTRIBUIÇÃO", "COEF DE VARIAÇÃO DISTRIBUIÇÃO",
    )
}

internal val ANP_PRICES_BRAZIL = AnpPriceTable("brazil", "mensal-brasil-desde-jan2013.xlsx", "BRASIL - DESDE JANEIRO DE 2013", states = false)
internal val ANP_PRICES_STATES = AnpPriceTable("states", "mensal-estados-desde-jan2013.xlsx", "ESTADOS - DESDE JANEIRO DE 2013", states = true)

/** This file writes the states without their accents, unlike the file of sales. */
private val PRICE_STATES = ANP_STATES.mapKeys { (name, _) -> Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("""\p{Mn}"""), "") }

/** [state] is an IBGE code, or null for Brazil. */
internal fun anpPriceSeriesId(product: AnpPriced, state: String?) = "anp-price-${product.slug}-" + (state?.let { "uf$it" } ?: "br")

private val ANP_PRICES_FIRST: YearMonth = YearMonth.of(2013, 1)

internal fun anpPrices(url: String): PortfolioPart {
    val names = STATES.toMap()
    val books = listOf(ANP_PRICES_BRAZIL, ANP_PRICES_STATES).map { table ->
        val distribution = Distribution("anp-fuel-prices-${table.slug}-xlsx", ANP_PRICES.id, "Monthly averages, ${table.slug}, a workbook overwritten each month", "$url/${table.file}")
        val places: List<String?> = if (table.states) ANP_STATES.values.toList() else listOf(null)
        val series = ANP_PRICED.flatMap { product ->
            places.map { state ->
                val name = state?.let(names::getValue) ?: "Brazil"
                val geography = if (state == null) BRAZIL else listOf(Dimension.geography(GeographyScheme.STATE, state, name))
                Series(
                    anpPriceSeriesId(product, state), "${product.name}/${state ?: "BR"}", "Average retail price of ${product.title}, $name",
                    "anp-price-${product.slug}", ANP_PRICES.id, Frequency.MONTHLY, Transformation.NONE, product.unit,
                    geography + Dimension("fuel", "anp-price-product", product.slug, product.name),
                )
            }
        }
        // The delay is our estimate: the page said it was updated on the 4th of the month after the last one in the file.
        val descriptors = series.map {
            SeriesDescriptor(
                it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(3), Duration.ofDays(20), KNOWLEDGE_ZONE),
                HistoricalCoverage(ANP_PRICES_FIRST.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
            )
        }
        Triple(distribution, series, AnpPriceService(distribution, descriptors, table))
    }
    return PortfolioPart(
        datasets = listOf(ANP_PRICES),
        distributions = books.map { it.first },
        indicators = ANP_PRICED.map {
            Indicator(
                "anp-price-${it.slug}", "ANP_PRICE_${it.slug.uppercase().replace('-', '_')}", "Average retail price of ${it.title}", ANP.id,
                "\"Preço médio revenda\" of \"${it.name}\" in the month, from the ANP's price survey of stations and resellers. The survey's " +
                    "coverage has changed over time, and state and national averages are weighted by the distributors' sales",
            )
        },
        series = books.flatMap { it.second },
        services = books.map { it.third },
    )
}

/**
 * One of the ANP's workbooks of monthly fuel prices: a line per month, product and place, under some lines of notes.
 *
 * - The header is the first row whose column A is `MÊS`, and it must be the one we know.
 * - Only the average retail price is read, exactly as stored. Nothing is computed: Brazil's prices are read from the
 *   national workbook.
 * - A month with no line has no value. There was no survey in September 2020.
 * - A month, product and place stated twice has no value, as for GNV in some states in August 2014.
 * - A product or state that we do not know is a warning, once for each name.
 */
internal class AnpPriceService(private val distribution: Distribution, series: List<SeriesDescriptor>, private val table: AnpPriceTable) : SourceService {
    override val interpreter = Interpreter("anp-fuel-prices-${table.slug}", "1")
    override val datasets = listOf(DatasetDescriptor(ANP_PRICES, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun refused(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("anp-price.layout", artifact, message)))
        val book = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return refused("Not a readable workbook: ${e.message}")
        }
        val sheet = book.sheet(table.sheet) ?: return refused("No sheet '${table.sheet}'")
        fun Row.text(column: Int) = (this[column] as? Cell.Text)?.value?.trim()
        val header = sheet.rows.firstOrNull { it.text(1) == table.header.first() } ?: return refused("No header row")
        if (header.cells.map { it.column } != (1..table.header.size).toList() || table.header.indices.any { header.text(it + 1) != table.header[it] }) {
            return refused("Row ${header.index} is not the known columns")
        }
        fun column(label: String) = table.header.indexOf(label) + 1
        val price = column("PREÇO MÉDIO REVENDA")

        val problems = mutableListOf<Finding>()
        val unknown = mutableSetOf<String>()
        val products = ANP_PRICED.associateBy { it.name }
        val rows = linkedMapOf<Pair<String, YearMonth>, MutableList<Pair<AnpPriced, Row>>>()
        for (row in sheet.rows.filter { it.index > header.index && it.cells.isNotEmpty() }) {
            fun at(column: Int) = "${table.sheet}!${Position(row.index, column)}"
            val month = (row[1] as? Cell.Number)?.takeIf { it.isDate }?.let { book.date(it.value) }
                ?.takeIf { it.dayOfMonth == 1 }?.let(YearMonth::from)?.takeIf { it >= ANP_PRICES_FIRST }
            if (month == null) {
                problems += problem("anp-price.month", artifact, "Row ${row.index} names no month from $ANP_PRICES_FIRST on", at(1))
                continue
            }
            val name = row.text(2).orEmpty()
            val product = products[name]
            val state = if (table.states) row.text(column("ESTADO")).orEmpty() else null
            val code = state?.let { PRICE_STATES[it] }
            if (product == null || (state != null && code == null)) {
                val what = if (product == null) "product '$name'" else "state '$state'"
                if (unknown.add(what)) {
                    val rule = if (product == null) "anp-price.product" else "anp-price.state"
                    problems += problem(rule, artifact, "Unknown $what", at(if (product == null) 2 else column("ESTADO"))).copy(severity = Severity.WARNING)
                }
                continue
            }
            rows.getOrPut(anpPriceSeriesId(product, code) to month) { mutableListOf() } += product to row
        }

        val candidates = mutableListOf<ObservationCandidate>()
        for ((key, stated) in rows) {
            val (series, month) = key
            val (product, row) = stated.first()
            val locator = "${table.sheet}!${Position(row.index, price)}"
            fun refuse(rule: String, message: String) {
                problems += problem("anp-price.$rule", artifact, message, locator, series, month.atDay(1))
            }
            if (stated.size > 1) {
                refuse("duplicate", "$month is stated on rows ${stated.joinToString { "${it.second.index}" }}")
                continue
            }
            val unit = row.text(column("UNIDADE DE MEDIDA"))
            if (unit !in product.written) {
                refuse("unit", "'$unit' is not the unit of ${product.name}")
                continue
            }
            val cell = row[price] ?: continue
            if (cell !is Cell.Number || cell.isDate || cell.value.signum() <= 0) {
                refuse("value", "Not a price: $cell")
                continue
            }
            candidates += ObservationCandidate(
                series, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED,
                listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
            )
        }
        val covers = rows.keys.groupBy({ it.first }, { it.second }).map { (series, months) ->
            val from: LocalDate = months.min().atDay(1)
            StatedCoverage(series, from, months.max().atDay(1))
        }
        return Interpretation(candidates.sortedWith(compareBy({ it.seriesId }, { it.period.start })), covers, problems)
    }
}
