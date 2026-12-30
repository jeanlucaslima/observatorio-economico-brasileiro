package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.YearMonth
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

private val WORLD_BANK = Source("world-bank", "WB", "World Bank", "https://www.worldbank.org")

/**
 * The World Bank's terms for datasets give CC BY 4.0, with additional terms, unless a dataset says otherwise. They also
 * say some data come from third parties and may not be redistributed without their consent, and the workbook names
 * outside sources.
 */
private val PINK_SHEET = Dataset(
    "world-bank-pink-sheet", "PINK_SHEET", "Commodity Price Data (The Pink Sheet)", WORLD_BANK.id,
    "https://www.worldbank.org/en/research/commodity-markets", "CC BY 4.0",
)

private val PINK_SHEET_FILES = Distribution("world-bank-pink-sheet-files", PINK_SHEET.id, "Monthly and annual historical workbooks, replaced each month", PINK_SHEET.url)

internal val USD_PER_BARREL = MeasurementUnit("usd-per-barrel", "US dollars per barrel", "\$/bbl")
internal val USD_PER_METRIC_TON = MeasurementUnit("usd-per-metric-ton", "US dollars per metric ton", "\$/mt")
internal val USD_PER_MMBTU = MeasurementUnit("usd-per-mmbtu", "US dollars per million British thermal units", "\$/mmbtu")
internal val USD_PER_KILOGRAM = MeasurementUnit("usd-per-kg", "US dollars per kilogram", "\$/kg")
internal val USD_PER_CUBIC_METER = MeasurementUnit("usd-per-cubic-meter", "US dollars per cubic meter", "\$/cubic meter")
internal val US_CENTS_PER_SHEET = MeasurementUnit("us-cents-per-sheet", "US cents per sheet", "cents/sheet")
internal val USD_PER_DMTU = MeasurementUnit("usd-per-dmtu", "US dollars per dry metric ton unit", "\$/dmtu")
internal val USD_PER_TROY_OUNCE = MeasurementUnit("usd-per-troy-oz", "US dollars per troy ounce", "\$/troy oz")
internal val INDEX_2010 = MeasurementUnit("index-2010", "Index, 2010 = 100", "2010=100")

private val BBL = USD_PER_BARREL
private val MT = USD_PER_METRIC_TON
private val MMBTU = USD_PER_MMBTU
private val KG = USD_PER_KILOGRAM
private val M3 = USD_PER_CUBIC_METER
private val SHEET = US_CENTS_PER_SHEET
private val DMTU = USD_PER_DMTU
private val OZ = USD_PER_TROY_OUNCE

/**
 * One column of the workbook, known by the [label] above it (with single spaces), never by where it is. The sheets have
 * no series codes, so the [slug] is ours. [through] is the last month of a column that has had no value since.
 */
internal class WorldBankColumn(
    val slug: String,
    val label: String,
    val title: String,
    val unit: MeasurementUnit,
    val first: String,
    val note: String? = null,
    val through: String? = null,
) {
    val seriesId = "wb-commodity-$slug"
}

/**
 * How a sheet is laid out: [title] in the second row, column labels somewhere in [labelRows], the unit of each column in
 * [unitRow] (null if the title states it for all), and months from [firstRow] down.
 */
internal class WorldBankSheet(val name: String, val title: String, val labelRows: IntRange, val unitRow: Int?, val firstRow: Int, val columns: List<WorldBankColumn>)

