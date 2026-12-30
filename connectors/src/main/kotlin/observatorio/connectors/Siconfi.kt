package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration
import java.time.LocalDate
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
import observatorio.source.CalendarSlice
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.ObservationCalendar
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/** We did not find a statement of the data's licence. */
internal val SICONFI_DCA = Dataset(
    "stn-siconfi-dca", "DCA", "Siconfi: Declaração de Contas Anuais dos estados e do Distrito Federal", STN.id, "https://siconfi.tesouro.gov.br",
)

/** The first year the API serves: 2012 is empty. */
private const val FIRST_YEAR = 2013

/** From 2018 on, accounts follow another classification of revenue. */
private const val NEW_CLASSIFICATION = 2018

/**
 * Which annex and column hold a statement. For 2013 the annexes have no `DCA-` in front, and revenue has another column:
 * it is the gross one too, because the deductions stand apart and, in Acre, are the same share of ICMS as in 2014.
 */
internal enum class DcaStatement(val annex: String, val label: String, val columns: Set<Pair<String, String>>) {
    REVENUE("I-C", "gross revenue realised", setOf("Anexo I-C" to "Receitas Realizadas", "DCA-Anexo I-C" to "Receitas Brutas Realizadas")),

    /** Committed, not liquidated or paid: by Law 4,320/1964, article 35, a year's expenditure is what was committed in it. */
    EXPENDITURE("I-D", "committed expenditure", setOf("Anexo I-D" to "Despesas Empenhadas", "DCA-Anexo I-D" to "Despesas Empenhadas")),
}

/** One figure of a statement: where it stands, as annex to column, and every spelling of its account, as code to name. */
internal interface SiconfiLine {
    val name: String
    val columns: Set<Pair<String, String>>
    val accounts: List<Pair<String, String>>
    val years: IntRange

    fun series(state: String): String
}

/** The API's `id_ente` of the Union, the federal government: not a geography code. */
internal const val SICONFI_UNION_ID = "1"

/** How a series ID names who declared: a state by its two digits, a municipality by its seven, and the Union by name. */
internal fun siconfiPlace(code: String) = when {
    code == SICONFI_UNION_ID -> "union"
    code.length == 2 -> "uf$code"
    else -> "mun$code"
}

/** A line of the accounts. */
internal class DcaLine(
    val slug: String, val statement: DcaStatement, override val name: String, val title: String, override val accounts: List<Pair<String, String>>,
    override val years: IntRange = FIRST_YEAR..Int.MAX_VALUE,
) : SiconfiLine {
    override val columns get() = statement.columns

    override fun series(state: String) = "stn-siconfi-dca-$slug-${siconfiPlace(state)}"
}

/** Codes got shorter in 2018, for example from `1.0.0.0.00.00.00` to `1.0.0.0.00.0.0`. The name did not change. */
private fun revenue(slug: String, code: String, name: String, title: String) =
    DcaLine(slug, DcaStatement.REVENUE, name, title, listOf(".00.00.00", ".00.0.0").map { "RO$code$it" to "$code$it - $name" })

/** The code stayed. Its repetition in the name got shorter in 2018. */
private fun expenditure(slug: String, category: String, name: String, title: String) =
    DcaLine(slug, DcaStatement.EXPENDITURE, name, title, listOf(".00.00.00.00", ".00.00.00").map { "DO$category.00.00.00.00" to "$category$it - $name" })

/**
 * A line whose content changed with the classification of 2018, so each side of it is a series of its own.
 *
 * - Fines, interest and tax debt had accounts under `1.9` until 2017. Those are gone from 2018 on. São Paulo's added to
 *   2.9 billion reais for ICMS and IPVA in 2015.
 * - São Paulo has income tax withheld under taxes from 2018 on, 8.3 billion that year, and had none there in 2017, while its
 *   "other transfers from the Union" were 7.4 billion. So transfers are not comparable either.
 */
