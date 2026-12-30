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

private const val ANP_OPEN_DATA = "https://www.gov.br/anp/pt-br/centrais-de-conteudo/dados-abertos"

/** The licence is the one the footer of the ANP's site states, as for the sales. See `Anp.kt`. */
private val ANP_PRODUCTION = Dataset(
    "anp-production", "ANP_PRODUCAO_ESTADO_LOCALIZACAO", "Produção de petróleo e gás natural por estado e localização", ANP.id,
    "$ANP_OPEN_DATA/producao-de-petroleo-e-gas-natural-por-estado-e-localizacao", "CC BY-ND 3.0",
)
private val ANP_TRADE = Dataset(
    "anp-trade", "ANP_IMPORTACOES_EXPORTACOES", "Importações e exportações de petróleo, gás natural e derivados", ANP.id,
    "$ANP_OPEN_DATA/importacoes-e-exportacoes", "CC BY-ND 3.0",
)

internal val THOUSAND_CUBIC_METRES = MeasurementUnit("thousand-cubic-metres", "Thousands of cubic metres", "mil m³")

private val ANP_PRODUCTION_FIRST: YearMonth = YearMonth.of(1997, 1)
private val ANP_GAS_MEASURES_FIRST: YearMonth = YearMonth.of(2000, 1)
private val ANP_TRADE_FIRST: YearMonth = YearMonth.of(2000, 1)

private val OIL_AND_GAS_STATES = listOf("13", "21", "23", "24", "27", "28", "29", "32", "33", "35", "41")

/** The file of natural gas liquids has no line for Maranhão. */
private val LGN_STATES = OIL_AND_GAS_STATES - "21"

/**
 * One of the CSV files.
 *
 * [keys] are the columns that say which series a line is about, and [series] gives, for each set of their names that we
 * know, the series read from each column of values.
 */
internal class AnpTable(
    val slug: String,
    val path: String,
    val header: List<String>,
    val first: YearMonth,
    val keys: List<String>,
    val series: Map<List<String>, List<Pair<String, Series>>>,
)

private val PRODUCTION_KEYS = listOf("UNIDADE DA FEDERAÇÃO", "PRODUTO", "LOCALIZAÇÃO")

/** What a file counts: the start of its series' IDs, its column of values and how its series are titled. */
private class AnpMeasured(val id: String, val column: String, val title: String)

private fun productionTable(
    slug: String, file: String, name: String, title: String, unit: MeasurementUnit, states: List<String>, located: Boolean,
    measured: AnpMeasured = AnpMeasured("anp-production-$slug", "PRODUÇÃO", "Production of $title"),
): AnpTable {
    val names = STATES.toMap()
    val written = ANP_STATES.entries.associate { it.value to it.key }
    val places = if (located) listOf("TERRA" to "onshore", "MAR" to "offshore") else listOf(null to null)
    val series = states.flatMap { state ->
        places.map { (location, where) ->
            val id = measured.id + (where?.let { "-$it" } ?: "") + "-uf$state"
            val stateName = names.getValue(state)
            val dimensions = listOfNotNull(
                Dimension.geography(GeographyScheme.STATE, state, stateName),
                Dimension("product", "anp-production-product", slug, name),
                location?.let { Dimension("location", "anp-location", where!!, it) },
            )
            listOfNotNull(written.getValue(state), name, location) to listOf(
                measured.column to Series(
                    id, listOfNotNull(measured.column.takeIf { it != "PRODUÇÃO" }, name, state, location).joinToString("/"),
                    "${measured.title}${where?.let { ", $it" } ?: ""}, $stateName", measured.id, ANP_PRODUCTION.id, Frequency.MONTHLY, Transformation.NONE, unit, dimensions,
                ),
            )
        }
    }.toMap()
    val keys = if (located) PRODUCTION_KEYS else PRODUCTION_KEYS.dropLast(1)
    val header = listOf("ANO", "MÊS", "GRANDE REGIÃO") + keys + measured.column
    val table = if (measured.column == "PRODUÇÃO") slug else measured.id.removePrefix("anp-")
    val first = if (measured.column == "PRODUÇÃO") ANP_PRODUCTION_FIRST else ANP_GAS_MEASURES_FIRST
    return AnpTable(table, "ppgn-el/$file", header, first, keys, series)
}

/** [name] is the file's, in the column `PRODUTO`. [flows] are those the file has lines for. */
private class AnpTraded(val name: String, val slug: String, val title: String, val flows: List<AnpFlow> = AnpFlow.entries)

