package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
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
import observatorio.source.IrregularPeriods
import observatorio.source.NoExpectation
import observatorio.source.ObservationCalendar
import observatorio.source.ObservationCandidate
import observatorio.source.PublicationPolicy
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed
import observatorio.source.Unscheduled

private val ANEEL = Source("aneel", "ANEEL", "Agência Nacional de Energia Elétrica", "https://www.gov.br/aneel")

internal val KILOWATTS = MeasurementUnit("kw", "Kilowatts", "kW")
internal val BRL_PER_MEGAWATT_HOUR = MeasurementUnit("brl-per-mwh", "Brazilian reais per megawatt-hour", "R$/MWh")

private const val CATALOGUE = "https://dadosabertos.aneel.gov.br/dataset"

/** The catalogue states the Open Data Commons Open Database License (ODbL) for each of these datasets. */
private fun dataset(id: String, code: String, title: String, page: String) = Dataset(id, code, title, ANEEL.id, "$CATALOGUE/$page", "ODbL")

private val CAPACITY_BY_STATE = dataset(
    "aneel-capacity-by-state", "ANEEL_CAPACIDADE_UF", "Capacidade Instalada por Unidade da Federação", "capacidade-instalada-por-unidade-da-federacao",
)
private val CAPACITY_BY_TYPE = dataset(
    "aneel-capacity-by-type", "ANEEL_EMPREENDIMENTOS_OPERACAO", "Quantidade de empreendimentos de geração de energia em operação", "empreendimentos-em-operacao",
)
private val TARIFF_FLAGS = dataset("aneel-tariff-flags", "ANEEL_BANDEIRAS_TARIFARIAS", "Bandeiras Tarifárias", "bandeiras-tarifarias")

/** The states as the capacity file abbreviates them, with their IBGE codes. Its names of states are spelled in several ways. */
private val ANEEL_STATES = mapOf(
    "RO" to "11", "AC" to "12", "AM" to "13", "RR" to "14", "PA" to "15", "AP" to "16", "TO" to "17", "MA" to "21", "PI" to "22",
    "CE" to "23", "RN" to "24", "PB" to "25", "PE" to "26", "AL" to "27", "SE" to "28", "BA" to "29", "MG" to "31", "ES" to "32",
    "RJ" to "33", "SP" to "35", "PR" to "41", "SC" to "42", "RS" to "43", "MS" to "50", "MT" to "51", "GO" to "52", "DF" to "53",
)

/** The types of generation in the file of plants in operation, named as its dictionary names them. */
private val ANEEL_TYPES = mapOf(
    "UHE" to ("Usina Hidrelétrica" to "hydroelectric plants (UHE)"),
    "PCH" to ("Pequena Central Hidrelétrica" to "small hydroelectric plants (PCH)"),
    "CGH" to ("Central Geradora Hidrelétrica" to "hydroelectric plants of reduced capacity (CGH)"),
    "CGU" to ("Central Geradora Undi-elétrica" to "wave power plants (CGU)"),
    "EOL" to ("Central Geradora Eólica" to "wind power plants (EOL)"),
    "UFV" to ("Central Geradora Solar Fotovoltaica" to "solar photovoltaic plants (UFV)"),
    "UTE" to ("Usina Termelétrica" to "thermal plants (UTE), nuclear ones apart"),
    "UTN" to ("Usina Termonuclear" to "nuclear plants (UTN)"),
)

/**
 * One of the files: `;` between columns, CRLF after every line, numbers with a decimal comma and no thousands separator.
 * Some files quote every cell. No cell read has a `;` or a quote inside.
 */
internal class AneelFile(
    val slug: String,
    val charset: Charset,
    val header: List<String>,
    val valueColumn: String,
    /** The series a line states, or null if it names something we do not know. */
    val series: (cell: (String) -> String) -> String?,
    /** The column that names the series, for the warning about an unknown one. */
    val keyColumn: String?,
    /** The month a line states, or null if it is not readable. */
    val month: (cell: (String) -> String) -> YearMonth?,
    val first: YearMonth,
)

private fun yearAndMonth(cell: (String) -> String): YearMonth? {
    val year = cell("AnoReferencia").takeIf { Regex("""\d{4}""").matches(it) }?.toInt() ?: return null
    // The month is padded with a space on the right.
    val month = cell("MesReferencia").trim().toIntOrNull()?.takeIf { it in 1..12 } ?: return null
    return YearMonth.of(year, month)
}

private val STATE_FILE = AneelFile(
    "capacity-by-state", Charsets.ISO_8859_1,
    listOf("DatGeracaoConjuntoDados", "AnoReferencia", "MesReferencia", "NomUF", "SigUF", "MdaPotenciaInstaladakW"),
    "MdaPotenciaInstaladakW", { cell -> ANEEL_STATES[cell("SigUF")]?.let { "aneel-installed-capacity-uf$it" } }, "SigUF",
    ::yearAndMonth, YearMonth.of(2006, 12),
)

