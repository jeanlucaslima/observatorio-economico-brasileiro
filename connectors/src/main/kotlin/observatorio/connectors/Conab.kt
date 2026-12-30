package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import observatorio.knowledge.ArtifactPointer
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
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ReleaseStage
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

private val CONAB = Source("conab", "CONAB", "Companhia Nacional de Abastecimento", "https://www.gov.br/conab")

private const val PAGES = "https://www.gov.br/conab/pt-br/atuacao/informacoes-agropecuarias/safras/series-historicas/graos"

/** The licence is the one the footer of the pages states for the site's content. */
private val CONAB_GRAINS = Dataset(
    "conab-grain-series", "CONAB_GRAOS_SERIES_HISTORICAS", "Séries históricas das safras de grãos", CONAB.id, PAGES, "CC BY-ND 3.0",
)

private val CONAB_FILES = Distribution("conab-grain-series-files", CONAB_GRAINS.id, "One workbook per crop, overwritten with each survey", PAGES)

internal val THOUSAND_HECTARES = MeasurementUnit("thousand-hectares", "Thousands of hectares", "mil ha")
internal val KILOGRAMS_PER_HECTARE = MeasurementUnit("kg-per-hectare", "Kilograms per hectare", "kg/ha")
internal val THOUSAND_TONNES = MeasurementUnit("thousand-tonnes", "Thousands of tonnes", "mil t")

/** One of the three sheets of a workbook. [unit] is as its fifth row states it. */
internal enum class ConabMeasure(val slug: String, val title: String, val unit: MeasurementUnit, val stated: String, val heading: String) {
    AREA("area", "planted area", THOUSAND_HECTARES, "Em mil hectares", "Série Histórica de Área Plantada"),
    YIELD("yield", "yield", KILOGRAMS_PER_HECTARE, "Em kg/ha", "Série Histórica de Produtividade"),
    PRODUCTION("production", "production", THOUSAND_TONNES, "Em mil toneladas", "Série Histórica de Produção"),
}

/**
 * One workbook. [name] is its first title. [sheets] are the names of the sheets of area, yield and production.
 * A [winter] crop's columns are calendar years, the others' are crop years.
 */
internal class ConabFile(
    val slug: String,
    val path: String,
    val name: String,
    val title: String,
    val meaning: String,
    val winter: Boolean = false,
    val sheets: List<String> = listOf("Área", "Produtividade", "Produção"),
    val byState: Boolean = false,
)

private fun file(slug: String, path: String, name: String, title: String, meaning: String) = ConabFile(slug, path, name, title, meaning)

internal val CONAB_FILES_READ = listOf(
    ConabFile(
        "graos", "graos-por-unidades-da-federacao/brasilufseriehist.xls", "BRASIL", "Grains, all crops",
        "All the grains CONAB surveys: cotton seed (caroço, not lint), peanuts, rice, oats, canola, rye, barley, beans, sesame, " +
            "sunflower, castor beans, maize, soybeans, sorghum, wheat and triticale. The winter crops of a calendar year are counted " +
            "in the crop year that ends in it, and the crop year ahead repeats the latest winter figures until those crops are surveyed",
        byState = true,
    ),
    file("soja", "soja/sojaseriehist.xls", "SOJA - BRASIL", "Soybeans", "Soybeans"),
    file("milho", "milho/milhototalseriehist.xls", "MILHO TOTAL (1ª, 2ª E 3ª SAFRA) - BRASIL", "Maize, all harvests", "Maize, the three harvests of the crop year together"),
    file("milho-1a", "milho/milho1aseriehist.xls", "MILHO 1ª SAFRA - BRASIL", "Maize, first harvest", "Maize of the first harvest (1ª safra) of the crop year. In 2018/19 CONAB moved harvests between these files: maize of Sergipe, Alagoas and Bahia went from the second harvest to the third, and Paraíba's from the first to the second, so each harvest breaks there and only the total of the three does not"),
    file("milho-2a", "milho/milho2aseriehist.xls", "MILHO 2ª SAFRA - BRASIL", "Maize, second harvest", "Maize of the second harvest (2ª safra) of the crop year. In 2018/19 CONAB moved harvests between these files: maize of Sergipe, Alagoas and Bahia went from the second harvest to the third, and Paraíba's from the first to the second, so each harvest breaks there and only the total of the three does not"),
    file("milho-3a", "milho/milho3aseriehist.xls", "MILHO 3ª SAFRA - BRASIL", "Maize, third harvest", "Maize of the third harvest (3ª safra) of the crop year. In 2018/19 CONAB moved harvests between these files: maize of Sergipe, Alagoas and Bahia went from the second harvest to the third, and Paraíba's from the first to the second, so each harvest breaks there and only the total of the three does not. Before 2018/19 the file is filled with zeros, which are given no value: the harvest was not counted apart"),
    file("arroz", "arroz/arroztotalseriehist.xls", "ARROZ - BRASIL", "Rice", "Rice, irrigated and upland together"),
    file("feijao", "feijao/feijaototalseriehist.xls", "FEIJÃO TOTAL (1ª, 2ª e 3ª SAFRA) - BRASIL", "Beans, all harvests", "Beans, the three harvests of the crop year together"),
    ConabFile("trigo", "trigo/trigoseriehist.xls", "TRIGO - BRASIL", "Wheat", "Wheat, a winter crop that CONAB states by calendar year", winter = true),
    ConabFile(
        "algodao-pluma", "algodao/algodaoseriehist.xls", "ALGODÃO - BRASIL", "Cotton lint",
        "Cotton: the area planted to cotton, and the lint (pluma) taken from it, not the seed cotton nor the seed",
        sheets = listOf("Área", "Produtividade Pluma", "Produção de Pluma"),
    ),
)

