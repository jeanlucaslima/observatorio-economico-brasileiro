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
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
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

private val BNDES = Source("bndes", "BNDES", "Banco Nacional de Desenvolvimento Econômico e Social", "https://www.bndes.gov.br")

/** The catalogue states the Open Data Commons Open Database License (ODbL) for the dataset. */
private val BNDES_DISBURSEMENTS = Dataset(
    "bndes-disbursements", "BNDES_DESEMBOLSOS", "Estatísticas de Desembolsos", BNDES.id,
    "https://dadosabertos.bndes.gov.br/dataset/desembolsos", "ODbL",
)

private const val BNDES_FILES = "https://dadosabertos.bndes.gov.br/dataset/e8af6ed2-c028-4e63-bd28-dff6c31e42d5/resource"

private const val DISBURSEMENTS = "bndes-disbursements"

private val BNDES_FIRST: YearMonth = YearMonth.of(1995, 1)

/** The columns of the file by state, in its order, with the IBGE codes. */
private val BNDES_STATES = listOf(
    "acre" to "12", "amapa" to "16", "amazonas" to "13", "para" to "15", "rondonia" to "11", "roraima" to "14", "tocantins" to "17",
    "alagoas" to "27", "bahia" to "29", "ceara" to "23", "maranhao" to "21", "paraiba" to "25", "pernambuco" to "26", "piaui" to "22",
    "rio_grande_do_norte" to "24", "sergipe" to "28", "espirito_santo" to "32", "minas_gerais" to "31", "rio_de_janeiro" to "33",
    "sao_paulo" to "35", "parana" to "41", "rio_grande_do_sul" to "43", "santa_catarina" to "42", "distrito_federal" to "53",
    "goias" to "52", "mato_grosso" to "51", "mato_grosso_do_sul" to "50",
)

private fun bndesSeries(id: String, column: String, title: String, dimensions: List<Dimension>) = column to Series(
    "$DISBURSEMENTS-$id", column, "BNDES disbursements, $title", DISBURSEMENTS, BNDES_DISBURSEMENTS.id, Frequency.MONTHLY, Transformation.NONE,
    Units.brlMillion, dimensions,
)

/** One of the CSV files: a line per month, and after the year and the month a column for each series. */
/** The first month from which the class of small companies is filled every month. */
private val SMALL_COMPANIES_FROM = YearMonth.of(1998, 4)

internal class BndesTable(val slug: String, val path: String, val series: List<Pair<String, Series>>) {
    /** As the file writes it, every name between quotes. */
    val header = (listOf("ano", "mes") + series.map { it.first }).joinToString(";") { "\"$it\"" }
}

private val BY_SECTOR = BndesTable(
    "sector", "1194b89b-71ee-4e0e-b215-c873fc321992/download/desembolsos-por-setor-bndes-desembolsos.csv",
    listOf(
        Triple("agropecuaria", "Agropecuária", "agriculture and livestock"),
        Triple("comercio_e_servicos", "Comércio e serviços", "trade and services"),
        Triple("industria", "Indústria", "industry"),
        Triple("infraestrutura", "Infraestrutura", "infrastructure"),
    ).map { (column, name, title) ->
        val slug = column.replace('_', '-')
        bndesSeries("sector-$slug", column, "$title, Brazil", BRAZIL + Dimension("sector", "bndes-sector", slug, name))
    },
)

private val BY_STATE = BndesTable(
    "state", "51094971-4f4f-4c43-9912-3b2f1c9c60ed/download/desembolsos-por-uf-desembolsos.csv",
    BNDES_STATES.map { (column, code) ->
        val name = STATES.toMap().getValue(code)
        bndesSeries("state-uf$code", column, name, listOf(Dimension.geography(GeographyScheme.STATE, code, name)))
    },
)

private val BY_SIZE = BndesTable(
    "size", "849cf14d-2dde-442d-9c67-3293b1833960/download/desembolsos-por-porte-de-empresa-desembolsos.csv",
    listOf(
        Triple("micro", "Micro", "micro companies"),
        Triple("pequena", "Pequena", "small companies"),
        Triple("media", "Média", "medium companies"),
        Triple("grande", "Grande", "large companies"),
    ).map { (column, name, title) ->
        bndesSeries("size-$column", column, "$title, Brazil", BRAZIL + Dimension("company-size", "bndes-company-size", column, name))
    },
)

/**
 * The monthly disbursements of the BNDES System by sector, by state and by size of company, from 1995, as the tables of
 * its open data state them. One CSV file for each, with the whole history: three requests.
 *
 * The files state no totals, and none is summed here. The dictionary says the state is where the investment was made or
 * where the client is registered, and the size is by the BNDES's classification in force at the time.
 */
