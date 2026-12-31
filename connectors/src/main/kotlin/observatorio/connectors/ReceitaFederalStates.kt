package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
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

/** The licence is what the site's footer says of all its content. Neither the file nor its dictionary states one. */
private val RFB_BY_STATE = Dataset(
    "rfb-collection-by-state", "ARRECADACAO_RFB_UF", "Arrecadação das receitas federais por Unidade da Federação", RFB.id,
    "https://www.gov.br/receitafederal/pt-br/acesso-a-informacao/dados-abertos/receitadata/arrecadacao/arrecadacao-1", "CC BY-ND 3.0",
)

internal const val RFB_STATES_FILE = "https://www.gov.br/receitafederal/dados/arrecadacao-estado.csv"

private val REAIS = MeasurementUnit("brl", "Reais", "R$")

/** One column of the file, named by [column] as its header writes it. [from] is the first month it has values. */
internal class RfbStateTax(
    val key: String, val column: String, val title: String, val from: YearMonth = YearMonth.of(2000, 1), val note: String? = null,
    /** The last month with a value, for a column that the file no longer fills. */
    val through: YearMonth? = null,
) {
    fun seriesId(state: String) = "rfb-collection-state-$key-uf$state"
}

private val SPLIT_FROM = YearMonth.of(2004, 1)
private const val UNSPLIT = "Before 2004 the file does not split this contribution, and those columns are not read"

/**
 * The columns read, each as the file states it. The file has no total of any kind and none is computed, so IPI, income
 * tax, Cofins, PIS/Pasep and CSLL have only their parts.
 */
internal val RFB_STATE_TAXES = listOf(
    RfbStateTax("import-tax", "IMPOSTO SOBRE IMPORTAÇÃO", "Import tax", note = "For September 2024 the states together are far below the national workbook, and the export tax column far above it"),
    RfbStateTax("export-tax", "IMPOSTO SOBRE EXPORTAÇÃO", "Export tax", note = "For September 2024 the states together are far above the national workbook"),
    RfbStateTax("ipi-tobacco", "IPI - FUMO", "IPI: tobacco"),
    RfbStateTax("ipi-beverages", "IPI - BEBIDAS", "IPI: beverages"),
    RfbStateTax("ipi-vehicles", "IPI - AUTOMÓVEIS", "IPI: motor vehicles"),
    RfbStateTax("ipi-imports", "IPI - VINCULADO À IMPORTACAO", "IPI: on imports"),
    RfbStateTax("ipi-other", "IPI - OUTROS", "IPI: other products (not tobacco, beverages, vehicles or imports)"),
    RfbStateTax("irpf", "IRPF", "Income tax: individuals"),
    RfbStateTax("irpj-financial", "IRPJ - ENTIDADES FINANCEIRAS", "Income tax: financial companies"),
    RfbStateTax("irpj-other", "IRPJ - DEMAIS EMPRESAS", "Income tax: other companies"),
    RfbStateTax("irrf-labour", "IRRF - RENDIMENTOS DO TRABALHO", "Income tax withheld at source: labour income"),
    RfbStateTax("irrf-capital", "IRRF - RENDIMENTOS DO CAPITAL", "Income tax withheld at source: capital income"),
    RfbStateTax("irrf-remittances", "IRRF - REMESSAS P/ EXTERIOR", "Income tax withheld at source: remittances abroad"),
    RfbStateTax("irrf-other", "IRRF - OUTROS RENDIMENTOS", "Income tax withheld at source: other income"),
    RfbStateTax("iof", "IMPOSTO S/ OPERAÇÕES FINANCEIRAS", "IOF (tax on financial operations)"),
    RfbStateTax("itr", "IMPOSTO TERRITORIAL RURAL", "ITR (rural land tax)"),
    RfbStateTax(
        "cpmf", "CPMF", "CPMF (levy on financial transactions)",
        note = "The file fills this column until April 2012 and leaves it empty afterwards", through = YearMonth.of(2012, 4),
    ),
    RfbStateTax("cofins-financial", "COFINS - FINANCEIRAS", "Cofins: financial companies", SPLIT_FROM, UNSPLIT),
    RfbStateTax("cofins-other", "COFINS - DEMAIS", "Cofins: other companies", SPLIT_FROM, UNSPLIT),
    RfbStateTax("pis-pasep-financial", "CONTRIBUIÇÃO PARA O PIS/PASEP - FINANCEIRAS", "PIS/Pasep: financial companies", SPLIT_FROM, UNSPLIT),
    RfbStateTax("pis-pasep-other", "CONTRIBUIÇÃO PARA O PIS/PASEP - DEMAIS", "PIS/Pasep: other companies", SPLIT_FROM, UNSPLIT),
    RfbStateTax("csll-financial", "CSLL - FINANCEIRAS", "CSLL: financial companies", SPLIT_FROM, UNSPLIT),
    RfbStateTax("csll-other", "CSLL - DEMAIS", "CSLL: other companies", SPLIT_FROM, UNSPLIT),
    RfbStateTax("cide-fuels", "CIDE-COMBUSTÍVEIS", "CIDE on fuels", YearMonth.of(2005, 1)),
    RfbStateTax(
        "social-security", "RECEITA PREVIDENCIÁRIA", "Social security revenue", YearMonth.of(2017, 1),
        "The file states it in this column in January 2017 and from April 2017 on. February, March and the earlier years are split in other columns, which are not read",
    ),
)