/** A row of a sheet. */
internal class ConabPlace(val label: String, val suffix: String, val title: String, val dimensions: List<Dimension>, val state: Boolean = false)

private val STATE_LABELS = listOf(
    "RO" to "11", "AC" to "12", "AM" to "13", "RR" to "14", "PA" to "15", "AP" to "16", "TO" to "17", "MA" to "21", "PI" to "22",
    "CE" to "23", "RN" to "24", "PB" to "25", "PE" to "26", "AL" to "27", "SE" to "28", "BA" to "29", "MG" to "31", "ES" to "32",
    "RJ" to "33", "SP" to "35", "PR" to "41", "SC" to "42", "RS" to "43", "MS" to "50", "MT" to "51", "GO" to "52", "DF" to "53",
)

private fun conabRegion(code: String, label: String, name: String, slug: String) =
    ConabPlace(label, "-region-$slug", "$name region", listOf(Dimension("region", "ibge-region", code, name)))

internal val CONAB_PLACES: List<ConabPlace> = STATES.toMap().let { names ->
    listOf(
        ConabPlace("BRASIL", "", "Brazil", BRAZIL),
        conabRegion("1", "NORTE", "Norte", "north"),
        conabRegion("2", "NORDESTE", "Nordeste", "northeast"),
        conabRegion("3", "SUDESTE", "Sudeste", "southeast"),
        conabRegion("4", "SUL", "Sul", "south"),
        conabRegion("5", "CENTRO-OESTE", "Centro-Oeste", "center-west"),
    ) + STATE_LABELS.map { (label, code) ->
        val name = names.getValue(code)
        ConabPlace(label, "-uf$code", name, listOf(Dimension.geography(GeographyScheme.STATE, code, name)), state = true)
    }
}

/** Two groupings of CONAB's own, which are not read. */
private val OTHER_ROWS = setOf("NORTE/NORDESTE", "CENTRO-SUL")

internal fun conabSeriesId(file: ConabFile, measure: ConabMeasure, place: ConabPlace) = "conab-${file.slug}-${measure.slug}${place.suffix}"

private fun conabIndicator(file: ConabFile, measure: ConabMeasure) = "conab-${file.slug}-${measure.slug}"

private const val PERIOD_RULE =
    "The year of a value is the harvest year: the second year of the crop year (safra), so 1976/77 is 1977, as CONAB counts the winter " +
        "crops of 2026 in the crop year 2025/26. Much of the crop may have been planted the year before."