internal fun bndes(url: String = BNDES_FILES): PortfolioPart {
    val books = listOf(BY_SECTOR, BY_STATE, BY_SIZE).map { table ->
        val distribution = Distribution(
            "$DISBURSEMENTS-${table.slug}-csv", BNDES_DISBURSEMENTS.id, "One CSV file with the whole history, rewritten at each update",
            "$url/${table.path}",
        )
        val descriptors = table.series.map { (_, series) ->
            // The catalogue says the data are updated every three months. The delays are our estimate.
            SeriesDescriptor(
                series.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(30), Duration.ofDays(150), KNOWLEDGE_ZONE),
                HistoricalCoverage(BNDES_FIRST.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
            )
        }
        distribution to BndesService(distribution, descriptors, table)
    }
    return PortfolioPart(
        sources = listOf(BNDES),
        datasets = listOf(BNDES_DISBURSEMENTS),
        distributions = books.map { it.first },
        indicators = listOf(
            Indicator(
                DISBURSEMENTS, "BNDES_DISBURSEMENTS", "Disbursements of the BNDES System", BNDES.id,
                "Value of the financing released (\"liberação\") in the month by the BNDES System, directly or through accredited " +
                    "institutions, in millions of reais at current prices",
            ),
        ),
        series = listOf(BY_SECTOR, BY_STATE, BY_SIZE).flatMap { table -> table.series.map { it.second } },
        services = books.map { it.second },
    )
}

/**
 * One of the CSV files.
 *
 * - ASCII or Windows-1252, `;` between columns, LF after every line. The header must be the one we know.
 * - The year and the month are bare numbers. Every value is between quotes, with a decimal comma and no thousands
 *   separator. It is read with all its digits. Zero is a value: the file states it, for instance, for small companies
 *   in months of 1995 to 1998. An empty value says nothing.
 * - A month that had not ended when the file was fetched is not read. A month stated twice has no value.
 */
internal class BndesService(
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val table: BndesTable,
) : SourceService {
    override val interpreter = Interpreter("$DISBURSEMENTS-${table.slug}", "2")
    override val datasets = listOf(DatasetDescriptor(BNDES_DISBURSEMENTS, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val text = try {
            charset("windows-1252").newDecoder().decode(ByteBuffer.wrap(artifact.bytes)).toString()
        } catch (_: CharacterCodingException) {
            return unusable("bndes.layout", artifact, "Not Windows-1252")
        }
        val lines = text.removeSuffix("\n").split("\n")
        if (lines.first() != table.header) return unusable("bndes.layout", artifact, "Not the known columns")
        // The file ends its last line. Without that, the last number may have been cut short.
        if (!text.endsWith("\n") || lines.size == 1) return unusable("bndes.layout", artifact, "The file is cut short")

        val today = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val problems = mutableListOf<Finding>()
        val months = linkedMapOf<YearMonth, MutableList<Pair<Int, List<String>>>>()
        for (index in 1 until lines.size) {
            val line = index + 1
            val cells = lines[index].split(";")
            val year = cells[0].takeIf { YEAR.matches(it) }?.toInt()
            val number = cells.getOrNull(1)?.takeIf { MONTH.matches(it) }?.toInt()
            val month = if (year != null && number != null) YearMonth.of(year, number) else null
            fun refuse(rule: String, message: String) {
                problems += problem("bndes.$rule", artifact, "$message: ${lines[index].take(200)}", "line=$line", period = month?.atDay(1))
            }
            if (cells.size != table.series.size + 2) {
                refuse("columns", "Not ${table.series.size + 2} columns")
            } else if (month == null || month < BNDES_FIRST) {
                refuse("month", "No readable month from $BNDES_FIRST on")
            } else if (month.atEndOfMonth() < today) {
                months.getOrPut(month) { mutableListOf() } += line to cells
            }
        }

        val candidates = mutableListOf<ObservationCandidate>()
        table.series.forEachIndexed { index, (column, series) ->
            for ((month, stated) in months) {
                val (line, cells) = stated.first()
                val locator = "line=$line&column=$column"
                fun refuse(rule: String, message: String) {
                    problems += problem("bndes.$rule", artifact, message, locator, series.id, month.atDay(1))
                }
                if (stated.size > 1) {
                    refuse("duplicate", "$month is stated on lines ${stated.joinToString { "${it.first}" }}")
                    continue
                }
                val cell = cells[index + 2]
                if (cell == "\"\"" || cell.isEmpty()) continue
                val written = VALUE.matchEntire(cell)?.groupValues?.get(1)
                if (written == null) {
                    refuse("value", "No readable value: ${cell.take(200)}")
                    continue
                }
                val value = BigDecimal(written.replace(',', '.'))
                // Until March 1998 the file has no disbursement to small companies in any month but three, while the
                // other sizes go on and the totals of the three files agree: the class was not in use, and its zeros
                // are no measurement.
                val unclassified = series.id == "bndes-disbursements-size-pequena" && value.signum() == 0 && month < SMALL_COMPANIES_FROM
                candidates += ObservationCandidate(
                    series.id, ReferencePeriod.month(month), value.takeUnless { unclassified }, if (unclassified) ValueKind.MISSING else ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
        }
        val covers = if (months.isEmpty()) {
            emptyList()
        } else {
            table.series.map { StatedCoverage(it.second.id, months.keys.min().atDay(1), months.keys.max().atDay(1)) }
        }
        return Interpretation(candidates.sortedWith(compareBy({ it.seriesId }, { it.period.start })), covers, problems)
    }

    private companion object {
        val YEAR = Regex("""\d{4}""")
        val MONTH = Regex("""[1-9]|1[0-2]""")
        val VALUE = Regex("\"(-?\\d+(?:,\\d+)?)\"")
    }
}
