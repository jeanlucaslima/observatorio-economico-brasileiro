package observatorio.connectors

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.util.zip.ZipInputStream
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

internal val MPS = Source("mps", "MPS", "Ministério da Previdência Social", "https://www.gov.br/previdencia")

/** The licence is the one the footer of the site states. It allows no derived works, so republishing needs a decision. */
internal val AEPS = Dataset(
    "mps-aeps", "AEPS", "Anuário Estatístico da Previdência Social: tabelas", MPS.id,
    "https://www.gov.br/previdencia/pt-br/assuntos/previdencia-social/Dados-estatisticos-previdencia-social-e-inss/anuarios-da-previdencia-social",
    "CC BY-ND 3.0",
)

private val AEPS_ARCHIVES = Distribution("mps-aeps-tables", AEPS.id, "The zip of spreadsheets of each yearbook that the page links", AEPS.url)

internal val BENEFITS = MeasurementUnit("benefits", "Benefits", "benefits")

/** The first yearbook read. Older zips are on the page, but were not examined. */
private const val AEPS_FIRST_YEAR = 2018

private const val EMITTED = "Benefits active in the register for which a payment credit was sent to the paying banks, for the month the benefit refers to"
private const val GRANTED = "Benefits whose request was approved and released for payment, by the month of the decision (DDB)"
private const val NO_SPECIES_16 = "Without species 16 (Auxílio da União)"

/**
 * One of the four things measured. [byGroup] is the table of the groups of benefits and [byState] that of the states,
 * whose file names end in [groupFile] and [stateFile]. [header] is what row 4 says over the months.
 */
internal class AepsMeasure(
    val slug: String, val title: String, val unit: MeasurementUnit, val byGroup: String, val groupFile: String,
    val byState: String, val stateFile: String, val header: String, val subject: String, val description: String,
) {
    val whole get() = unit == BENEFITS
}

private val BENEFITS_EMITTED = "Quantidade mensal de benefícios emitidos"
private val VALUE_EMITTED = "Valor mensal de benefícios emitidos"
private val BENEFITS_GRANTED = "Quantidade mensal de benefícios concedidos"
private val VALUE_GRANTED = "Valor mensal de benefícios concedidos"

internal val AEPS_MEASURES = listOf(
    AepsMeasure(
        "emitted-count", "Benefits in payment in the month (emitidos), number", BENEFITS, "B.7", "SB07", "B.16", "SB16", "QUANTIDADE MENSAL DE BENEFÍCIOS EMITIDOS",
        BENEFITS_EMITTED, "$EMITTED. A position of each month, not a flow: months must not be added. Counts include maintenance payments (pensões alimentícias) and each share of a split survivor pension. $NO_SPECIES_16",
    ),
    AepsMeasure(
        "emitted-value", "Benefits in payment in the month (emitidos), value paid", Units.brlThousand, "B.8", "SB08", "B.17", "SB17", "VALOR MENSAL DE BENEFÍCIOS EMITIDOS (R$ Mil)",
        VALUE_EMITTED, "$EMITTED. Net value: the benefit and its complements less discounts, payroll loans among them, in current reais. " +
            "Months that carry the annual thirteenth payment are much higher: August and November in 2018 and 2019, April and May in " +
            "2020, 2022, 2024 and 2025, May and June in 2021 and 2023, as the figures show (the yearbook's note names only August and November). $NO_SPECIES_16",
    ),
    AepsMeasure(
        "granted-count", "Benefits granted (concedidos), number", BENEFITS, "A.8", "SA08", "A.16", "SA16", "QUANTIDADE MENSAL DE BENEFÍCIOS CONCEDIDOS",
        BENEFITS_GRANTED, "$GRANTED. By state, the state is the one the yearbook books the grant in, which is not shown to be where the person lives: the Federal District has about 1% of the benefits in payment and, from 2019, 12% to 16% of the grants. Counts leave out maintenance payments and the shares of a split survivor pension. $NO_SPECIES_16",
    ),
    AepsMeasure(
        "granted-value", "Benefits granted (concedidos), initial monthly value", Units.brlThousand, "A.9", "SA09", "A.17", "SA17",
        "VALOR MENSAL DE BENEFÍCIOS CONCEDIDOS (R$ Mil)", VALUE_GRANTED,
        "$GRANTED. The initial monthly income (RMI) of the benefits granted, without complements, discounts or arrears, in current reais. " +
            "It is not what was paid in the month. $NO_SPECIES_16",
    ),
)