private enum class AnpFlow(val written: String, val slug: String, val money: String) {
    IMPORTS("IMPORTAÇÃO", "imports", "spent on imports"),
    EXPORTS("EXPORTAÇÃO", "exports", "received for exports"),
}

private val OIL = listOf(AnpTraded("PETRÓLEO", "petroleo", "crude oil"))
private val GAS = listOf(AnpTraded("GÁS NATURAL", "gas-natural", "natural gas", listOf(AnpFlow.IMPORTS)))
private val DERIVATIVES = listOf(
    AnpTraded("ASFALTO", "asfalto", "asphalt"),
    AnpTraded("COMBUSTÍVEIS PARA AERONAVES", "combustiveis-para-aeronaves", "fuels for aircraft", listOf(AnpFlow.EXPORTS)),
    AnpTraded("COMBUSTÍVEIS PARA NAVIOS", "combustiveis-para-navios", "fuels for ships", listOf(AnpFlow.EXPORTS)),
    AnpTraded("COQUE", "coque", "coke"),
    AnpTraded("GASOLINA A", "gasolina-a", "gasoline A"),
    AnpTraded("GASOLINA DE AVIAÇÃO", "gasolina-de-aviacao", "aviation gasoline"),
    AnpTraded("GLP", "glp", "liquefied petroleum gas"),
    AnpTraded("LUBRIFICANTE", "lubrificante", "lubricants"),
    AnpTraded("NAFTA", "nafta", "naphtha"),
    AnpTraded("ÓLEO COMBUSTÍVEL", "oleo-combustivel", "fuel oil"),
    AnpTraded("ÓLEO DIESEL", "oleo-diesel", "diesel oil"),
    AnpTraded("OUTROS NÃO ENERGÉTICOS", "outros-nao-energeticos", "other non-energy products"),
    AnpTraded("PARAFINA", "parafina", "paraffin"),
    AnpTraded("QUEROSENE DE AVIAÇÃO", "querosene-de-aviacao", "aviation kerosene"),
    AnpTraded("QUEROSENE ILUMINANTE", "querosene-iluminante", "illuminating kerosene"),
    AnpTraded("SOLVENTE", "solvente", "solvents"),
)

private fun tradeTable(slug: String, path: String, products: List<AnpTraded>, volume: String, money: String, unit: MeasurementUnit): AnpTable {
    val keys = listOf("PRODUTO", "OPERAÇÃO COMERCIAL")
    val series = products.flatMap { product ->
        product.flows.map { flow ->
            val dimensions = BRAZIL + Dimension("product", "anp-trade-product", product.slug, product.name) +
                Dimension("flow", "anp-trade-flow", flow.slug, flow.written)
            fun series(suffix: String, title: String, unit: MeasurementUnit): Series {
                val id = "anp-${flow.slug}-${product.slug}$suffix"
                return Series(
                    id, "${product.name}/${flow.written}$suffix", title, id, ANP_TRADE.id, Frequency.MONTHLY, Transformation.NONE, unit, dimensions,
                )
            }
            listOf(product.name, flow.written) to listOf(
                volume to series("", "Volume of ${flow.slug} of ${product.title}, Brazil", unit),
                money to series("-value", "US dollars (FOB) ${flow.money} of ${product.title}, Brazil", US_DOLLARS),
            )
        }
    }.toMap()
    return AnpTable(slug, "ie/$path", listOf("ANO", "MÊS") + keys + volume + money, ANP_TRADE_FIRST, keys, series)
}

private val PRODUCTION_TABLES = listOf(
    productionTable("petroleo", "producao-petroleo-m3.csv", "PETRÓLEO", "crude oil and condensate", CUBIC_METRES, OIL_AND_GAS_STATES, located = true),
    productionTable("lgn", "producao-lgn-m3.csv", "LGN", "natural gas liquids", CUBIC_METRES, LGN_STATES, located = false),
    productionTable("gas-natural", "producao-gas-natural-1000m3.csv", "GÁS NATURAL", "natural gas", THOUSAND_CUBIC_METRES, OIL_AND_GAS_STATES, located = true),
)

/** The other files of natural gas by state and location: the same layout, from 2000, each with its own column. */
private class AnpGasMeasure(val slug: String, val file: String, val column: String, val title: String, val description: String)