/** The IBGE code of each state by its two letters, as files usually write it. */
internal val UF_CODES = mapOf(
    "RO" to "11", "AC" to "12", "AM" to "13", "RR" to "14", "PA" to "15", "AP" to "16", "TO" to "17", "MA" to "21", "PI" to "22",
    "CE" to "23", "RN" to "24", "PB" to "25", "PE" to "26", "AL" to "27", "SE" to "28", "BA" to "29", "MG" to "31", "ES" to "32",
    "RJ" to "33", "SP" to "35", "PR" to "41", "SC" to "42", "RS" to "43", "MS" to "50", "MT" to "51", "GO" to "52", "DF" to "53",
)

internal fun receitaFederalStates(url: String = RFB_STATES_FILE): PortfolioPart {
    val distribution = Distribution("rfb-collection-by-state-csv", RFB_BY_STATE.id, "One CSV with a line per month and state since 2000, rewritten as months are released", url)
    val names = STATES.toMap()
    val series = RFB_STATE_TAXES.flatMap { tax ->
        UF_CODES.values.map { state ->
            val name = names.getValue(state)
            tax to Series(
                tax.seriesId(state), "${tax.key}/$state", "Federal collection by state: ${tax.title}, $name", "federal-collection-by-state-${tax.key}",
                RFB_BY_STATE.id, Frequency.MONTHLY, Transformation.NONE, REAIS, listOf(Dimension.geography(GeographyScheme.STATE, state, name)),
            )
        }
    }
    // The dictionary says a month follows the RFB's release of it, which comes in the second half of the next month. Our estimate.
    val descriptors = series.map { (tax, it) ->
        SeriesDescriptor(
            it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(15), Duration.ofDays(75), KNOWLEDGE_ZONE),
            HistoricalCoverage(tax.from.atDay(1), tax.through?.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
        )
    }
    return PortfolioPart(
        datasets = listOf(RFB_BY_STATE),
        distributions = listOf(distribution),
        indicators = RFB_STATE_TAXES.map {
            Indicator(
                "federal-collection-by-state-${it.key}", "RFB_UF_${it.key.uppercase().replace('-', '_')}", "Arrecadação por UF: ${it.column}", RFB.id,
                listOfNotNull(
                    "${it.title}. Federal collection by state in reais at current prices, column \"${it.column}\" of the RFB's open data",
                    "Collection is attributed to the taxpayer's fiscal domicile, so what a large company pays centrally counts in the state of its " +
                        "headquarters, not where the activity was. The file's dictionary does not say this, nor whether refunds are deducted",
                    it.note,
                ).joinToString(". "),
            )
        },
        series = series.map { it.second },
        services = listOf(RfbStateService(RFB_BY_STATE, distribution, descriptors)),
    )
}

/**
 * The RFB's collection by state: Windows-1252, separated by semicolons, in reais, a line per month and state.
 *
 * The file writes numbers in three ways, and a value is read only when it can mean one thing:
 * - a decimal comma, `4458141,297`, which is nearly every line;
 * - dots between thousands, `2.961.876.094`, with or without a decimal comma: June 2023 and one line of May 2024;
 * - commas between thousands, `47,953,915`: many lines of 2001 and all of 2002. A number with two or more of them is
 *   read. The other cells of such a line are not, apart from a plain `0`: `216,648` could be either, and cells like
 *   `488,14` show that trailing zeros were lost on the way, so `553` could be 553 or 553,000.
 *
 * An empty cell is no value. A zero and a negative number are values. A month that had not ended when the file was
 * fetched is left out.
 */