/** [row] is the row of the tables by group, counted from the sheet's first. [path] is the source's own labels down to it. */
internal class AepsKind(val slug: String, val row: Int, val path: String, val title: String)

internal val AEPS_KINDS = listOf(
    AepsKind("total", 6, "TOTAL", "all benefits, with the federal government's special charges (EPU)"),
    AepsKind("rgps", 7, "BENEFÍCIOS DO RGPS", "benefits of the general social security scheme (RGPS)"),
    AepsKind("previdenciary", 8, "BENEFÍCIOS DO RGPS/Previdenciários", "RGPS benefits not caused by work accidents (previdenciários)"),
    AepsKind("retirements", 9, "Previdenciários/Aposentadorias", "retirements, without those caused by work accidents"),
    AepsKind("survivor-pensions", 13, "Previdenciários/Pensão por Morte", "survivor pensions, without those caused by work accidents"),
    AepsKind("allowances", 14, "Previdenciários/Auxílios", "sickness, imprisonment and accident allowances (auxílios previdenciários)"),
    AepsKind("maternity", 18, "Previdenciários/Salário-Maternidade", "maternity pay, only that which the social security itself pays"),
    AepsKind("work-accident", 23, "BENEFÍCIOS DO RGPS/Acidentários", "benefits caused by work accidents (acidentários)"),
    AepsKind("assistance", 30, "BENEFÍCIOS ASSISTENCIAIS", "assistance benefits"),
    AepsKind("amparos", 31, "BENEFÍCIOS ASSISTENCIAIS/Amparos Assistenciais", "amparos assistenciais (the BPC of the LOAS)"),
    AepsKind("amparos-disability", 32, "Amparos Assistenciais/Portador de Deficiência", "amparos assistenciais to people with disabilities"),
    AepsKind("amparos-elderly", 33, "Amparos Assistenciais/Idoso", "amparos assistenciais to the elderly"),
)

/** Column A of the tables by group, from row 6, without footnote marks. The same in every yearbook from 2018 to 2025. */
internal val AEPS_GROUP_LABELS = listOf(
    "TOTAL", "BENEFÍCIOS DO RGPS", "Previdenciários", "Aposentadorias", "Tempo de Contribuição", "Idade", "Invalidez", "Pensão por Morte",
    "Auxílios", "Doença", "Reclusão", "Acidente", "Salário-Maternidade", "Outros", "Salário-Família", "Abono de Permanência", "Vantagem de Servidor",
    "Acidentários", "Aposentadoria por Invalidez", "Pensão por Morte", "Auxílios", "Doença", "Acidente", "Suplementar", "BENEFÍCIOS ASSISTENCIAIS",
    "Amparos Assistenciais", "Portador de Deficiência", "Idoso", "Pensão Mensal Vitalícia", "Rendas Mensais Vitalícias", "Invalidez", "Idade",
    "ENCARGOS PREV. UNIÃO - EPU",
)

/** Column A of the tables by state, from row 6: Brazil, then each region followed by its states. */
internal val AEPS_PLACE_LABELS: List<String> = STATES.toMap().let { names ->
    listOf("BRASIL") + listOf("1" to "NORTE", "2" to "NORDESTE", "3" to "SUDESTE", "4" to "SUL", "5" to "CENTRO-OESTE").flatMap { (region, label) ->
        listOf(label) + names.keys.filter { it.startsWith(region) }.sorted().map { names.getValue(it) }
    }
}

private fun seriesId(measure: AepsMeasure, kind: AepsKind, state: String? = null) =
    "mps-benefits-${measure.slug}-${kind.slug}" + state?.let { "-uf$it" }.orEmpty()