private val PRICE_COLUMNS = listOf(
    WorldBankColumn("crude-oil-average", "Crude oil, average", "Crude oil price, average of Brent, Dubai and WTI", BBL, "1960-01"),
    WorldBankColumn("crude-oil-brent", "Crude oil, Brent", "Crude oil price, Brent", BBL, "1960-01"),
    WorldBankColumn("crude-oil-dubai", "Crude oil, Dubai", "Crude oil price, Dubai", BBL, "1960-01"),
    WorldBankColumn("crude-oil-wti", "Crude oil, WTI", "Crude oil price, West Texas Intermediate (WTI)", BBL, "1982-01"),
    WorldBankColumn("coal-australian", "Coal, Australian", "Coal price, Australian", MT, "1970-01"),
    WorldBankColumn("coal-south-african", "Coal, South African **", "Coal price, South African", MT, "1984-01"),
    WorldBankColumn("natural-gas-us", "Natural gas, US", "Natural gas price, United States", MMBTU, "1960-01"),
    WorldBankColumn("natural-gas-europe", "Natural gas, Europe", "Natural gas price, Europe", MMBTU, "1960-01"),
    WorldBankColumn("lng-japan", "Liquefied natural gas, Japan", "Liquefied natural gas price, Japan", MMBTU, "1977-01", note = "The Description sheet says the two most recent months' averages are estimates"),
    WorldBankColumn("natural-gas-index", "Natural gas index", "Natural gas price index", INDEX_2010, "1977-01"),
    WorldBankColumn("cocoa", "Cocoa", "Cocoa price", KG, "1960-01"),
    WorldBankColumn("coffee-arabica", "Coffee, Arabica", "Coffee price, arabica", KG, "1960-01"),
    WorldBankColumn("coffee-robusta", "Coffee, Robusta", "Coffee price, robusta", KG, "1960-01"),
    WorldBankColumn("tea-average", "Tea, avg 3 auctions", "Tea price, average of three auctions", KG, "1960-01"),
    WorldBankColumn("tea-colombo", "Tea, Colombo", "Tea price, Colombo auctions", KG, "1960-01"),
    WorldBankColumn("tea-kolkata", "Tea, Kolkata", "Tea price, Kolkata auctions", KG, "1960-01"),
    WorldBankColumn("tea-mombasa", "Tea, Mombasa", "Tea price, Mombasa auctions", KG, "1960-01"),
    WorldBankColumn("coconut-oil", "Coconut oil", "Coconut oil price", MT, "1960-01"),
    WorldBankColumn("groundnuts", "Groundnuts", "Groundnut price", MT, "1980-01"),
    WorldBankColumn("fish-meal", "Fish meal", "Fish meal price", MT, "1979-01"),
    WorldBankColumn("groundnut-oil", "Groundnut oil **", "Groundnut oil price", MT, "1960-01"),
    WorldBankColumn("palm-oil", "Palm oil", "Palm oil price", MT, "1960-01"),
    WorldBankColumn("palm-kernel-oil", "Palm kernel oil", "Palm kernel oil price", MT, "1996-01"),
    WorldBankColumn("soybeans", "Soybeans", "Soybean price", MT, "1960-01"),
    WorldBankColumn("soybean-oil", "Soybean oil", "Soybean oil price", MT, "1960-01"),
    WorldBankColumn("soybean-meal", "Soybean meal", "Soybean meal price", MT, "1960-01"),
    WorldBankColumn("rapeseed-oil", "Rapeseed oil", "Rapeseed oil price", MT, "2002-02"),
    WorldBankColumn("sunflower-oil", "Sunflower oil", "Sunflower oil price", MT, "2002-02"),
    WorldBankColumn("barley", "Barley", "Barley price", MT, "1960-01", through = "2020-08"),
    WorldBankColumn("maize", "Maize", "Maize (corn) price", MT, "1960-01"),
    WorldBankColumn("sorghum", "Sorghum", "Sorghum price", MT, "1960-01", through = "2020-08"),
    WorldBankColumn("rice-thai-5", "Rice, Thai 5%", "Rice price, Thai 5% broken", MT, "1960-01"),
    WorldBankColumn("rice-thai-25", "Rice, Thai 25%", "Rice price, Thai 25% broken", MT, "1986-01"),
    WorldBankColumn("rice-thai-a1", "Rice, Thai A.1", "Rice price, Thai A.1", MT, "1986-01"),
    WorldBankColumn("rice-vietnamese-5", "Rice, Viet Namese 5%", "Rice price, Vietnamese 5% broken", MT, "2003-12"),
    WorldBankColumn("wheat-us-srw", "Wheat, US SRW", "Wheat price, US soft red winter", MT, "1979-01"),
    WorldBankColumn("wheat-us-hrw", "Wheat, US HRW", "Wheat price, US hard red winter", MT, "1960-01"),
    WorldBankColumn("banana-europe", "Banana, Europe", "Banana price, Europe", KG, "1997-01"),
    WorldBankColumn("banana-us", "Banana, US", "Banana price, United States", KG, "1960-01"),
    WorldBankColumn("orange", "Orange", "Orange price", KG, "1960-01"),
    WorldBankColumn("beef", "Beef **", "Beef price", KG, "1960-01"),
    WorldBankColumn("chicken", "Chicken **", "Chicken price", KG, "1960-01", note = "The Description sheet says it is the São Paulo State (Brazil) wholesale price of frozen chicken from September 2021, and United States prices before"),
    WorldBankColumn("lamb", "Lamb **", "Lamb price", KG, "1971-01"),
    WorldBankColumn("shrimps-mexican", "Shrimps, Mexican", "Shrimp price, Mexican", KG, "1960-01", through = "2023-10"),
    WorldBankColumn("sugar-eu", "Sugar, EU", "Sugar price, European Union", KG, "1960-01"),
    WorldBankColumn("sugar-us", "Sugar, US", "Sugar price, United States", KG, "1960-01"),
    WorldBankColumn("sugar-world", "Sugar, world", "Sugar price, world", KG, "1960-01"),
    WorldBankColumn("tobacco-us-import", "Tobacco, US import u.v.", "Tobacco price, US import unit value", MT, "1960-01", note = "The Description sheet says the two most recent months reflect estimates"),
    WorldBankColumn("logs-cameroon", "Logs, Cameroon", "Log price, Cameroon", M3, "1970-01"),
    WorldBankColumn("logs-malaysian", "Logs, Malaysian", "Log price, Malaysian", M3, "1960-01"),
    WorldBankColumn("sawnwood-cameroon", "Sawnwood, Cameroon", "Sawnwood price, Cameroon", M3, "1970-01"),
    WorldBankColumn("sawnwood-malaysian", "Sawnwood, Malaysian", "Sawnwood price, Malaysian", M3, "1960-01"),
    WorldBankColumn("plywood", "Plywood", "Plywood price", SHEET, "1979-01"),
    WorldBankColumn("cotton-a-index", "Cotton, A Index", "Cotton price, Cotlook A index", KG, "1960-01"),
    WorldBankColumn("rubber-tsr20", "Rubber, TSR20 **", "Rubber price, TSR20", KG, "1999-01"),
    WorldBankColumn("rubber-rss3", "Rubber, RSS3", "Rubber price, RSS3", KG, "1960-01"),
    WorldBankColumn("phosphate-rock", "Phosphate rock", "Phosphate rock price", MT, "1960-01"),
    WorldBankColumn("dap", "DAP", "Diammonium phosphate (DAP) price", MT, "1967-01"),
    WorldBankColumn("tsp", "TSP", "Triple superphosphate (TSP) price", MT, "1960-01"),
    WorldBankColumn("urea", "Urea", "Urea price", MT, "1960-01"),
    WorldBankColumn("potassium-chloride", "Potassium chloride **", "Potassium chloride price", MT, "1960-01", note = "The Description sheet says it is the Brazil CFR granular spot price from January 2020, and f.o.b. Vancouver before"),
    WorldBankColumn("aluminum", "Aluminum", "Aluminium price", MT, "1960-01"),
    WorldBankColumn("iron-ore", "Iron ore, cfr spot", "Iron ore price, CFR spot", DMTU, "1960-01", note = "The Description sheet says earlier data are annual contract prices and the spot price is from December 2008"),
    WorldBankColumn("copper", "Copper", "Copper price", MT, "1960-01"),
    WorldBankColumn("lead", "Lead", "Lead price", MT, "1960-01"),
    WorldBankColumn("tin", "Tin", "Tin price", MT, "1960-01"),
    WorldBankColumn("nickel", "Nickel", "Nickel price", MT, "1960-01"),
    WorldBankColumn("zinc", "Zinc", "Zinc price", MT, "1960-01"),
    WorldBankColumn("gold", "Gold", "Gold price", OZ, "1960-01"),
    WorldBankColumn("platinum", "Platinum", "Platinum price", OZ, "1960-01"),
    WorldBankColumn("silver", "Silver", "Silver price", OZ, "1960-01"),
)

