package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.net.URISyntaxException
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
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.knowledge.knowledgeDate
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

private const val TRAFFIC = "https://www.gov.br/transportes/pt-br/assuntos/transito"

internal val SENATRAN = Source("senatran", "SENATRAN", "Secretaria Nacional de Trânsito", "$TRAFFIC/conteudo-Senatran")

/** The licence is the one the footer of the site states. It allows no derived works, so republishing needs a decision. */
internal val SENATRAN_FLEET = Dataset(
    "senatran-frota", "SENATRAN_FROTA", "Frota de veículos, por tipo e com placa, por Unidade da Federação", SENATRAN.id,
    "$TRAFFIC/conteudo-Senatran/estatisticas-frota-de-veiculos-senatran", "CC BY-ND 3.0",
)

private val SENATRAN_WORKBOOKS = Distribution(
    "senatran-frota-workbooks", SENATRAN_FLEET.id, "The workbook by state and type of each month, linked by the page of its year", SENATRAN_FLEET.url,
)

internal val REGISTERED_VEHICLES = MeasurementUnit("vehicles", "Vehicles", "veículos")

/** The page of a year is this address with `-2026` and so on. */
private const val YEAR_PAGES = "$TRAFFIC/conteudo-Senatran/frota-de-veiculos"

/** The oldest month the pages have as `.xlsx`. Older ones are inside `.zip` or `.rar` files. */
private val SENATRAN_FIRST: YearMonth = YearMonth.of(2014, 1)

private const val BRAZIL_CODE = "BR"

/** [column] is the workbook's own header. The definitions are those of the glossary in the workbooks of early 2014. */
internal class FleetType(val column: String, val slug: String, val title: String, val definition: String) {
    fun seriesId(area: String) = "senatran-fleet-$slug" + if (area == BRAZIL_CODE) "" else "-uf$area"
}

internal val FLEET_TYPES = listOf(
    FleetType("TOTAL", "total", "Vehicle fleet", "All types of vehicle, the 21 that the table has columns for"),
    FleetType("AUTOMÓVEL", "automovel", "Cars", "Automóvel: motor vehicle to carry passengers, up to eight besides the driver"),
    FleetType("CAMINHÃO", "caminhao", "Trucks", "Caminhão: motor vehicle to carry cargo, with a body, of more than 3,500 kg gross. Truck tractors are apart"),
    FleetType("CAMINHÃO TRATOR", "caminhao-trator", "Truck tractors", "Caminhão trator: motor vehicle made to pull or drag another"),
    FleetType("CAMINHONETE", "caminhonete", "Light cargo vehicles", "Caminhonete: motor vehicle to carry cargo, of up to 3,500 kg gross"),
    FleetType("CAMIONETA", "camioneta", "Mixed-use vehicles", "Camioneta: four-wheeled motor vehicle to carry people and cargo in one compartment"),
    FleetType("MOTOCICLETA", "motocicleta", "Motorcycles", "Motocicleta: two-wheeled motor vehicle ridden astride. Motonetas are apart"),
    FleetType("MOTONETA", "motoneta", "Scooters", "Motoneta: two-wheeled motor vehicle driven sitting"),
    FleetType("ÔNIBUS", "onibus", "Buses", "Ônibus: passenger transport for more than 20 people. Minibuses (micro-ônibus) are apart"),
)