private val TYPE_FILE = AneelFile(
    "capacity-by-type", Charsets.ISO_8859_1,
    listOf("DatGeracaoConjuntoDados", "SigTipoGeracao", "QtdUsinasPeriodo", "MdaPotenciaInstaladaKW", "MesReferencia", "AnoReferencia"),
    "MdaPotenciaInstaladaKW", { cell -> cell("SigTipoGeracao").takeIf { it in ANEEL_TYPES }?.let { "aneel-installed-capacity-${it.lowercase()}" } },
    "SigTipoGeracao", ::yearAndMonth, YearMonth.of(2001, 12),
)

private const val FLAG_SERIES = "aneel-tariff-flag-charge"

private val FLAG_FILE = AneelFile(
    "tariff-flags", Charsets.UTF_8,
    listOf("DatGeracaoConjuntoDados", "DatCompetencia", "NomBandeiraAcionada", "VlrAdicionalBandeira"),
    "VlrAdicionalBandeira", { FLAG_SERIES }, null,
    { cell -> Regex("""(\d{4})-(\d{2})-01""").matchEntire(cell("DatCompetencia"))?.destructured?.let { (y, m) -> runCatching { YearMonth.of(y.toInt(), m.toInt()) }.getOrNull() } },
    YearMonth.of(2015, 1),
)

/**
 * Three small files of the ANEEL's catalogue. Each address names a resource by its identifier, which the catalogue keeps
 * when the file is replaced. Each file holds the whole history and is overwritten.
 */
internal fun aneel(
    byState: String = "$CATALOGUE/cec20fdd-97e4-40a8-870f-c63339f5d8b7/resource/6fbee0f8-2617-4879-a69a-6b7892f12dad/download/capacidade-instalada-geracao-uf.csv",
    byType: String = "$CATALOGUE/306a6fdb-beb9-4296-bf18-77fa0e076ef1/resource/e61fd029-5e78-43be-bed4-873b7b11f04c/download/empreendimento-operacao-historico.csv",
    flags: String = "$CATALOGUE/7f43a020-6dc5-44b8-80b4-d97eaa94436c/resource/0591b8f6-fe54-437b-b72b-1aa2efd46e42/download/bandeira-tarifaria-acionamento.csv",
): PortfolioPart {
    val names = STATES.toMap()
    fun distribution(dataset: Dataset, url: String) = Distribution("${dataset.id}-csv", dataset.id, "One CSV file with the whole history, overwritten", url)

    val stateSeries = ANEEL_STATES.values.map { code ->
        val name = names.getValue(code)
        Series(
            "aneel-installed-capacity-uf$code", code, "Installed electricity generation capacity, $name", "aneel-installed-capacity",
            CAPACITY_BY_STATE.id, Frequency.IRREGULAR, Transformation.NONE, KILOWATTS,
            listOf(Dimension.geography(GeographyScheme.STATE, code, name)),
        )
    }
    val typeSeries = ANEEL_TYPES.map { (sigla, type) ->
        Series(
            "aneel-installed-capacity-${sigla.lowercase()}", sigla, "Installed capacity of ${type.second} in operation, Brazil",
            "aneel-installed-capacity-by-type", CAPACITY_BY_TYPE.id, Frequency.IRREGULAR, Transformation.NONE, KILOWATTS,
            BRAZIL + Dimension("generation-type", "aneel-generation-type", sigla.lowercase(), type.first),
        )
    }
    val flagSeries = Series(
        FLAG_SERIES, "VlrAdicionalBandeira", "Additional charge of the electricity tariff flag in force, Brazil", "aneel-tariff-flag-charge",
        TARIFF_FLAGS.id, Frequency.MONTHLY, Transformation.NONE, BRL_PER_MEGAWATT_HOUR, BRAZIL,
    )

    fun service(
        dataset: Dataset, url: String, file: AneelFile, series: List<Series>, calendar: ObservationCalendar, publication: PublicationPolicy,
    ): Pair<Distribution, SourceService> {
        val distribution = distribution(dataset, url)
        val descriptors = series.map {
            SeriesDescriptor(
                it.id, distribution.id, calendar, publication, HistoricalCoverage(file.first.atDay(1)),
                RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
            )
        }
        return distribution to AneelService(dataset, distribution, descriptors, file)
    }

    // The reference months of capacity follow no pattern: Decembers until 2011, then mostly the ends of quarters.
    val unscheduled = Unscheduled(NoExpectation.IRREGULAR)
    val built = listOf(
        service(CAPACITY_BY_STATE, byState, STATE_FILE, stateSeries, IrregularPeriods, unscheduled),
        service(CAPACITY_BY_TYPE, byType, TYPE_FILE, typeSeries, IrregularPeriods, unscheduled),
        // A month is read once it has ended. The delay is our estimate.
        service(
            TARIFF_FLAGS, flags, FLAG_FILE, listOf(flagSeries), EveryMonths.MONTHLY,
            AfterPeriodEnds(Duration.ZERO, Duration.ofDays(10), KNOWLEDGE_ZONE),
        ),
    )
    return PortfolioPart(
        sources = listOf(ANEEL),
        datasets = listOf(CAPACITY_BY_STATE, CAPACITY_BY_TYPE, TARIFF_FLAGS),
        distributions = built.map { it.first },
        indicators = listOf(
            Indicator(
                "aneel-installed-capacity", "ANEEL_INSTALLED_CAPACITY", "Installed electricity generation capacity", ANEEL.id,
                "\"Potência instalada\" in kW of the plants in a state in a reference month: the nominal active power of their main " +
                    "generating units. The ANEEL says that a plant on the border of states is counted in the total of the state itself; " +
                    "from 2006 to mid-2014 the states add up to much more than the national figures by type",
            ),
            Indicator(
                "aneel-installed-capacity-by-type", "ANEEL_INSTALLED_CAPACITY_BY_TYPE", "Installed capacity in operation by type of plant", ANEEL.id,
                "\"Potência instalada\" in kW of the plants in commercial operation in a reference month, by type of generation. " +
                    "Types are by technology, not by fuel: thermal plants include those burning biomass",
            ),
            Indicator(
                "aneel-tariff-flag-charge", "ANEEL_TARIFF_FLAG_CHARGE", "Additional charge of the tariff flag in force", ANEEL.id,
                "\"Valor do acionamento\" of the tariff flag set for the month, in reais per MWh consumed. Zero under the green flag. " +
                    "The file of activations names no unit; the ANEEL's file of the charges states the same amounts in R$/MWh",
            ),
        ),
        series = stateSeries + typeSeries + flagSeries,
        services = built.map { it.second },
    )
}