/** The sheet of indices labels each column in one of four rows, as a tree of groups. */
private val INDEX_COLUMNS = listOf(
    WorldBankColumn("index-total", "Total Index", "Commodity price index: Total", INDEX_2010, "1960-01"),
    WorldBankColumn("index-energy", "Energy", "Commodity price index: Energy", INDEX_2010, "1960-01"),
    WorldBankColumn("index-non-energy", "Non-energy **", "Commodity price index: Non-energy", INDEX_2010, "1960-01"),
    WorldBankColumn("index-agriculture", "Agriculture **", "Commodity price index: Agriculture", INDEX_2010, "1960-01"),
    WorldBankColumn("index-beverages", "Beverages", "Commodity price index: Beverages", INDEX_2010, "1960-01"),
    WorldBankColumn("index-food", "Food **", "Commodity price index: Food", INDEX_2010, "1960-01"),
    WorldBankColumn("index-oils-and-meals", "Oils & Meals", "Commodity price index: Oils and meals", INDEX_2010, "1960-01"),
    WorldBankColumn("index-grains", "Grains", "Commodity price index: Grains", INDEX_2010, "1960-01"),
    WorldBankColumn("index-other-food", "Other Food **", "Commodity price index: Other food", INDEX_2010, "1960-01"),
    WorldBankColumn("index-raw-materials", "Raw Materials", "Commodity price index: Raw materials", INDEX_2010, "1960-01"),
    WorldBankColumn("index-timber", "Timber", "Commodity price index: Timber", INDEX_2010, "1960-01"),
    WorldBankColumn("index-other-raw-materials", "Other Raw Mat.", "Commodity price index: Other raw materials", INDEX_2010, "1960-01"),
    WorldBankColumn("index-fertilizers", "Fertilizers **", "Commodity price index: Fertilizers", INDEX_2010, "1960-01"),
    WorldBankColumn("index-metals-and-minerals", "Metals & Minerals", "Commodity price index: Metals and minerals", INDEX_2010, "1960-01"),
    WorldBankColumn("index-base-metals", "Base Metals (ex. iron ore)", "Commodity price index: Base metals (excluding iron ore)", INDEX_2010, "1960-01"),
    WorldBankColumn("index-precious-metals", "Precious Metals", "Commodity price index: Precious metals", INDEX_2010, "1960-01"),
)