/** The states' fleet of registered vehicles, from the SENATRAN's monthly workbooks. */
internal fun senatran(pages: String = YEAR_PAGES): PortfolioPart {
    val areas = listOf(BRAZIL_CODE to "Brasil") + STATES
    val series = FLEET_TYPES.flatMap { type ->
        areas.map { (area, name) ->
            type to Series(
                type.seriesId(area), "${type.column}/$area", "${type.title}, $name", "senatran-fleet-${type.slug}", SENATRAN_FLEET.id,
                Frequency.MONTHLY, Transformation.NONE, REGISTERED_VEHICLES,
                if (area == BRAZIL_CODE) BRAZIL else listOf(Dimension.geography(GeographyScheme.STATE, area, name)),
            )
        }
    }
    // Not promised anywhere. On 2026-12-30 October was the latest month linked, its page last changed on 23 November.
    // We know of no rule on revisions. Some file names say they are second uploads.
    val descriptors = series.map { (_, it) ->
        SeriesDescriptor(
            it.id, SENATRAN_WORKBOOKS.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(1), Duration.ofDays(60), KNOWLEDGE_ZONE),
            HistoricalCoverage(SENATRAN_FIRST.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        sources = listOf(SENATRAN),
        datasets = listOf(SENATRAN_FLEET),
        distributions = listOf(SENATRAN_WORKBOOKS),
        indicators = FLEET_TYPES.map {
            Indicator(
                "senatran-fleet-${it.slug}", "SENATRAN_FLEET_${it.slug.uppercase().replace('-', '_')}", it.title, SENATRAN.id,
                "Vehicles with licence plates registered in RENAVAM, a stock as of the month of the table. ${it.definition}. " +
                    "It counts registrations, not vehicles in use",
            )
        },
        series = series.map { it.second },
        services = listOf(SenatranService(descriptors, pages)),
        // A page for each year and a workbook for each month: 65 requests on 2026-12-30, 13 for a full year.
        onRequest = true,
    )
}

/**
 * The workbooks "Frota por UF e Tipo de Veículo" of the SENATRAN, one for each month, linked by a page for each year.
 *
 * - The text of every link is the same. The month is that of the heading "Frota Nacional (month of year)" above it,
 *   and the title of the workbook must state the same month. File names follow no rule and are not read.
 * - Only the months asked for are fetched. The window is kept in the fragment of the page's address, which is never sent.
 * - Links to `.xls`, `.rar` and `.zip` are not followed, so those months are left as they are: nothing is claimed.
 * - A month with two different workbooks under its heading is ambiguous and neither is read.
 * - The table states Brazil, the five regions and the states. Regions are not read and nothing is summed here.
 */
internal class SenatranService(series: List<SeriesDescriptor>, private val pages: String) : SourceService {
    override val interpreter = Interpreter("senatran-frota", "1")
    override val datasets = listOf(DatasetDescriptor(SENATRAN_FLEET, listOf(DistributionDescriptor(SENATRAN_WORKBOOKS)), series))
    private val seriesIds = series.map { it.seriesId }
    private val address = Regex("""-(\d{4})#from=([\d-]+)&to=([\d-]+)$""")

    /** A page holds a year, so a group for each. */
    override fun plan(need: SyncNeed): List<RequestGroup> = (need.from.year..need.to.year).map { year ->
        val from = maxOf(need.from, LocalDate.of(year, 1, 1))
        val to = minOf(need.to, LocalDate.of(year, 12, 31))
        RequestGroup(seriesIds, from, to, listOf(SourceRequest(SENATRAN_WORKBOOKS.id, URI("$pages-$year#from=$from&to=$to"), answers = setOf(200, 404))))
    }

    override fun followUps(artifact: Artifact): List<SourceRequest> =
        if (isPage(artifact) && artifact.retrieval.httpStatus != 404) links(artifact).files.values.map { SourceRequest(SENATRAN_WORKBOOKS.id, it) } else emptyList()

    /** The workbook of each month of the window that has exactly one, and what is wrong with the others. */
    private class Links(val files: Map<YearMonth, URI>, val problems: List<Finding>)

    private fun links(page: Artifact): Links {
        val (year, from, to) = checkNotNull(address.find(page.retrieval.requestUrl)) { "Not a request for a yearly page" }.destructured
        val window = LocalDate.parse(from)..LocalDate.parse(to)
        val base = URI(page.retrieval.requestUrl.substringBefore('#'))
        val found = mutableMapOf<YearMonth, MutableSet<URI>>()
        val problems = mutableListOf<Finding>()
        val before = StringBuilder()
        var headings = 0
        fun refuse(message: String, month: YearMonth? = null) {
            problems += problem("senatran.page", page, message, period = month?.atDay(1))
        }
        for (token in TOKEN.findAll(page.text())) {
            val (href, inner) = token.destructured
            if (href.isEmpty()) {
                if (!token.value.startsWith("<")) before.append(plain(token.value))
                continue
            }
            val label = plain(inner.replace(TAG, "")).trim()
            if (WORKBOOK_LABEL.matches(label)) {
                val heading = HEADING.findAll(before).lastOrNull()
                val number = heading?.let { MONTHS.indexOf(it.groupValues[2].lowercase()) + 1 } ?: 0
                if (heading == null || heading.groupValues[1].isEmpty() || number == 0 || heading.groupValues[3] != year) {
                    refuse("A link to a workbook by state under no heading of a month of $year: $href")
                } else {
                    headings++
                    val month = YearMonth.of(year.toInt(), number)
                    if (XLSX.containsMatchIn(href) && month.atDay(1) in window) {
                        val file = try {
                            base.resolve(URI(href))
                        } catch (_: URISyntaxException) {
                            null
                        }
                        if (file == null || file.scheme != base.scheme || file.host != base.host) {
                            refuse("Not an address of this site for $month: $href", month)
                        } else {
                            found.getOrPut(month) { mutableSetOf() } += file
                        }
                    }
                }
            }
            before.append(label)
        }
        // A year whose months are all .xls is fine. A page without a single link of the kind is not the page we know.
        if (headings == 0 && problems.isEmpty()) refuse("The page links no workbook by state and type: ${page.text().take(200)}")
        found.filter { it.value.size > 1 }.forEach { (month, files) -> refuse("Several workbooks under the heading of $month: ${files.joinToString()}", month) }
        return Links(found.filter { it.value.size == 1 }.toSortedMap().mapValues { it.value.single() }, problems)
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val page = artifacts.single(::isPage)
        if (page.retrieval.httpStatus == 404) {
            // The page of a year appears some weeks into it: that of 2026 was published on 13 February.
            val (year) = checkNotNull(address.find(page.retrieval.requestUrl)).destructured
            val today = page.retrieval.retrievedAt.knowledgeDate()
            return if (year.toInt() >= today.year && today.monthValue <= NEW_YEAR_MONTHS) Interpretation(emptyList(), emptyList())
            else unusable("senatran.not-found", page, "There is no page for $year")
        }
        val links = links(page)
        val problems = links.problems.toMutableList()
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val files = artifacts.filterNot(::isPage).associateBy { it.retrieval.requestUrl }
        for ((month, uri) in links.files) {
            val file = files[uri.toString()] ?: continue
            try {
                require(month.atEndOfMonth() < file.retrieval.retrievedAt.knowledgeDate()) { "$month had not ended" }
                read(file, month, candidates, covers, problems)
            } catch (e: IllegalArgumentException) {
                problems += problem("senatran.layout", file, "Not a workbook we know: ${e.message}", period = month.atDay(1))
            }
        }
        return Interpretation(candidates, covers, problems)
    }

    /** @throws IllegalArgumentException if the workbook is not laid out as we know, or is of another month. */
    private fun read(
        file: Artifact, month: YearMonth, candidates: MutableList<ObservationCandidate>, covers: MutableList<StatedCoverage>, problems: MutableList<Finding>,
    ) {
        // The sheet's name follows no rule, and some workbooks have a glossary before it. So it is told by its title.
        fun title(sheet: Sheet) = (sheet[1, 1] as? Cell.Text)?.value?.let(::tidy).orEmpty()
        val sheet = Xlsx.read(file.bytes).sheets.filter { title(it).startsWith(TITLE) }.let { requireNotNull(it.singleOrNull()) { "${it.size} sheets are titled '$TITLE'" } }
        val stated = requireNotNull(PERIOD.matchEntire(title(sheet).removePrefix(TITLE))) { "no month in the title '${title(sheet)}'" }
        val number = MONTH_LETTERS.indexOf(stated.groupValues[1].uppercase()) + 1
        require(number == month.monthValue && stated.groupValues[2].toInt() == month.year) {
            "the title says ${stated.groupValues[1]}/${stated.groupValues[2]}, the page says $month"
        }
        val header = sheet.row(HEADER_ROW)?.cells.orEmpty().map { (it as? Cell.Text)?.value?.let(::tidy) }
        require(header == COLUMNS) { "row $HEADER_ROW is $header" }

        // The table ends at the first row without a label. A table of percentages follows.
        val rows = generateSequence(HEADER_ROW + 1) { it + 1 }
            .map { index -> sheet.row(index)?.let { row -> (row[1] as? Cell.Text)?.value?.let(::tidy)?.takeIf(String::isNotEmpty)?.let { it to row } } }
            .takeWhile { it != null }.filterNotNull().toList().groupBy({ it.first }, { it.second })
        val start = month.atDay(1)
        val labels = listOf(BRAZIL_CODE to "Brasil") + STATES
        (rows.keys - labels.map { it.second }.toSet() - REGIONS).forEach { label ->
            problems += problem("senatran.row", file, "Unknown line '$label' in $month", "${sheet.name}!A${rows.getValue(label).first().index}", period = start)
        }
        for ((area, name) in labels) {
            val row = rows[name]?.singleOrNull()
            for (type in FLEET_TYPES) {
                val series = type.seriesId(area)
                covers += StatedCoverage(series, start, start)
                if (row == null) {
                    problems += problem("senatran.row", file, "No single line for $name in $month", sheet.name, series, start)
                    continue
                }
                val column = COLUMNS.indexOf(type.column) + 1
                val locator = "${sheet.name}!${Position(row.index, column)}"
                val cell = row[column]
                val value = (cell as? Cell.Number)?.value?.takeIf { !cell.isDate && it.signum() >= 0 && it.isWhole() }
                if (value == null) {
                    problems += problem("senatran.value", file, "Not a number of vehicles: $cell", locator, series, start)
                    continue
                }
                candidates += ObservationCandidate(
                    series, ReferencePeriod.month(month), value, ValueKind.OBSERVED,
                    listOf(Evidence(file.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
        }
    }

    private fun isPage(artifact: Artifact) = address.containsMatchIn(artifact.retrieval.requestUrl)

    private companion object {
        /** A link with its content, or any other tag, or text between tags. */
        val TOKEN = Regex("""<a\b[^>]*?href="([^"]+)"[^>]*>(.*?)</a>|<[^>]*>|[^<]+""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val TAG = Regex("<[^>]*>")
        val SPACES = Regex("""\s+""")
        val WORKBOOK_LABEL = Regex("""(\d+ ?- ?)?Frota por UF e Tipo( de Ve[ií]culos?)?""", RegexOption.IGNORE_CASE)

        /** Any "(month of year)". Its first group says whether it is a heading of the national fleet. */
        val HEADING = Regex("""(Frota Nacional ?)?\( ?(\p{L}+) ?(?:de )?(\d{4}) ?\)""", RegexOption.IGNORE_CASE)
        val XLSX = Regex("""\.xlsx(/@@download/file)?$""", RegexOption.IGNORE_CASE)
        val MONTHS = listOf("janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro")
        val MONTH_LETTERS = listOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")
        const val NEW_YEAR_MONTHS = 3

        const val TITLE = "Frota de veículos, por tipo e com placa, segundo as Grandes Regiões e Unidades da Federação"
        /** `OUT/2026`, and once `AGO / 2026`. The page must name the same month. */
        val PERIOD = Regex(""" ?- ?(\p{L}{3}) ?/ ?(\d{4})""")
        const val HEADER_ROW = 3
        val COLUMNS = listOf(
            "Grandes Regiões e Unidades da Federação", "TOTAL", "AUTOMÓVEL", "BONDE", "CAMINHÃO", "CAMINHÃO TRATOR", "CAMINHONETE", "CAMIONETA",
            "CHASSI PLATAFORMA", "CICLOMOTOR", "MICROÔNIBUS", "MOTOCICLETA", "MOTONETA", "ÔNIBUS", "QUADRICICLO", "REBOQUE", "SEMI-REBOQUE",
            "SIDE-CAR", "OUTROS", "TRATOR ESTEIRA", "TRATOR RODAS", "TRICICLO", "UTILITÁRIO",
        )
        val REGIONS = setOf("Norte", "Nordeste", "Sudeste", "Sul", "Centro-Oeste")

        fun tidy(text: String) = text.replace(SPACES, " ").trim()

        /** Text of the page with its spaces made plain. */
        fun plain(text: String) = text.replace("&nbsp;", " ").replace('\u00a0', ' ').replace(SPACES, " ")

        fun BigDecimal.isWhole() = stripTrailingZeros().scale() <= 0
    }
}