/**
 * Reads one of the files. The header must be the one we know and the last line must be ended.
 *
 * - Values are read exactly as stated. `,00` is zero. An empty cell is no value.
 * - Nothing is summed: there is no total for Brazil from the file of states.
 * - A month that has not ended when the file was retrieved is left out, such as the flag of the current month.
 * - A series and month stated twice has no value. A state or type that we do not know is a warning, once for each.
 */
internal class AneelService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val file: AneelFile,
) : SourceService {
    override val interpreter = Interpreter("aneel-${file.slug}", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    private class Row(val line: Int, val value: String)

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val text = try {
            file.charset.newDecoder().decode(ByteBuffer.wrap(artifact.bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            return unusable("aneel.layout", artifact, "Not ${file.charset}")
        }
        fun cells(line: String) = line.split(";").map { it.removeSurrounding("\"") }
        val lines = text.removeSuffix("\r\n").split("\r\n")
        if (cells(lines.first()) != file.header) return unusable("aneel.layout", artifact, "Not the known columns")
        // Without the end of its last line, the last number may have been cut short.
        if (!text.endsWith("\r\n") || lines.size == 1) return unusable("aneel.layout", artifact, "The file is cut short")

        val today = artifact.retrieval.retrievedAt.atZone(KNOWLEDGE_ZONE).toLocalDate()
        val problems = mutableListOf<Finding>()
        val unknown = mutableSetOf<String>()
        val rows = linkedMapOf<Pair<String, YearMonth>, MutableList<Row>>()
        for (index in 1 until lines.size) {
            val line = index + 1
            val content = lines[index]
            val cells = cells(content)
            fun refuse(rule: String, message: String) {
                problems += problem("aneel.$rule", artifact, "$message: ${content.take(200)}", "line=$line")
            }
            if (cells.size != file.header.size) {
                refuse("columns", "Not ${file.header.size} columns")
                continue
            }
            val cell = { column: String -> cells[file.header.indexOf(column)] }
            val month = file.month(cell)?.takeIf { it >= file.first }
            if (month == null) {
                refuse("month", "No readable month from ${file.first} on")
                continue
            }
            val series = file.series(cell)
            if (series == null) {
                val name = cell(file.keyColumn!!)
                if (unknown.add(name)) {
                    problems += problem("aneel.unknown", artifact, "Unknown ${file.keyColumn} '$name'", "line=$line&column=${file.keyColumn}")
                        .copy(severity = Severity.WARNING)
                }
                continue
            }
            if (month.atEndOfMonth() >= today) continue
            rows.getOrPut(series to month) { mutableListOf() } += Row(line, cell(file.valueColumn))
        }

        val candidates = mutableListOf<ObservationCandidate>()
        for ((key, stated) in rows) {
            val (series, month) = key
            val row = stated.first()
            val locator = "line=${row.line}&column=${file.valueColumn}"
            fun refuse(rule: String, message: String) {
                problems += problem("aneel.$rule", artifact, message, locator, series, month.atDay(1))
            }
            if (stated.size > 1) {
                refuse("duplicate", "$month is stated on lines ${stated.joinToString { "${it.line}" }}")
                continue
            }
            if (row.value.isEmpty()) continue
            if (!NUMBER.matches(row.value)) {
                refuse("value", "No readable value: ${row.value.take(200)}")
                continue
            }
            candidates += ObservationCandidate(
                series, ReferencePeriod.month(month), BigDecimal(row.value.replace(',', '.')), ValueKind.OBSERVED,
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
        /** A decimal comma, possibly with nothing before it, and no sign. */
        val NUMBER = Regex("""\d+(,\d+)?|,\d+""")
    }
}