internal val WORLD_BANK_SHEETS = listOf(
    WorldBankSheet("Monthly Prices", "monthly prices in nominal US dollars, 1960 to present", 5..5, 6, 7, PRICE_COLUMNS),
    WorldBankSheet("Monthly Indices", "monthly indices based on nominal US dollars, 2010=100, 1960 to present", 6..9, null, 10, INDEX_COLUMNS),
)

/** The World Bank's monthly commodity prices and price indices. They are world or market prices, so they have no geography. */
internal fun worldBank(
    workbook: String = "https://thedocs.worldbank.org/en/doc/74e8be41ceb20fa0da750cda2f6b9e4e-0050012026/related/CMO-Historical-Data-Monthly.xlsx",
): PortfolioPart {
    val columns = WORLD_BANK_SHEETS.flatMap { sheet -> sheet.columns.map { sheet to it } }
    val series = columns.map { (_, it) ->
        Series(
            it.seriesId, it.slug, it.title, "commodity-${it.slug}", PINK_SHEET.id, Frequency.MONTHLY, Transformation.NONE, it.unit,
            listOf(Dimension("market", "world-bank-commodity", it.slug, it.label)),
        )
    }
    // The delay is our estimate from one issue's date, not a calendar the World Bank announces.
    val descriptors = columns.map { (_, it) ->
        SeriesDescriptor(
            it.seriesId, PINK_SHEET_FILES.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(2), Duration.ofDays(15), KNOWLEDGE_ZONE),
            HistoricalCoverage(YearMonth.parse(it.first).atDay(1), it.through?.let { month -> YearMonth.parse(month).atDay(1) }),
            RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(WORLD_BANK),
        datasets = listOf(PINK_SHEET),
        distributions = listOf(PINK_SHEET_FILES),
        indicators = columns.map { (sheet, it) ->
            Indicator(
                "commodity-${it.slug}", "COMMODITY_${it.slug.uppercase().replace('-', '_')}", it.title, WORLD_BANK.id,
                "Column '${it.label}' of the sheet ${sheet.name}: " +
                    (if (sheet.unitRow == null) "index of nominal US dollar prices, 2010 = 100" else "monthly price in nominal US dollars") +
                    it.note?.let { note -> ". $note" }.orEmpty(),
            )
        },
        series = series,
        services = listOf(PinkSheetService(PINK_SHEET, PINK_SHEET_FILES, descriptors, WORLD_BANK_SHEETS, URI(workbook))),
    )
}

/**
 * The Pink Sheet's workbook of monthly data: one address, replaced each month, with the history from 1960, which the
 * World Bank may restate.
 *
 * - Months are text, such as `1960M01`, one per row without a gap. A sheet where they are not gives nothing.
 * - A column is found by its label. One whose label or unit changed gives nothing, and says so. The others are read.
 * - `…` and `...` in the cells, and `..` in the workbook's notes, mean no data. They and empty cells are no value.
 * - An Excel error such as `#VALUE!`, which the workbook has in a few old months, is no value either, with a warning.
 */