/** The National Supply Company's historical series of the grain harvests. */
internal fun conab(url: String = PAGES): PortfolioPart {
    val series = CONAB_FILES_READ.associateWith { file ->
        ConabMeasure.entries.flatMap { measure ->
            CONAB_PLACES.map { place ->
                Series(
                    conabSeriesId(file, measure, place), "${file.path.substringAfterLast('/')}/${measure.slug}/${place.label}",
                    "${file.title}, ${measure.title}, ${place.title}", conabIndicator(file, measure), CONAB_GRAINS.id,
                    Frequency.YEARLY, Transformation.NONE, measure.unit, place.dimensions,
                )
            }
        }
    }
    // CONAB revises the figures with each monthly survey, and states the year ahead before it begins. The delay is our assumption.
    val descriptors = series.values.flatten().map {
        SeriesDescriptor(
            it.id, CONAB_FILES.id, EveryMonths.YEARLY, AfterPeriodEnds(Duration.ZERO, Duration.ofDays(45), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(1977, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(CONAB),
        datasets = listOf(CONAB_GRAINS),
        distributions = listOf(CONAB_FILES),
        indicators = CONAB_FILES_READ.flatMap { file ->
            ConabMeasure.entries.map { measure ->
                val id = conabIndicator(file, measure)
                Indicator(
                    id, id.uppercase().replace('-', '_'), "${file.title}, ${measure.title}", CONAB.id,
                    "${file.meaning}. ${measure.title.replaceFirstChar(Char::uppercase)}, ${measure.stated.removePrefix("Em ")}. $PERIOD_RULE",
                )
            }
        },
        series = series.values.flatten(),
        services = listOf(ConabService(CONAB_GRAINS, CONAB_FILES, descriptors, url)),
    )
}

/**
 * CONAB's workbooks of historical series: one per crop, named `.xls` but in the XLSX format, overwritten with each monthly survey.
 *
 * - Each has a sheet for area, yield and production (cotton has more, of which three are read), with a title in rows 2 to 5,
 *   a header in row 6, and then a row per state, per region, two groupings of CONAB's own and Brazil.
 * - A column is a crop year (`1976/77`) or, for wheat, a calendar year. It becomes the calendar year of the harvest.
 *   One header of the cotton workbook says `2015` for `2015/16`: a bare first year is accepted where that crop year belongs.
 * - A column marked `Previsão` is a forecast, one marked `Estimativa` an estimate, both provisional. An unmarked year
 *   that has not ended when the file is retrieved is an estimate too.
 * - A year of the wheat workbook in which every cell of every sheet is zero is left out: its first column, 1976,
 *   comes before the series and is filled so. A yield of zero beside an area of zero has no value: nothing was planted.
 *   All other zeros are read as written.
 * - A workbook that differs from this anywhere gives nothing, and says so.
 */
internal class ConabService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val url: String,
) : SourceService {
    override val interpreter = Interpreter("conab-grain-series", "3")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    private fun ids(file: ConabFile) = ConabMeasure.entries.flatMap { measure -> CONAB_PLACES.map { conabSeriesId(file, measure, it) } }

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val wanted = need.seriesIds.toSet()
        return CONAB_FILES_READ.mapNotNull { file ->
            val ids = ids(file)
            if (ids.none { it in wanted }) return@mapNotNull null
            RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, URI("$url/${file.path}"))))
        }
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun unusable(rule: String, message: String, locator: String? = null) =
            Interpretation(emptyList(), emptyList(), listOf(problem(rule, artifact, message, locator)))
        val file = CONAB_FILES_READ.singleOrNull { artifact.retrieval.requestUrl.endsWith("/${it.path}") }
            ?: return unusable("conab.address", "Not the address of a workbook we read: ${artifact.retrieval.requestUrl}")
        val sheets = try {
            val book = Xlsx.read(artifact.bytes)
            ConabMeasure.entries.zip(file.sheets).associate { (measure, name) ->
                measure to read(book.sheet(name) ?: throw Refused("No sheet '$name'"), file, measure)
            }
        } catch (e: UnreadableWorkbook) {
            return unusable("conab.layout", "Not a readable workbook: ${e.message}")
        } catch (e: Refused) {
            return unusable("conab.layout", e.message!!, e.locator)
        }
        val columns = sheets.getValue(ConabMeasure.AREA).columns
        if (sheets.values.any { it.columns != columns }) return unusable("conab.layout", "The sheets do not have the same years")

        val empty = if (!file.winter) emptySet() else columns.map { it.year }.filterTo(mutableSetOf()) { year ->
            sheets.values.all { table -> table.values.values.all { row -> row[year]?.value?.signum().let { it == null || it == 0 } } }
        }
        val retrieved = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for ((measure, table) in sheets) {
            for ((place, row) in table.values) {
                val id = conabSeriesId(file, measure, place)
                val years = columns.filter { it.year !in empty }
                for (column in years) {
                    val cell = row[column.year] ?: continue
                    val ended = LocalDate.of(column.year, 12, 31) < retrieved
                    // A yield of zero where the file states no area is no measurement: nothing was planted to yield.
                    val unplanted = measure == ConabMeasure.YIELD && cell.value.signum() == 0 &&
                        sheets.getValue(ConabMeasure.AREA).values[place]?.get(column.year)?.value?.signum().let { it == null || it == 0 }
                    // The third harvest of maize was not counted apart before 2018/19: its zeros until then say nothing.
                    val uncounted = file.slug == "milho-3a" && column.year < THIRD_HARVEST_FROM && cell.value.signum() == 0
                    val unstated = unplanted || uncounted
                    // CONAB goes on revising a crop year after the calendar year ends. While the next column is still a
                    // forecast, the last unmarked one is its estimate, not a settled figure.
                    val settled = ended && years.getOrNull(years.indexOf(column) + 1)?.mark != ValueKind.FORECAST
                    val kind = if (unstated) ValueKind.MISSING else column.mark ?: if (settled) ValueKind.OBSERVED else ValueKind.ESTIMATED
                    candidates += ObservationCandidate(
                        id, period(column.year), cell.value.takeUnless { unstated }, kind,
                        listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, cell.locator)),
                        if (kind == ValueKind.OBSERVED || kind == ValueKind.MISSING) ReleaseStage.UNSPECIFIED else ReleaseStage.PROVISIONAL,
                    )
                }
                if (years.isNotEmpty()) covers += StatedCoverage(id, LocalDate.of(years.first().year, 1, 1), LocalDate.of(years.last().year, 1, 1))
            }
        }
        return Interpretation(candidates, covers, checks(artifact, file, sheets, columns.map { it.year }.filter { it !in empty }))
    }

    private fun period(year: Int) = ReferencePeriod(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))

    /** [year] is the harvest year. [mark] is what the header says the column is, if it says. */
    private data class Column(val index: Int, val year: Int, val mark: ValueKind?)

    private class Value(val value: BigDecimal, val locator: String)

    private class Table(val columns: List<Column>, val values: Map<ConabPlace, Map<Int, Value>>)

    private class Refused(message: String, val locator: String? = null) : Exception(message)

    private fun read(sheet: Sheet, file: ConabFile, measure: ConabMeasure): Table {
        fun refuse(message: String, ref: String? = null): Nothing =
            throw Refused("Sheet '${sheet.name}': $message", ref?.let { "${sheet.name}!$it" })
        fun text(cell: Cell?) = (cell as? Cell.Text)?.value?.trim().orEmpty()

        val name = text(sheet[2, 1])
        val heading = text(sheet[3, 1])
        val unit = text(sheet[5, 1])
        // Cotton's sheets of lint name the lint.
        val names = listOf(file.name) + if (file.slug == "algodao-pluma" && measure != ConabMeasure.AREA) listOf("ALGODÃO EM PLUMA - BRASIL") else emptyList()
        if (name !in names) refuse("not '${file.name}': '$name'", "A2")
        if (!heading.startsWith(measure.heading)) refuse("not '${measure.heading}': '$heading'", "A3")
        if (unit != measure.stated) refuse("not '${measure.stated}': '$unit'", "A5")
        if (text(sheet[HEADER, 1]) !in LABEL_HEADINGS) refuse("no header in row $HEADER", "A$HEADER")

        val first = if (file.winter) FIRST_WINTER_YEAR else FIRST_WINTER_YEAR + 1
        val columns = sheet.row(HEADER)!!.cells.filter { it.column > 1 && text(it).isNotEmpty() }.mapIndexed { i, cell ->
            val year = first + i
            val match = COLUMN.matchEntire(text(cell)) ?: refuse("not a year: '${text(cell)}'", cell.ref)
            val (start, end, mark) = match.destructured
            val expected = if (file.winter) year else year - 1
            val follows = start.toInt() == expected && if (file.winter) end.isEmpty() else end.isEmpty() || end.toInt() == year % 100
            if (cell.column != i + 2 || !follows) refuse("the years do not follow one another at '${text(cell)}'", cell.ref)
            Column(cell.column, year, MARKS[mark])
        }
        if (columns.isEmpty()) refuse("no years")

        val found = linkedMapOf<ConabPlace, Map<Int, Value>>()
        val others = mutableSetOf<String>()
        for (row in sheet.rows.filter { it.index > HEADER }) {
            val label = text(row[1])
            if (NOTES.any { label.startsWith(it) }) continue
            val cells = row.cells.filter { it.column > 1 && !(it is Cell.Text && it.value.isBlank()) }
            if (label.isEmpty() && cells.isEmpty()) continue
            if (label in OTHER_ROWS) {
                if (!others.add(label)) refuse("'$label' appears twice", "A${row.index}")
                continue
            }
            val place = CONAB_PLACES.singleOrNull { it.label == label } ?: refuse("row ${row.index} is not a line we know: '$label'", "A${row.index}")
            if (place in found) refuse("'$label' appears twice", "A${row.index}")
            found[place] = cells.associate { cell ->
                val column = columns.getOrNull(cell.column - 2) ?: refuse("a value outside the years of row $HEADER", cell.ref)
                if (cell !is Cell.Number) refuse("not a number: ${text(cell)}", cell.ref)
                column.year to Value(cell.value, "${sheet.name}!${cell.ref}")
            }
        }
        val lacking = CONAB_PLACES.filter { it !in found }
        if (lacking.isNotEmpty()) refuse("lacks ${lacking.joinToString { it.label }}")
        return Table(columns, found)
    }

    /**
     * Two things that should hold and, in some years of CONAB's files, do not: area times yield is the production, and
     * the states add up to Brazil. The values are kept as written, with a warning.
     */
    private fun checks(artifact: Artifact, file: ConabFile, sheets: Map<ConabMeasure, Table>, years: List<Int>): List<Finding> {
        val findings = mutableListOf<Finding>()
        fun warn(rule: String, message: String, series: String, year: Int, locator: String) {
            findings += Finding(
                rule, QualityDimension.CONSISTENCY, Severity.WARNING, artifact.retrieval.datasetId, message, series,
                LocalDate.of(year, 1, 1), listOf(ArtifactPointer(artifact.retrieval.id, locator)),
            )
        }
        val (area, yields, production) = ConabMeasure.entries.map { sheets.getValue(it).values }
        for (place in CONAB_PLACES) {
            for (year in years) {
                val stated = production.getValue(place)[year] ?: continue
                val hectares = area.getValue(place)[year] ?: continue
                val kilograms = yields.getValue(place)[year] ?: continue
                val product = hectares.value.multiply(kilograms.value).movePointLeft(3)
                val tolerance = (stated.value.abs() * RELATIVE_TOLERANCE).max(BigDecimal.ONE)
                if ((product - stated.value).abs() <= tolerance) continue
                // Any of the three cells may be the wrong one, so each series carries the warning at its own cell.
                for ((measure, cell) in listOf(ConabMeasure.PRODUCTION to stated, ConabMeasure.AREA to hectares, ConabMeasure.YIELD to kilograms)) {
                    warn(
                        "conab.identity",
                        "Area (${hectares.value}) times yield (${kilograms.value}) is ${product.stripTrailingZeros().toPlainString()} thousand tonnes, " +
                            "but the production says ${stated.value}",
                        conabSeriesId(file, measure, place), year, cell.locator,
                    )
                }
            }
        }
        val brazil = CONAB_PLACES.first()
        for (measure in listOf(ConabMeasure.AREA, ConabMeasure.PRODUCTION)) {
            val values = sheets.getValue(measure).values
            for (year in years) {
                val stated = values.getValue(brazil)[year] ?: continue
                val sum = CONAB_PLACES.filter { it.state }.sumOf { values.getValue(it)[year]?.value ?: BigDecimal.ZERO }
                if ((sum - stated.value).abs() <= SUM_TOLERANCE) continue
                warn("conab.states", "The states add to $sum, but Brazil says ${stated.value}", conabSeriesId(file, measure, brazil), year, stated.locator)
            }
            // A region against its own states: the first digit of a state's code is its region's.
            for (region in CONAB_PLACES.filter { !it.state && it != brazil }) {
                val digit = (CONAB_PLACES.indexOf(region)).toString()
                val states = CONAB_PLACES.filter { it.state && it.suffix.removePrefix("-uf").startsWith(digit) }
                for (year in years) {
                    val stated = values.getValue(region)[year] ?: continue
                    val sum = states.sumOf { values.getValue(it)[year]?.value ?: BigDecimal.ZERO }
                    if ((sum - stated.value).abs() <= SUM_TOLERANCE) continue
                    warn("conab.region", "Its states add to $sum, but ${region.title} says ${stated.value}", conabSeriesId(file, measure, region), year, stated.locator)
                }
            }
        }
        return findings
    }

    private companion object {
        const val HEADER = 6
        const val FIRST_WINTER_YEAR = 1976
        val LABEL_HEADINGS = setOf("REGIÃO/UF", "UF/REGIÃO")
        val NOTES = listOf("Legenda", "Fonte")
        val COLUMN = Regex("""(\d{4})(?:/(\d{2}))?(?: (Previsão|Estimativa))?(?: \(.\))?""")
        /** The harvest year of 2018/19, the first with a third harvest of maize in the file. */
        const val THIRD_HARVEST_FROM = 2019

        val MARKS = mapOf("Previsão" to ValueKind.FORECAST, "Estimativa" to ValueKind.ESTIMATED)

        /** Half a percent, or a thousand tonnes: above what the rounding of area and yield gives. */
        val RELATIVE_TOLERANCE = BigDecimal("0.005")

        /** Thousands of hectares or tonnes: above what the rounding of 27 states gives. */
        val SUM_TOLERANCE = BigDecimal(2)
    }
}