internal fun reclassified(
    slug: String, name: String, title: String, before: Pair<String, String>, after: List<Pair<String, String>>, note: String = "",
    /** The first year of the new classification: the Union took it up before the states did. */
    since: Int = NEW_CLASSIFICATION,
) = listOf(
    DcaLine("$slug-$FIRST_YEAR-${since - 1}", DcaStatement.REVENUE, name, "$title (classification until ${since - 1})", listOf(before), FIRST_YEAR until since),
    DcaLine(slug, DcaStatement.REVENUE, name, "$title$note (classification from $since)", after, since..Int.MAX_VALUE),
)

/** A tax's account moved in 2022 and kept its name. Between 2018 and 2020 no dash stood between code and name. */
internal fun tax(name: String, until2021: String, from2022: String) =
    listOf("RO$until2021" to "$until2021 $name", "RO$until2021" to "$until2021 - $name", "RO$from2022" to "$from2022 - $name")

/** The inverted question marks are the source's: it lost the dashes and quotes that stood there. */
internal val DCA_LINES: List<DcaLine> = buildList {
    add(
        DcaLine(
            "revenue-total", DcaStatement.REVENUE, "Total das receitas", "Total revenue, including between bodies of the same budget",
            listOf("TotalReceitas" to "Total Receitas", "TotalReceitas" to "TOTAL DAS RECEITAS (III) = (I + II)"),
        ),
    )
    add(revenue("revenue-current", "1.0.0.0", "Receitas Correntes", "Current revenue, except between bodies of the same budget"))
    add(revenue("revenue-capital", "2.0.0.0", "Receitas de Capital", "Capital revenue, except between bodies of the same budget"))
    addAll(
        reclassified(
            "revenue-taxes", "Impostos, Taxas e Contribuições de Melhoria", "Tax revenue: taxes, fees and betterment levies",
            "RO1.1.0.0.00.00.00" to "1.1.0.0.00.00.00 - Receita Tributária",
            listOf("RO1.1.0.0.00.0.0" to "1.1.0.0.00.0.0 - Impostos, Taxas e Contribuições de Melhoria"),
        ),
    )
    addAll(
        reclassified(
            "revenue-icms", "ICMS", "Revenue from ICMS, the tax on goods and some services",
            "RO1.1.1.3.02.00.00" to "1.1.1.3.02.00.00 - Imposto sobre Op. Relativas à Circulação de Mercadorias e sobre Prest.de Serv.de Transp. Interest.e Interm. e de Comunicação ¿ ICMS",
            tax(
                "Imposto sobre Operações Relativas à Circulação de Mercadorias e sobre Prestações de Serviços de Transporte Interestadual e Intermunicipal e de Comunicação",
                "1.1.1.8.02.1.0", "1.1.1.4.50.1.0",
            ),
            ", without the surcharge for the poverty fund",
        ),
    )
    addAll(
        reclassified(
            "revenue-ipva", "IPVA", "Revenue from IPVA, the tax on vehicles",
            "RO1.1.1.2.05.00.00" to "1.1.1.2.05.00.00 - Imposto sobre a Propriedade de Veículos Automotores ¿ IPVA",
            tax("Imposto sobre a Propriedade de Veículos Automotores", "1.1.1.8.01.2.0", "1.1.1.2.51.0.0"),
        ),
    )
    addAll(
        reclassified(
            "revenue-itcd", "ITCD", "Revenue from ITCD, the tax on inheritances and gifts",
            "RO1.1.1.2.07.00.00" to "1.1.1.2.07.00.00 - Imposto sobre Transmissão \"Causa Mortis\" e Doação de Bens e Direitos ¿ ITCD",
            tax("Imposto sobre Transmissão ¿Causa Mortis¿ e Doação de Bens e Direitos", "1.1.1.8.01.3.0", "1.1.1.2.52.0.0"),
        ),
    )
    addAll(
        reclassified(
            "revenue-current-transfers", "Transferências Correntes", "Current transfers received",
            "RO1.7.0.0.00.00.00" to "1.7.0.0.00.00.00 - Transferências Correntes", listOf("RO1.7.0.0.00.0.0" to "1.7.0.0.00.0.0 - Transferências Correntes"),
        ),
    )
    add(
        DcaLine(
            "expenditure-total", DcaStatement.EXPENDITURE, "Total geral da despesa", "Total expenditure",
            listOf("TotalDespesas" to "Total Despesa", "TotalDespesas" to "Total Geral da Despesa"),
        ),
    )
    add(expenditure("expenditure-current", "3.0", "Despesas Correntes", "Current expenditure"))
    add(expenditure("expenditure-personnel", "3.1", "Pessoal e Encargos Sociais", "Personnel and social charges"))
    add(expenditure("expenditure-interest", "3.2", "Juros e Encargos da Dívida", "Interest and other charges on debt"))
    add(expenditure("expenditure-other-current", "3.3", "Outras Despesas Correntes", "Other current expenditure"))
    add(expenditure("expenditure-capital", "4.0", "Despesas de Capital", "Capital expenditure"))
    add(expenditure("expenditure-investment", "4.4", "Investimentos", "Investment"))
    add(expenditure("expenditure-amortisation", "4.6", "Amortização da Dívida", "Repayment of debt principal"))
}