internal class RfbStateService(dataset: Dataset, private val distribution: Distribution, series: List<SeriesDescriptor>) : SourceService {
    override val interpreter = Interpreter("rfb-collection-by-state", "3")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    /** One group whatever is asked: the file cannot be had in parts. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI(distribution.url)))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun refused(message: String) = Interpretation(emptyList(), emptyList(), listOf(problem("rfb-collection-state.layout", artifact, message)))
        val lines = artifact.bytes.toString(charset("windows-1252")).split('\n').map { it.removeSuffix("\r") }
        val header = lines.first().split(';').map { it.trim() }
        if (header.take(3) != listOf("Ano", "Mês", "UF")) return refused("The first line is not the header of the file")
        val columns = RFB_STATE_TAXES.associateWith { tax ->
            header.indices.singleOrNull { header[it] == tax.column } ?: return refused("No column '${tax.column}', or more than one")
        }
        val running = YearMonth.from(artifact.retrieval.retrievedAt.atZone(KNOWLEDGE_ZONE))

        val problems = mutableListOf<Finding>()
        val rows = linkedMapOf<Pair<String, YearMonth>, MutableList<Pair<Int, List<String>>>>()
        for ((index, line) in lines.withIndex().drop(1)) {
            if (line.isBlank()) continue
            val number = index + 1
            val cells = line.split(';')
            val year = cells.getOrNull(0)?.toIntOrNull()?.takeIf { it in 2000..2100 }
            val month = MONTH_NAMES.indexOf(cells.getOrNull(1))
            val state = UF_CODES[cells.getOrNull(2)]
            if (cells.size != header.size || year == null || month < 0 || state == null) {
                problems += problem("rfb-collection-state.line", artifact, "Not a line of a month and a state with ${header.size} fields", "line $number")
                continue
            }
            val period = YearMonth.of(year, month + 1)
            if (period < running) rows.getOrPut(state to period) { mutableListOf() } += number to cells
        }

        val candidates = mutableListOf<ObservationCandidate>()
        val months = mutableMapOf<String, MutableList<YearMonth>>()
        val ambiguous = sortedMapOf<Int, MutableList<String>>()
        val unread = mutableMapOf<String, MutableSet<YearMonth>>()
        for ((key, stated) in rows) {
            val (state, period) = key
            val (number, cells) = stated.first()
            if (stated.size > 1) {
                problems += problem("rfb-collection-state.duplicate", artifact, "$period of state $state is on lines ${stated.joinToString { "${it.first}" }}", "line $number", period = period.atDay(1))
                continue
            }
            val commaThousands = cells.drop(3).any(COMMA_THOUSANDS::matches)
            for ((tax, column) in columns) {
                val written = cells[column].trim()
                if (written.isEmpty()) continue
                val series = tax.seriesId(state)
                val locator = "line $number, column ${tax.column}"
                val plain = when {
                    commaThousands -> when {
                        COMMA_THOUSANDS.matches(written) -> written.replace(",", "")
                        written == "0" -> written
                        DECIMAL.matches(written) -> null.also { ambiguous.getOrPut(period.year) { mutableListOf() } += locator; unread.getOrPut(series) { mutableSetOf() } += period }
                        else -> ""
                    }
                    EITHER.matches(written) -> null.also { ambiguous.getOrPut(period.year) { mutableListOf() } += locator; unread.getOrPut(series) { mutableSetOf() } += period }
                    DECIMAL.matches(written) -> written.replace(',', '.')
                    DOT_THOUSANDS.matches(written) -> written.replace(".", "").replace(',', '.')
                    else -> ""
                } ?: continue
                if (plain.isEmpty()) {
                    problems += problem("rfb-collection-state.value", artifact, "Not a number as the file writes them: '$written'", locator, series, period.atDay(1))
                    continue
                }
                months.getOrPut(series) { mutableListOf() } += period
                candidates += ObservationCandidate(
                    series, ReferencePeriod.month(period), BigDecimal(plain), ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                )
            }
        }
        // One finding a year: the cells are thousands, and each has the same reason.
        for ((year, places) in ambiguous) {
            problems += Finding(
                "rfb-collection-state.ambiguous", QualityDimension.COMPLETENESS, Severity.WARNING, artifact.retrieval.datasetId,
                "${places.size} cells of $year are not read: the file's thousands and decimal marks leave more than one reading", null,
                LocalDate.of(year, 1, 1), places.take(5).map { ArtifactPointer(artifact.retrieval.id, it) },
            )
        }
        // A cell that is stated but not read is not covered: the month is not absent at the source, we do not know it.
        val covers = months.flatMap { (series, read) ->
            val first = read.min()
            val last = read.max()
            val gaps = unread[series].orEmpty().filter { it > first && it < last }.sorted()
            (listOf(first.minusMonths(1)) + gaps).zip(gaps + last.plusMonths(1))
                .filter { (before, after) -> before.plusMonths(1) < after }
                .map { (before, after) -> StatedCoverage(series, before.plusMonths(1).atDay(1), after.minusMonths(1).atDay(1)) }
        }
        return Interpretation(candidates, covers, problems)
    }

    private companion object {
        val MONTH_NAMES = listOf("Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho", "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro")
        val DECIMAL = Regex("""-?\d+(,\d+)?""")
        val DOT_THOUSANDS = Regex("""-?\d{1,3}(\.\d{3})+(,\d+)?""")
        val COMMA_THOUSANDS = Regex("""-?\d{1,3}(,\d{3}){2,}""")

        /** A comma before exactly three digits, after a number that could be a group of thousands. */
        val EITHER = Regex("""-?[1-9]\d{0,2},\d{3}""")
    }
}