internal class PinkSheetService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val sheets: List<WorldBankSheet>,
    private val workbook: URI,
) : SourceService {
    override val interpreter = Interpreter("world-bank-pink-sheet", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, workbook))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val book = try {
            Xlsx.read(artifact.bytes)
        } catch (e: UnreadableWorkbook) {
            return Interpretation(emptyList(), emptyList(), listOf(problem("world-bank.layout", artifact, "Not a readable workbook: ${e.message}")))
        }
        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        for (wanted in sheets) read(artifact, book, wanted, candidates, covers, problems)
        return Interpretation(candidates, covers, problems)
    }

    private fun read(
        artifact: Artifact, book: Workbook, wanted: WorldBankSheet,
        candidates: MutableList<ObservationCandidate>, covers: MutableList<StatedCoverage>, problems: MutableList<Finding>,
    ) {
        fun unusable(message: String, ref: String? = null) {
            problems += problem("world-bank.layout", artifact, "Sheet '${wanted.name}': $message", ref?.let { "${wanted.name}!$it" })
        }
        val sheet = book.sheet(wanted.name) ?: return unusable("not in the workbook")
        if (sheet[1, 1].text() != PUBLICATION || sheet[2, 1].text() != wanted.title) return unusable("not '${wanted.title}'", "A2")

        val rows = sheet.rows.filter { it.index >= wanted.firstRow }
        if (rows.isEmpty()) return unusable("no months")
        rows.forEachIndexed { i, row ->
            val month = FIRST.plusMonths(i.toLong())
            val label = "%04dM%02d".format(month.year, month.monthValue)
            if (row.index != wanted.firstRow + i || row[1].text() != label) return unusable("row ${row.index} is not $label", "A${row.index}")
        }

        val labels = wanted.labelRows.flatMap { sheet.row(it)?.cells.orEmpty() }.filter { it.column > 1 && it.text().isNotEmpty() }
            .groupBy({ it.column }, { it.text() })
        for (column in wanted.columns) {
            val found = labels.filterValues { it == listOf(column.label) }.keys.singleOrNull()
            fun refuse(message: String, ref: String) {
                problems += problem("world-bank.column", artifact, message, "${wanted.name}!$ref", column.seriesId)
            }
            if (found == null) {
                refuse("No column labelled '${column.label}', or more than one", "A${wanted.labelRows.first}")
                continue
            }
            val unit = wanted.unitRow?.let { sheet[it, found].text() }
            if (unit != null && unit != "(${column.unit.symbol})") {
                refuse("'${column.label}' is in '$unit', not '(${column.unit.symbol})'", Position(wanted.unitRow, found).toString())
                continue
            }
            val values = mutableListOf<Pair<YearMonth, BigDecimal>>()
            rows.forEachIndexed { i, row ->
                val cell = row[found] ?: return@forEachIndexed
                val month = FIRST.plusMonths(i.toLong())
                val at = "${wanted.name}!${cell.ref}"
                when {
                    cell is Cell.Number -> {
                        values += month to cell.value
                        candidates += ObservationCandidate(
                            column.seriesId, ReferencePeriod.month(month), cell.value, ValueKind.OBSERVED,
                            listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, at)),
                        )
                    }
                    cell is Cell.Text && cell.value.trim() in NO_DATA -> Unit
                    else -> {
                        val finding = problem("world-bank.value", artifact, "Not a number: ${(cell as? Cell.Error)?.code ?: cell.text()}", at, column.seriesId, month.atDay(1))
                        problems += if (cell is Cell.Error) finding.copy(severity = Severity.WARNING) else finding
                    }
                }
            }
            if (values.isNotEmpty()) covers += StatedCoverage(column.seriesId, values.first().first.atDay(1), values.last().first.atDay(1))
        }
    }

    private companion object {
        const val PUBLICATION = "World Bank Commodity Price Data (The Pink Sheet)"
        val FIRST: YearMonth = YearMonth.of(1960, 1)
        val NO_DATA = setOf("", "…", "...", "..")

        /** Text with single spaces, and nothing for any other kind of cell. */
        fun Cell?.text() = (this as? Cell.Text)?.value?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
    }
}