/**
 * Years from [first] on. The calendar says so, and not the coverage, because needs are formed per first day of the coverage:
 * series that start later would have every answer they share with the others fetched twice.
 */
internal data class YearsFrom(val first: Int) : ObservationCalendar {
    override fun periods(from: LocalDate, to: LocalDate): CalendarSlice = EveryMonths.YEARLY.periods(maxOf(from, LocalDate.of(first, 1, 1)), to)
}

/** What the 26 states and the Federal District declared to the National Treasury: their yearly accounts, and their fiscal management reports. */
internal fun siconfi(url: String = "https://apidatalake.tesouro.gov.br/ords/siconfi/tt"): PortfolioPart {
    val accounts = accounts(url)
    val reports = fiscalReports(url)
    return PortfolioPart(
        sources = accounts.sources,
        datasets = accounts.datasets + reports.datasets,
        distributions = accounts.distributions + reports.distributions,
        indicators = accounts.indicators + reports.indicators,
        series = accounts.series + reports.series,
        services = accounts.services + reports.services,
        // One request per state and year, for each of the two: 378 and 324 for the whole history, of the 500 a run may make.
        onRequest = true,
    )
}

private fun accounts(url: String): PortfolioPart {
    val api = Distribution("stn-siconfi-dca-api", SICONFI_DCA.id, "Siconfi API, endpoint dca", url)
    val all = STATES.flatMap { state -> DCA_LINES.map { state to it } }
    // São Paulo's accounts of 2024 were approved on 2025-04-30. The end of the range, and how often accounts are corrected, are our estimates.
    val descriptors = all.map { (state, line) ->
        SeriesDescriptor(
            line.series(state.first), api.id, YearsFrom(line.years.first), AfterPeriodEnds(Duration.ofDays(120), Duration.ofDays(240), KNOWLEDGE_ZONE),
            HistoricalCoverage(LocalDate.of(FIRST_YEAR, 1, 1), line.years.last.takeIf { it != Int.MAX_VALUE }?.let { LocalDate.of(it, 1, 1) }),
            RevisionPolicy(RevisionScope.Latest(3), Duration.ofDays(90)), Duration.ofDays(7),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        sources = listOf(STN),
        datasets = listOf(SICONFI_DCA),
        distributions = listOf(api),
        indicators = DCA_LINES.map {
            Indicator("state-${it.slug}", "STATE_${it.slug.uppercase().replace('-', '_')}", it.name, STN.id, "${it.title}: ${it.statement.label} of a state government, as declared in its yearly accounts")
        },
        series = all.map { (state, line) ->
            val (code, name) = state
            Series(
                line.series(code), "${line.statement.annex}/${line.accounts.last().first}/$code", "$name: ${line.title}, ${line.statement.label}", "state-${line.slug}", SICONFI_DCA.id,
                Frequency.YEARLY, Transformation.NONE, reais,
                listOf(Dimension.geography(GeographyScheme.STATE, code, name), Dimension("institutional-sector", "observatorio-sector", "state-governments", "Governos Estaduais")),
            )
        },
        services = listOf(SiconfiDcaService(SICONFI_DCA, api, descriptors)),
    )
}

/**
 * One state's accounts of one year per request, with all annexes: about 1,200 to 3,600 rows.
 *
 * - The filter by annex is not used. It would take two requests, and annexes have other names in 2013.
 * - Nothing in the answer says when the accounts were delivered or whether they were corrected.
 */
internal class SiconfiDcaService(dataset: Dataset, distribution: Distribution, series: List<SeriesDescriptor>) :
    SiconfiService(dataset, distribution, series, "stn-siconfi-dca", DCA_LINES, FIRST_YEAR, "accounts") {
    override fun path(year: Int, state: String) = "/dca?an_exercicio=$year&id_ente=$state"
}

/**
 * One statement of one state or municipality in one year per request, for the endpoints of the SICONFI API.
 *
 * - An answer has at most 5,000 rows and says if there are more. Its links name a host inside the Treasury, so the address of
 *   the next page is made here.
 * - A state that did not declare gets status 200 without rows.
 * - An account counts only if code, name, annex and column are all as we know them.
 */
internal abstract class SiconfiService(
    dataset: Dataset, private val distribution: Distribution, series: List<SeriesDescriptor>,
    private val id: String, private val lines: List<SiconfiLine>, private val firstYear: Int, private val content: String,
    /** Who is asked about, as IBGE code to name. */
    private val places: List<Pair<String, String>> = STATES,
) : SourceService {
    override val interpreter = Interpreter(id, "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))

    /** The address of the first page, after that of the API. It ends with the state. */
    protected abstract fun path(year: Int, state: String): String

    /** Whether a row that says the right year and state is from the statement asked for. */
    protected open fun isAsked(item: JsonNode): Boolean = true

    /** Whether a row belongs to the figures we read. A statement may repeat an account in tables of other scope. */
    protected open fun isRead(item: JsonNode): Boolean = true

    /** Null if we know the kind of row, and otherwise what is new about it. */
    protected open fun oddity(item: JsonNode): String? = null

    /** Groups name all series of the state that the year can have, since they come with the answer. Years that none of the needed ones has are left out. */
    override fun plan(need: SyncNeed): List<RequestGroup> {
        val states = places.map { it.first }.associateWith { state -> lines.filter { it.series(state) in need.seriesIds } }.filterValues { it.isNotEmpty() }
        require(states.values.sumOf { it.size } == need.seriesIds.distinct().size) { "Unknown series in ${need.seriesIds}" }
        return (maxOf(need.from.year, firstYear)..need.to.year).flatMap { year ->
            states.filterValues { lines -> lines.any { year in it.years } }.keys.map { state ->
                RequestGroup(
                    lines.filter { year in it.years }.map { it.series(state) }, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31),
                    listOf(request(year, state, 0)),
                )
            }
        }
    }

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        val page = page(artifact) ?: return emptyList()
        val next = page.offset + page.items.size()
        return if (page.hasMore && page.items.size() > 0 && next < MAX_ROWS) listOf(request(page.year, page.state, next)) else emptyList()
    }

    private fun request(year: Int, state: String, offset: Int) =
        SourceRequest(distribution.id, URI("${distribution.url}${path(year, state)}${if (offset > 0) "&offset=$offset" else ""}"))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val pages = artifacts.map { page(it) ?: return unusable("$id.layout", it, "Not a page of rows") }.sortedBy { it.offset }
        val (year, state) = pages.first().let { it.year to it.state }
        var expected = 0
        for ((i, page) in pages.withIndex()) {
            if (page.year != year || page.state != state || page.offset != expected || page.hasMore != (i < pages.lastIndex)) {
                return unusable("$id.pages", page.artifact, "Not all pages of one state and year, in one piece")
            }
            expected += page.items.size()
            page.items.forEachIndexed { row, item ->
                if (item.path("exercicio").asText() != "$year" || item.path("cod_ibge").asText() != state || !isAsked(item) || TEXTS.any { !item.path(it).isTextual }) {
                    return unusable("$id.layout", page.artifact, "/items/$row is not from the $content of $state in $year")
                }
            }
        }

        val first = pages.first().artifact
        val period = ReferencePeriod(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
        val name = places.first { it.first == state }.second
        if (expected == 0) {
            // Nobody can have declared a year that is not over.
            val early = first.retrieval.retrievedAt.atZone(KNOWLEDGE_ZONE).toLocalDate() <= period.end
            val finding = problem("$id.empty", first, "No $content of $name ($state) for $year", "/items", period = period.start)
            return Interpretation(emptyList(), emptyList(), listOf(finding.copy(severity = if (early) Severity.INFO else Severity.WARNING)))
        }

        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val rows = pages.flatMap { page -> page.items.mapIndexed { i, item -> Row(page.artifact, i, item) } }.filter { isRead(it.item) }.groupBy { Triple(it.text("anexo"), it.text("coluna"), it.text("cod_conta")) }
        for (line in lines.filter { year in it.years }) {
            val series = line.series(state)
            val found = line.columns.flatMap { (annex, column) -> line.accounts.map { it.first }.distinct().flatMap { rows[Triple(annex, column, it)].orEmpty() } }
            val row = found.firstOrNull()
            fun report(rule: String, message: String, at: Row) {
                problems += problem("$id.$rule", at.artifact, "$message: ${at.item.toString().take(300)}", "/items/${at.index}", series, period.start)
            }
            when {
                row == null -> problems += problem(
                    "$id.missing", first, "No account ${line.accounts.map { it.first }.distinct().joinToString(" or ")} of $name ($state) for $year", "/items", series, period.start,
                ).copy(severity = Severity.WARNING)
                found.size > 1 -> report("duplicate", "${found.size} rows for one account", found[1])
                (row.text("cod_conta") to row.text("conta")) !in line.accounts -> report("renamed", "The code of '${line.name}' has a name we do not know", row)
                oddity(row.item) != null -> report("unknown", checkNotNull(oddity(row.item)), row)
                !row.item.path("valor").isNumber -> report("value", "Not a number", row)
                else -> candidates += ObservationCandidate(
                    series, period, row.item["valor"].decimalValue(), ValueKind.OBSERVED,
                    listOf(Evidence(row.artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "/items/${row.index}/valor")),
                )
            }
        }
        // An account we did not find may only have moved, so nothing is claimed about it.
        return Interpretation(candidates, candidates.map { StatedCoverage(it.seriesId, period.start, period.start) }, problems)
    }

    private class Row(val artifact: Artifact, val index: Int, val item: JsonNode) {
        fun text(field: String): String = item[field].asText().trim()
    }

    private class Page(val artifact: Artifact, val year: Int, val state: String, val offset: Int, val hasMore: Boolean, val items: JsonNode)

    /** Null if this is not a whole page of what was asked for. */
    private fun page(artifact: Artifact): Page? {
        val address = artifact.retrieval.requestUrl
        val (year, state, offset) = checkNotNull(ADDRESS.find(address)) { "Not a request for the $content of a state" }.destructured
        check(path(year.toInt(), state) in address) { "Not a request for the $content of a state" }
        val root = try {
            exactJson.readTree(artifact.bytes)
        } catch (_: JsonProcessingException) {
            null
        } ?: return null
        val start = offset.ifEmpty { "0" }.toInt()
        val items = root.path("items")
        if (!items.isArray || !root.path("hasMore").isBoolean || root.path("count").asText() != "${items.size()}" || root.path("offset").asText() != "$start") return null
        return Page(artifact, year.toInt(), state, start, root["hasMore"].booleanValue(), items)
    }

    private companion object {
        /** Five pages. The largest answer we saw, the accounts of Minas Gerais in 2025, had 3,568 rows. */
        const val MAX_ROWS = 25_000
        val ADDRESS = Regex("""\?an_exercicio=(\d{4})&(?:.*&)?id_ente=(\d{7}|\d{2}|$SICONFI_UNION_ID)(?:&offset=(\d+))?$""")
        val TEXTS = listOf("anexo", "coluna", "cod_conta", "conta")
    }
}