/** The monthly tables of the social security yearbook: benefits paid out and granted, by group for Brazil and in total by state. */
internal fun previdencia(page: String = AEPS.url!!): PortfolioPart {
    fun series(measure: AepsMeasure, kind: AepsKind, state: Pair<String, String>?) = Series(
        seriesId(measure, kind, state?.first),
        if (state == null) "${measure.byGroup}/${kind.path}" else "${measure.byState}/${state.first}",
        "${measure.title}: ${kind.title}, ${state?.second ?: "Brazil"}", "mps-benefits-${measure.slug}-${kind.slug}", AEPS.id,
        Frequency.MONTHLY, Transformation.NONE, measure.unit,
        if (state == null) BRAZIL else listOf(Dimension.geography(GeographyScheme.STATE, state.first, state.second)),
    )
    val series = AEPS_MEASURES.flatMap { measure ->
        AEPS_KINDS.map { series(measure, it, null) } + STATES.map { series(measure, AEPS_KINDS.first(), it) }
    }
    // A year's months come all at once, in the yearbook of the next year. Zips were seen dated May to December of it,
    // or later where a file was made again.
    val descriptors = series.map {
        SeriesDescriptor(
            it.id, AEPS_ARCHIVES.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(120), Duration.ofDays(720), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(AEPS_FIRST_YEAR, 1, 1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    return PortfolioPart(
        sources = listOf(MPS),
        datasets = listOf(AEPS),
        distributions = listOf(AEPS_ARCHIVES),
        indicators = AEPS_MEASURES.flatMap { measure ->
            AEPS_KINDS.map { kind ->
                val id = "mps-benefits-${measure.slug}-${kind.slug}"
                Indicator(id, id.uppercase().replace('-', '_'), "${measure.title}: ${kind.title}", MPS.id, "${measure.description}. Covers ${kind.title}")
            }
        },
        series = series,
        services = listOf(PrevidenciaService(descriptors, URI(page))),
        // A yearbook comes out once a year: nine zips each night would tell nothing new.
        onRequest = true,
    )
}

/**
 * The spreadsheets of the Anuário Estatístico da Previdência Social.
 *
 * - The page links one zip for each yearbook. It is asked first, and every zip from 2018 on is a follow-up.
 * - Each table is a workbook of its own inside the zip, told by the end of its name, with January to June on the first
 *   sheet and July to December on the second. The year is the one the title states.
 * - A table is read only if its title, unit, months and every label of column A are those we know.
 * - Brazil comes from the table by group. The line for Brazil of the table by state is not read: in the yearbook of
 *   2019 it differs from the other in four months of the benefits granted. Nor are the regions. Nothing is summed here.
 * - A dash is a value the table does not give, not a zero.
 */
internal class PrevidenciaService(series: List<SeriesDescriptor>, private val page: URI) : SourceService {
    override val interpreter = Interpreter("mps-aeps", "1")
    override val datasets = listOf(DatasetDescriptor(AEPS, listOf(DistributionDescriptor(AEPS_ARCHIVES)), series))
    private val seriesIds = series.map { it.seriesId }

    /** One group whatever is asked: only the page says which yearbooks there are. */
    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(AEPS_ARCHIVES.id, page))))

    override fun followUps(artifact: Artifact) = if (isPage(artifact)) archives(artifact).map { SourceRequest(AEPS_ARCHIVES.id, it) } else emptyList()

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val (pages, zips) = artifacts.partition(::isPage)
        if (zips.isEmpty()) {
            return Interpretation(emptyList(), emptyList(), listOf(problem("mps-aeps.page", pages.first(), "The page links no zip of a yearbook we read")))
        }
        val candidates = mutableListOf<ObservationCandidate>()
        val covers = mutableListOf<StatedCoverage>()
        val problems = mutableListOf<Finding>()
        for (zip in zips) {
            val books = try {
                books(zip.bytes)
            } catch (e: IOException) {
                problems += problem("mps-aeps.zip", zip, "Not a zip we can read: ${e.message}")
                continue
            } catch (e: IllegalArgumentException) {
                problems += problem("mps-aeps.zip", zip, "Not a zip we can read: ${e.message}")
                continue
            }
            for (measure in AEPS_MEASURES) {
                for (states in listOf(false, true)) {
                    val suffix = if (states) measure.stateFile else measure.groupFile
                    val table = try {
                        val (name, bytes) = requireNotNull(books[suffix]) { "no table $suffix in the zip" }
                        table(zip, name, bytes, measure, states)
                    } catch (e: IllegalArgumentException) {
                        problems += problem("mps-aeps.layout", zip, "Not a table we know ($suffix): ${e.message}")
                        continue
                    }
                    if (states) {
                        STATES.forEach { (code, name) ->
                            read(table, AEPS_PLACE_LABELS.indexOf(name) + FIRST_ROW, seriesId(measure, AEPS_KINDS.first(), code), measure, candidates, covers, problems)
                        }
                    } else {
                        AEPS_KINDS.forEach { read(table, it.row, seriesId(measure, it), measure, candidates, covers, problems) }
                    }
                }
            }
        }
        return Interpretation(candidates, covers.distinct(), problems)
    }

    private class Table(val artifact: Artifact, val file: String, val year: Int, val halves: List<Sheet>)

    /** The workbooks of the eight tables, by the end of their name, such as `SB07`. */
    private fun books(bytes: ByteArray): Map<String, Pair<String, ByteArray>> {
        val books = mutableMapOf<String, Pair<String, ByteArray>>()
        var entries = 0
        // Names of older zips are not UTF-8. Only their ASCII end is looked at, and any byte is a Latin-1 letter.
        ZipInputStream(ByteArrayInputStream(bytes), Charsets.ISO_8859_1).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= MAX_ENTRIES) { "more than $MAX_ENTRIES entries" }
                val name = entry.name.substringAfterLast('/')
                val match = BOOK.matchEntire(name) ?: continue
                val suffix = (match.groupValues[1] + match.groupValues[2]).uppercase()
                val content = zip.readNBytes(MAX_BOOK)
                require(zip.read() < 0) { "$name unzips to more than $MAX_BOOK bytes" }
                require(books.put(suffix, name to content) == null) { "two tables $suffix" }
            }
        }
        require(entries > 0) { "no entry" }
        return books
    }

    /** @throws IllegalArgumentException if it is not laid out as we know, or its year had not ended. */
    private fun table(artifact: Artifact, file: String, bytes: ByteArray, measure: AepsMeasure, states: Boolean): Table {
        val halves = Xlsx.read(bytes).sheets
        require(halves.size == 2) { "$file has ${halves.size} sheets, not 2" }
        val number = if (states) measure.byState else measure.byGroup
        val grouping = if (states) "segundo as Grandes Regiões e Unidades da Federação" else "segundo os grupos de espécies"
        val title = "$number - ${measure.subject}, $grouping - "
        val labels = if (states) AEPS_PLACE_LABELS else AEPS_GROUP_LABELS
        val first = if (states) "GRANDES REGIÕES E UNIDADES DA FEDERAÇÃO" else "GRUPOS DE ESPÉCIES"
        val years = halves.mapIndexed { half, sheet ->
            val stated = sheet.text(2, 1)
            val year = requireNotNull(stated.takeIf { it.startsWith(title) }?.removePrefix(title)?.toIntOrNull()) { "$file ${sheet.name} is titled '$stated'" }
            require(sheet.text(4, 1) == first && sheet.text(4, 2) == measure.header) { "$file ${sheet.name} row 4 is '${sheet.text(4, 1)}', '${sheet.text(4, 2)}'" }
            val months = (2..7).map { sheet.text(5, it) }
            require(months == MONTHS.subList(half * 6, half * 6 + 6)) { "$file ${sheet.name} has months $months" }
            val beyond = sheet.rows.filter { it.index >= 4 }.flatMap { it.cells }.filter { it.column > 7 }
            require(beyond.isEmpty()) { "$file ${sheet.name} has cells beyond column G: ${beyond.first().ref}" }
            val found = labels.indices.map { sheet.text(FIRST_ROW + it, 1) }
            require(found == labels) {
                val at = labels.indices.first { found[it] != labels[it] }
                "$file ${sheet.name} A${FIRST_ROW + at} is '${found[at]}', not '${labels[at]}'"
            }
            year
        }
        val year = requireNotNull(years.distinct().singleOrNull()) { "$file states two years: $years" }
        require(year in AEPS_FIRST_YEAR..2999 && LocalDate.of(year, 12, 31) < LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)) {
            "$file states $year, which had not ended when it was read, or is before $AEPS_FIRST_YEAR"
        }
        return Table(artifact, file, year, halves)
    }

    /** A cell's text on one line, without footnote marks such as `(1)`. Empty if it holds no text. */
    private fun Sheet.text(row: Int, column: Int) =
        (this[row, column] as? Cell.Text)?.value?.replace(FOOTNOTE, "")?.replace(SPACES, " ")?.trim().orEmpty()

    private fun read(
        table: Table, row: Int, series: String, measure: AepsMeasure,
        candidates: MutableList<ObservationCandidate>, covers: MutableList<StatedCoverage>, problems: MutableList<Finding>,
    ) {
        covers += StatedCoverage(series, LocalDate.of(table.year, 1, 1), LocalDate.of(table.year, 12, 1))
        for (month in 1..12) {
            val sheet = table.halves[(month - 1) / 6]
            val column = 2 + (month - 1) % 6
            val period = YearMonth.of(table.year, month)
            val locator = "${table.file}!${sheet.name}!${Position(row, column)}"
            val cell = sheet[row, column]
            val value = (cell as? Cell.Number)?.value?.takeIf { !cell.isDate && it.signum() >= 0 && (!measure.whole || it.stripTrailingZeros().scale() <= 0) }
            if (value == null && (cell as? Cell.Text)?.value?.trim() != DASH) {
                problems += problem("mps-aeps.value", table.artifact, "Not a value in $period: $cell", locator, series, period.atDay(1))
                continue
            }
            candidates += ObservationCandidate(
                series, ReferencePeriod.month(period), value, if (value == null) ValueKind.MISSING else ValueKind.OBSERVED,
                listOf(Evidence(table.artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
            )
        }
    }

    private fun isPage(artifact: Artifact) = artifact.retrieval.requestUrl == page.toString()

    /** The zips of spreadsheets that [artifact] links, told by the file name, which states the year. */
    private fun archives(artifact: Artifact): List<URI> = LINK.findAll(artifact.text())
        .map { it.groupValues[1] }
        .filter { address ->
            val name = address.substringAfterLast('/').lowercase()
            val year = ARCHIVE.matchEntire(name)?.groupValues?.get(1)?.toInt()
            // The same names also carry HTML tables and a historical supplement.
            year != null && year >= AEPS_FIRST_YEAR && "html" !in name && "sup" !in name
        }
        .mapNotNull { runCatching { page.resolve(URI(it)) }.getOrNull() }
        .filter { it.scheme == page.scheme && it.host == page.host }
        .distinct().toList()

    private companion object {
        const val FIRST_ROW = 6
        const val DASH = "-"
        const val MAX_ENTRIES = 5_000
        const val MAX_BOOK = 4 shl 20
        val BOOK = Regex("""\d\d(S[AB])_?(07|08|09|16|17)\.xlsx""", RegexOption.IGNORE_CASE)
        val LINK = Regex("""<a\b[^>]*?\shref="([^"]+\.zip)"""", RegexOption.IGNORE_CASE)
        val ARCHIVE = Regex("""aeps[-_]?(20\d\d)(\D.*)?\.zip""")
        val FOOTNOTE = Regex("""\(\d\)""")
        val SPACES = Regex("""\s+""")
        val MONTHS = listOf("Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho", "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro")
    }
}