private val GAS_MEASURES = listOf(
    // The address of this one, as the ANP's page links it, has no ".csv".
    AnpGasMeasure("reinjected", "reinjecao-gn-1000m3", "REINJETADO", "Natural gas reinjected", "\"Volume reinjetado em mil m³\""),
    AnpGasMeasure(
        "flared-lost", "queima-e-perda-gn-1000m3.csv", "QUEIMADO", "Natural gas flared and lost",
        "\"Volume queimado e/ou perdido em mil m³\". The column is headed QUEIMADO, and the file and its dictionary are of \"queima e perda\"",
    ),
    AnpGasMeasure(
        "own-use", "consumo-proprio-gn1000m3.csv", "CONSUMO", "Natural gas used by the producers themselves",
        "\"Consumo próprio de gás natural na E&P\": in the production areas and in the gas processing units the ANP's dictionary lists",
    ),
    AnpGasMeasure(
        "available", "gn-disponivel-1000m3.csv", "DISPONÍVEL", "Natural gas available",
        "\"Volume disponível em mil m³\". The ANP's dictionary does not define it, and the file states negative values, among them residues " +
            "like -1,19904E-14. It does not always equal production less reinjection, flaring and losses and own use",
    ),
)

private val GAS_MEASURE_TABLES = GAS_MEASURES.map {
    productionTable(
        "gas-natural", it.file, "GÁS NATURAL", "natural gas", THOUSAND_CUBIC_METRES, OIL_AND_GAS_STATES, located = true,
        measured = AnpMeasured("anp-gas-${it.slug}", it.column, it.title),
    )
}

private val TRADE_TABLES = listOf(
    tradeTable(
        "petroleum-trade", "petroleo/importacoes-exportacoes-petroleo-2000-2025.csv", OIL,
        "IMPORTADO / EXPORTADO", "DISPÊNDIO / RECEITA", CUBIC_METRES,
    ),
    tradeTable(
        "derivatives-trade", "derivados/importacoes-exportacoes-derivados-2000-2025.csv", DERIVATIVES,
        "IMPORTADO / EXPORTADO", "DISPÊNDIO / RECEITA", CUBIC_METRES,
    ),
    tradeTable("gas-imports", "gn/importacao-gas-natural-2000-2025.csv", GAS, "IMPORTADO", "DISPÊNDIO", THOUSAND_CUBIC_METRES),
)

private val PRODUCTION_INDICATORS = listOf(
    Indicator(
        "anp-production-petroleo", "ANP_PRODUCTION_PETROLEO", "Production of crude oil and condensate", ANP.id,
        "Volume of \"petróleo\" (oil and condensate, without natural gas liquids) produced in the month, in cubic metres",
    ),
    Indicator(
        "anp-production-lgn", "ANP_PRODUCTION_LGN", "Production of natural gas liquids", ANP.id,
        "Volume of natural gas liquids (LPG and C5+, without condensate) separated in gas processing units in the month, in cubic metres",
    ),
    Indicator(
        "anp-production-gas-natural", "ANP_PRODUCTION_GAS_NATURAL", "Production of natural gas", ANP.id,
        "Volume of natural gas produced in the month, in thousands of cubic metres. It includes what is reinjected, flared, lost and used " +
            "by the producers themselves",
    ),
)

/**
 * Monthly production of oil, natural gas liquids and natural gas by state, and Brazil's imports and exports of oil, gas
 * and oil products, from the ANP's open data: one CSV file for each, with the whole history.
 *
 * Most of the files are named 2000-2025 although on 2026-12-30 they held months of 2026. If the ANP renames a file,
 * the fetch fails and the address here has to be changed.
 */
internal fun anpProduction(url: String = "$ANP_OPEN_DATA/arquivos"): PortfolioPart {
    // The delays are our estimate. The pages say each month is out by the end of the next one.
    val books = ((PRODUCTION_TABLES + GAS_MEASURE_TABLES).map { ANP_PRODUCTION to it } + TRADE_TABLES.map { ANP_TRADE to it }).map { (dataset, table) ->
        val distribution = Distribution("${dataset.id}-${table.slug}-csv", dataset.id, "One CSV file with the whole history, overwritten each month", "$url/${table.path}")
        val series = table.series.values.flatten().map { it.second }
        val descriptors = series.map {
            SeriesDescriptor(
                it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(25), Duration.ofDays(60), KNOWLEDGE_ZONE),
                HistoricalCoverage(table.first.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
            )
        }
        Triple(distribution, series, AnpTableService(dataset, distribution, descriptors, table))
    }
    val series = books.flatMap { it.second }
    return PortfolioPart(
        sources = listOf(ANP),
        datasets = listOf(ANP_PRODUCTION, ANP_TRADE),
        distributions = books.map { it.first },
        indicators = PRODUCTION_INDICATORS + GAS_MEASURES.map {
            Indicator(
                "anp-gas-${it.slug}", "ANP_GAS_${it.slug.uppercase().replace('-', '_')}", it.title, ANP.id,
                "Column ${it.column} of the ANP's open data, in thousands of cubic metres for the month: ${it.description}",
            )
        } + series.filter { it.datasetId == ANP_TRADE.id }.map {
            Indicator(
                it.id, it.id.uppercase().replace('-', '_'), it.title.removeSuffix(", Brazil"), ANP.id,
                "As the ANP states it in its open data on imports and exports, in ${it.unit.symbol} for the month",
            )
        },
        series = series,
        services = books.map { it.third },
        // The ANP's dictionary does not define the available gas, and the file's figures are not what production less
        // reinjection, flaring and own use gives. Until its meaning is known it is ingested only when asked for by name.
        seriesOnRequest = series.filter { it.id.startsWith("anp-gas-available-") }.mapTo(mutableSetOf()) { it.id },
    )
}

/**
 * One of the CSV files: a line per month and series or pair of series, in no particular order.
 *
 * - UTF-8 with a byte order mark, `;` between columns, CRLF after every line. The header must be the one we know.
 * - Numbers are written as in the file of sales: see [AnpSalesService]. The available gas also has negative values, and
 *   some with an exponent. Zero is a value.
 * - Nothing is summed: there are no totals by state or for Brazil where the file states none.
 * - A month that had not ended when the file was fetched is not read.
 * - A month in which every number of the file is zero is not read either. The file of oil has such lines for the months
 *   that are still to be published.
 * - An empty value says nothing. A month and series stated twice has no value.
 * - A state, product, location or operation that we do not know is a warning, once for each.
 */
internal class AnpTableService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val table: AnpTable,
) : SourceService {
    override val interpreter = Interpreter("anp-${table.slug}", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    private class Row(val line: Int, val column: String, val value: String)

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(artifact.bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            return unusable("anp.layout", artifact, "Not UTF-8")
        }
        val lines = text.removeSuffix("\r\n").split("\r\n")
        if (lines.first().split(";") != table.header) return unusable("anp.layout", artifact, "Not the known columns")
        // The file ends its last line. Without that, the last number may have been cut short.
        if (!text.endsWith("\r\n") || lines.size == 1) return unusable("anp.layout", artifact, "The file is cut short")

        val today = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val keys = table.keys.map(table.header::indexOf)
        val values = table.series.values.first().map { table.header.indexOf(it.first) }
        val problems = mutableListOf<Finding>()
        val unknown = mutableSetOf<List<String>>()
        val published = mutableSetOf<YearMonth>()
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
            if (cells.size != table.header.size) {
                refuse("columns", "Not ${table.header.size} columns")
                continue
            }
            if (month == null || month < table.first) {
                refuse("month", "No readable month from ${table.first} on")
                continue
            }
            if (month.atEndOfMonth() >= today) continue
            if (values.any { cells[it] != "0" && cells[it].isNotEmpty() }) published += month
            val key = keys.map { cells[it] }
            val known = table.series[key]
            if (known == null) {
                if (unknown.add(key)) {
                    problems += problem("anp.series", artifact, "Unknown ${table.keys.joinToString()}: ${key.joinToString().take(200)}", "line=$line")
                        .copy(severity = Severity.WARNING)
                }
                continue
            }
            for ((column, series) in known) {
                rows.getOrPut(series.id to month) { mutableListOf() } += Row(line, column, cells[table.header.indexOf(column)])
            }
        }

        val candidates = mutableListOf<ObservationCandidate>()
        for ((key, stated) in rows) {
            val (series, month) = key
            if (month !in published) continue
            val row = stated.first()
            val locator = "line=${row.line}&column=${row.column}"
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
        val covers = rows.keys.filter { it.second in published }.groupBy({ it.first }, { it.second }).map { (series, months) ->
            StatedCoverage(series, months.min().atDay(1), months.max().atDay(1))
        }
        return Interpretation(candidates.sortedWith(compareBy({ it.seriesId }, { it.period.start })), covers, problems)
    }

    private companion object {
        val YEAR = Regex("""\d{4}""")

        /** As in the file of sales, and the residues of the available gas, such as `5E-05` and `-1,19904E-14`. */
        val NUMBER = Regex("""-?\d+(,\d+)?|-?\d(,\d+)?E-\d{2}""")
    }
}
