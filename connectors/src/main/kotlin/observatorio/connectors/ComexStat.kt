package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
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

private val SECEX = Source("mdic-secex", "MDIC/Secex", "Secretaria de Comércio Exterior, MDIC", "https://www.gov.br/mdic")

/**
 * The footer of the gov.br page that links to the files states Creative Commons Atribuição-SemDerivações 3.0. Whether
 * it covers the files on balanca.mdic.gov.br is not stated: they carry only "Fonte: Secretaria de Comércio Exterior /
 * MDIC". NoDerivatives needs a human decision before transformed data is republished.
 */
private val COMEX = Dataset(
    "mdic-comex-monthly", "COMEX_STAT", "Exportações e importações brasileiras de mercadorias, por mês", SECEX.id,
    "https://www.gov.br/mdic/pt-br/assuntos/comercio-exterior/estatisticas/base-de-dados-bruta", "CC BY-ND 3.0",
)

internal val US_DOLLARS = MeasurementUnit("usd", "US dollars", "US$")
internal val KILOGRAMS = MeasurementUnit("kg", "Kilograms", "kg")

/** [type] is the flow's value in the column `TIPO`, and the suffix of its columns in the national sheet. */
internal enum class TradeFlow(val slug: String, val type: String, val label: String) {
    EXPORTS("exports", "EXP", "Exports"),
    IMPORTS("imports", "IMP", "Imports"),
}

internal enum class TradeMeasure(val slug: String, val indicator: String, val unit: MeasurementUnit, val title: String) {
    FOB("fob-usd", "fob", US_DOLLARS, "FOB value"),
    WEIGHT("net-kg", "weight", KILOGRAMS, "net weight"),
}

/** One state or category of a breakdown. [code] is the workbook's, [name] is what the workbook must call it. */
internal class ComexPart(val code: String, val name: String, val suffix: String, val title: String, val dimensions: List<Dimension>)

/**
 * The layout of one `DADOS_*` sheet. A sheet with [code] and [name] columns has one row per flow, month and part.
 * Without them it has one row per month, with a column for each flow and measure.
 */
internal class ComexTable(
    val slug: String,
    val sheet: String,
    val header: List<String>,
    val first: YearMonth,
    val parts: List<ComexPart>,
    val code: String? = null,
    val name: String? = null,
    /** Codes of rows that belong to no part, and are left out without a finding. */
    val ignored: Set<String> = emptySet(),
)

internal fun comexSeriesId(flow: TradeFlow, measure: TradeMeasure, part: ComexPart) = "mdic-comex-${flow.slug}-${measure.slug}${part.suffix}"

private fun plain(name: String) = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("""\p{Mn}"""), "").uppercase()

/** MDIC numbers the states its own way: its 31 is Sergipe, while the IBGE's 31 is Minas Gerais. */
private val STATE_CODES = mapOf(
    "11" to "11", "12" to "12", "13" to "13", "14" to "14", "15" to "15", "16" to "16", "17" to "17",
    "21" to "21", "22" to "22", "23" to "23", "24" to "24", "25" to "25", "26" to "26", "27" to "27",
    "31" to "28", "32" to "29", "33" to "31", "34" to "32", "36" to "33", "41" to "35", "42" to "41", "44" to "42", "45" to "43",
    "52" to "51", "53" to "52", "54" to "53", "55" to "50",
)

/** Level 3 of the Broad Economic Categories: the finest in the sheet, so that no row has to be summed. */
private val CGCE = listOf(
    Triple("110", "Bens de capital (exceto equipamentos de transporte)", "capital goods except transport equipment"),
    Triple("120", "Equipamentos de transporte industrial", "industrial transport equipment"),
    Triple("210", "Alimentos e bebidas básicos, destinados principalmente à indústria", "primary food and beverages, mainly for industry"),
    Triple("220", "Alimentos e bebidas elaborados, destinados principalmente à indústria", "processed food and beverages, mainly for industry"),
    Triple("230", "Insumos industriais básicos", "primary industrial supplies"),
    Triple("240", "Insumos industriais elaborados", "processed industrial supplies"),
    Triple("270", "Peças e acessórios para bens de capital", "parts and accessories of capital goods"),
    Triple("280", "Peças para equipamentos de transporte", "parts of transport equipment"),
    Triple("311", "Bens de consumo duráveis – exceto equipamentos de transportes", "durable consumer goods except transport equipment"),
    Triple("312", "Automóveis para passageiros", "passenger motor cars"),
    Triple("313", "Equipamentos de transporte não industrial", "non-industrial transport equipment"),
    Triple("321", "Bens de consumo semiduráveis", "semi-durable consumer goods"),
    Triple("322", "Bens de consumo não duráveis", "non-durable consumer goods"),
    Triple("323", "Alimentos e bebidas básicos, destinados principalmente ao consumo doméstico", "primary food and beverages, mainly for households"),
    Triple("324", "Alimentos e bebidas elaborados, destinados principalmente ao consumo doméstico", "processed food and beverages, mainly for households"),
    Triple("410", "Combustíveis e lubrificantes básicos", "primary fuels and lubricants"),
    Triple("420", "Gasolinas para automóvel (motor spirit) – indícios na compatibilização com HS.", "motor spirit"),
    Triple("421", "Combustíveis e lubrificantes elaborados - exceto (motor spirit) gasolinas para automóvel", "processed fuels and lubricants except motor spirit"),
    Triple("999", "Bens não especificados anteriormente", "goods not elsewhere specified"),
)

internal val COMEX_TOTAL = ComexTable(
    "total", "DADOS_SH",
    listOf("CO_ANO", "CO_MES", "DIAS ÚTEIS", "US$ FOB_EXP", "KG_EXP", "US$ FOB_IMP", "KG_IMP", "SALDO_US$ FOB", "SALDO_KG", "CORRENTE_US$ FOB", "CORRENTE_KG"),
    YearMonth.of(1989, 1),
    listOf(ComexPart("", "", "", "Brazil", BRAZIL)),
)

internal val COMEX_STATE = ComexTable(
    "state", "DADOS_SH_UF",
    listOf("TIPO", "CO_ANO", "CO_MES", "CO_UF", "NO_UF", "US$ VL_FOB", "KG_LIQUIDO"),
    YearMonth.of(1997, 1),
    STATE_CODES.map { (code, ibge) ->
        val state = STATES.toMap().getValue(ibge)
        ComexPart(code, plain(state), "-uf$ibge", state, listOf(Dimension.geography(GeographyScheme.STATE, ibge, state)))
    },
    code = "CO_UF", name = "NO_UF",
    // Exterior, on-board consumption, not declared, nationalised goods, re-exports, zone not declared.
    ignored = setOf("93", "94", "95", "96", "97", "99"),
)

internal val COMEX_CGCE = ComexTable(
    "cgce", "DADOS_SH_CGCE",
    listOf("TIPO", "CO_ANO", "CO_MES", "CO_CGCE_N3", "NO_CGCE_N3", "CO_CGCE_N2", "NO_CGCE_N2", "CO_CGCE_N1", "NO_CGCE_N1", "US$ VL_FOB", "KG_LIQUIDO"),
    YearMonth.of(1997, 1),
    CGCE.map { (code, name, title) -> ComexPart(code, name, "-cgce-$code", "Brazil, $title", BRAZIL + Dimension("product-category", "cgce", code, name)) },
    code = "CO_CGCE_N3", name = "NO_CGCE_N3",
)

/** Where the MDIC publishes the workbooks. */
internal const val COMEX_PUBLISHED = "https://balanca.mdic.gov.br/balanca/SH"

/** Where the MDIC publishes the series of its consolidated data, one workbook per flow and partner. */
internal const val COMEX_SERIES_PUBLISHED = "https://balanca.mdic.gov.br/balanca/publicacoes_dados_consolidados/tabelas/pg_series_historicas"

/**
 * A country or bloc of which the MDIC states monthly trade in a workbook of its own. [code] is ISO 3166-1 alpha-3
 * for a country and our slug for a bloc. [file] is what follows `EXP_MENSAL_` in the published name, and [titled]
 * is what the sheet's title calls the partner.
 */
internal class ComexPartner(val code: String, val file: String, val titled: String, val label: String = titled, val bloc: Boolean = false) {
    val slug = code.lowercase()
}

/**
 * The MDIC's page also links Mercosur and ASEAN, but on 2026-12-30 those four addresses answered with a script of the
 * site in place of a workbook. Central America and Oceania are left out because their files were not inspected.
 */
internal val COMEX_PARTNERS = listOf(
    ComexPartner("CHN", "CHINA", "China"),
    ComexPartner("USA", "ESTADOS UNIDOS", "Estados Unidos"),
    ComexPartner("ARG", "ARGENTINA", "Argentina"),
    ComexPartner("CAN", "CANADÁ", "Canadá"),
    ComexPartner("JPN", "JAPÃO", "Japão"),
    ComexPartner("DEU", "ALEMANHA", "Alemanha"),
    ComexPartner("ESP", "ESPANHA", "Espanha"),
    ComexPartner("CHL", "CHILE", "Chile"),
    ComexPartner("MEX", "MÉXICO", "México"),
    ComexPartner("NLD", "PAÍSES BAIXOS (HOLANDA)", "Países Baixos"),
    ComexPartner("european-union", "UNIÃO EUROPEIA - UE", "União Europeia", bloc = true),
    ComexPartner("north-america", "AMÉRICA DO NORTE", "América do Norte", bloc = true),
    ComexPartner("south-america", "AMÉRICA DO SUL", "América do Sul", bloc = true),
    // The title says only "Ásia"; the file's name says that the Middle East is not in it.
    ComexPartner("asia-excl-middle-east", "ÁSIA (EXCLUSIVE ORIENTE MÉDIO)", "Ásia", "Ásia (exclusive Oriente Médio)", bloc = true),
    ComexPartner("middle-east", "ORIENTE MÉDIO", "Oriente Médio", bloc = true),
    ComexPartner("africa", "ÁFRICA", "África", bloc = true),
)

private val PARTNERS_FIRST = YearMonth.of(1997, 1)

internal fun comexPartnerSeriesId(flow: TradeFlow, partner: ComexPartner) = "mdic-comex-${flow.slug}-fob-usd-million-partner-${partner.slug}"

/** The name of the workbook as the MDIC's address has it, encoded. */
internal fun comexPartnerFile(flow: TradeFlow, partner: ComexPartner): String =
    URLEncoder.encode("${flow.type}_MENSAL_${partner.file}.xlsx", Charsets.UTF_8).replace("+", "%20").replace("%28", "(").replace("%29", ")")

private fun monthly(seriesId: String, distributionId: String, first: YearMonth) =
    // The delay is our estimate from the date of the files we saw, not a calendar the MDIC announces.
    SeriesDescriptor(
        seriesId, distributionId, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(1), Duration.ofDays(10), KNOWLEDGE_ZONE),
        HistoricalCoverage(first.atDay(1)), RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
    )

/** [inbox] is where the workbooks were put by hand, under our own names; without it they are asked where published. */
private fun comexPartnerBooks(inbox: String?) = COMEX_PARTNERS.flatMap { partner ->
    TradeFlow.entries.map { flow ->
        val published = "$COMEX_SERIES_PUBLISHED/${comexPartnerFile(flow, partner)}"
        val id = "mdic-comex-partner-${flow.slug}-${partner.slug}"
        val distribution = Distribution(id, COMEX.id, "${flow.label}, ${partner.label}, a workbook overwritten each month", published)
        val series = Series(
            comexPartnerSeriesId(flow, partner), "${flow.type}-fob-partner-${partner.slug}",
            "${flow.label} of goods, FOB value, Brazil, partner ${partner.label}", "mdic-comex-${flow.slug}-fob",
            COMEX.id, Frequency.MONTHLY, Transformation.NONE, Units.usdMillion,
            BRAZIL + Dimension("trade-partner", if (partner.bloc) "observatorio-trade-bloc" else "iso-3166-1-alpha-3", partner.code, partner.label) +
                Dimension("trade-flow", "observatorio-trade-flow", flow.slug, flow.label),
        )
        val readFrom = URI(inbox?.let { "$it/partner-${flow.slug}-${partner.slug}.xlsx" } ?: published)
        val service = ComexPartnerService(COMEX, distribution, monthly(series.id, id, PARTNERS_FIRST), flow, partner, readFrom)
        Triple(distribution, listOf(series), service as SourceService)
    }
}

/**
 * The Foreign Trade Secretariat's monthly merchandise exports and imports.
 *
 * [readFrom] is where the workbooks are asked for, when that is not where they are [published]. On 2026-12-30 the
 * MDIC's server sent its certificate without the intermediate one that signs it, and the JDK refuses that chain.
 * Until that changes, or the owner lets the JDK fetch missing intermediates, the workbooks are downloaded by a tool
 * that completes the chain and are read from the inbox: see `ops/acquire-comex.sh`.
 */
internal fun comexStat(published: String = COMEX_PUBLISHED, readFrom: String = published): PortfolioPart {
    val books = listOf(
        Triple(COMEX_TOTAL, "TOTAL.xlsx", "National totals"),
        Triple(COMEX_STATE, "ESTADO.xlsx", "By state"),
        Triple(COMEX_CGCE, "CGCE.xlsx", "By broad economic category"),
    ).map { (table, file, title) ->
        val distribution = Distribution("mdic-comex-${table.slug}", COMEX.id, "$title, a workbook overwritten each month", "$published/$file")
        val series = table.parts.flatMap { part ->
            TradeFlow.entries.flatMap { flow ->
                TradeMeasure.entries.map { measure ->
                    Series(
                        comexSeriesId(flow, measure, part), "${flow.type}-${measure.indicator}${part.suffix}",
                        "${flow.label} of goods, ${measure.title}, ${part.title}", "mdic-comex-${flow.slug}-${measure.indicator}",
                        COMEX.id, Frequency.MONTHLY, Transformation.NONE, measure.unit,
                        part.dimensions + Dimension("trade-flow", "observatorio-trade-flow", flow.slug, flow.label),
                    )
                }
            }
        }
        val descriptors = series.map { monthly(it.id, distribution.id, table.first) }
        Triple(distribution, series, ComexService(COMEX, distribution, descriptors, table, URI("$readFrom/$file")) as SourceService)
    } + comexPartnerBooks(readFrom.takeIf { it != published })
    return PortfolioPart(
        sources = listOf(SECEX),
        datasets = listOf(COMEX),
        distributions = books.map { it.first },
        indicators = TradeFlow.entries.flatMap { flow ->
            TradeMeasure.entries.map {
                Indicator(
                    "mdic-comex-${flow.slug}-${it.indicator}", "MDIC_${flow.slug}_${it.indicator}".uppercase(), "${flow.label} of goods, ${it.title}", SECEX.id,
                    "Brazil's merchandise ${flow.slug} in the month, ${it.title} in ${it.unit.name}; the series by partner state it in millions",
                )
            }
        },
        series = books.flatMap { it.second },
        services = books.map { it.third },
        // A file for each flow and partner: 32 of the requests a run may make, so they are asked for by name.
        seriesOnRequest = COMEX_PARTNERS.flatMapTo(mutableSetOf()) { partner -> TradeFlow.entries.map { comexPartnerSeriesId(it, partner) } },
    )
}

/**
 * One of the MDIC's workbooks of monthly trade: a fixed address, overwritten each month, with the whole history, which
 * it may restate.
 *
 * - Only the `DADOS_*` sheet is read. The `TABELA_*` sheet beside it is a cached pivot view that can be out of date.
 * - The header row must be the one we know, and the months must run without a gap from the first one, for each flow.
 *   Otherwise nothing is read.
 * - Nothing is summed: the value of a month is the cell of the one row for its flow, month and state or category.
 *   Two such rows are reported and neither is used. Categories are those of CGCE level 3, and the levels above are not
 *   published here.
 * - A state or category with no row for a month has no value, never zero.
 * - A state or category that we do not know is a warning. One under another name than we know is not read.
 * - The workbooks mark no month as preliminary.
 */
internal class ComexService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: List<SeriesDescriptor>,
    private val table: ComexTable,
    private val workbook: URI,
) : SourceService {
    // One ID for each workbook: the engine gives a kept group back to the service of that ID.
    override val interpreter = Interpreter("mdic-comex-${table.slug}", "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, workbook))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun unusable(message: String, locator: String? = null) =
            Interpretation(emptyList(), emptyList(), listOf(problem("mdic-comex.layout", artifact, message, locator)))
        val sheet = try {
            Xlsx.read(artifact.bytes).sheet(table.sheet)
        } catch (e: UnreadableWorkbook) {
            return unusable("Not a readable workbook: ${e.message}")
        } ?: return unusable("No sheet '${table.sheet}'")
        return try {
            read(artifact, sheet)
        } catch (e: Unexpected) {
            unusable("Sheet '${table.sheet}': ${e.message}", e.ref?.let { "${table.sheet}!$it" })
        }
    }

    private class Unexpected(message: String, val ref: String?) : Exception(message)

    private class Key(val flow: TradeFlow, val part: ComexPart, val month: YearMonth)

    private fun refuse(message: String, ref: String? = null): Nothing = throw Unexpected(message, ref)

    private fun read(artifact: Artifact, sheet: Sheet): Interpretation {
        val header = sheet.row(1)?.cells.orEmpty()
        if (header.map { it.column } != (1..table.header.size).toList() || header.map { (it as? Cell.Text)?.value?.trim() } != table.header) {
            refuse("row 1 is not ${table.header}", "A1")
        }
        fun column(label: String) = table.header.indexOf(label).also { check(it >= 0) { "No column $label" } } + 1

        val problems = mutableListOf<Finding>()
        val months = TradeFlow.entries.associateWith { sortedSetOf<YearMonth>() }
        val parts = table.parts.associateBy { it.code }
        val reported = mutableSetOf<String>()
        val rows = linkedMapOf<Triple<TradeFlow, String, YearMonth>, MutableList<Pair<Key, Row>>>()

        for (row in sheet.rows.filter { it.index > 1 && it.cells.isNotEmpty() }) {
            row.cells.firstOrNull { it.column > table.header.size }?.let { refuse("a value outside the columns of row 1", it.ref) }
            fun text(label: String) = (row[column(label)] as? Cell.Text)?.value?.trim()
                ?: refuse("no text in column $label of row ${row.index}", Position(row.index, column(label)).toString())

            val year = text("CO_ANO").takeIf { YEAR.matches(it) }
            val number = text("CO_MES").takeIf { MONTH.matches(it) }
            if (year == null || number == null) refuse("row ${row.index} names no month", "A${row.index}")
            val month = YearMonth.of(year.toInt(), number.toInt())
            val flows = if (table.code == null) {
                TradeFlow.entries
            } else {
                val type = text("TIPO")
                listOf(TradeFlow.entries.find { it.type == type } ?: refuse("'$type' is neither EXP nor IMP", "A${row.index}"))
            }
            flows.forEach { months.getValue(it) += month }

            val code = table.code?.let(::text).orEmpty()
            if (code in table.ignored) continue
            val part = parts[code]
            if (part == null) {
                if (reported.add(code)) {
                    problems += problem("mdic-comex.code", artifact, "Unknown ${table.code} '$code': ${table.name?.let(::text)}", "${table.sheet}!${Position(row.index, column(table.code!!))}")
                        .copy(severity = Severity.WARNING)
                }
                continue
            }
            if (table.name != null && text(table.name) != part.name) {
                if (reported.add(code)) {
                    problems += problem("mdic-comex.name", artifact, "${table.code} $code is '${text(table.name)}', not '${part.name}'", "${table.sheet}!${Position(row.index, column(table.name))}")
                }
                continue
            }
            flows.forEach { rows.getOrPut(Triple(it, code, month)) { mutableListOf() } += Key(it, part, month) to row }
        }

        val last = months.getValue(TradeFlow.EXPORTS).lastOrNull() ?: refuse("no rows")
        val run = generateSequence(table.first) { it.plusMonths(1) }.takeWhile { it <= last }.toList()
        months.forEach { (flow, found) ->
            if (found.toList() != run) refuse("the months of ${flow.slug} do not run from ${table.first} to $last without a gap")
        }

        val candidates = mutableListOf<ObservationCandidate>()
        val read = linkedSetOf<String>()
        for (found in rows.values) {
            val (key, row) = found.first()
            for (measure in TradeMeasure.entries) {
                val id = comexSeriesId(key.flow, measure, key.part)
                read += id
                val label = when {
                    table.code == null -> if (measure == TradeMeasure.FOB) "US$ FOB_${key.flow.type}" else "KG_${key.flow.type}"
                    else -> if (measure == TradeMeasure.FOB) "US$ VL_FOB" else "KG_LIQUIDO"
                }
                val column = column(label)
                if (found.size > 1) {
                    val at = found.joinToString { "row ${it.second.index}" }
                    problems += problem("mdic-comex.duplicate", artifact, "${found.size} rows for one month: $at", "${table.sheet}!${Position(row.index, column)}", id, key.month.atDay(1))
                    continue
                }
                val value: BigDecimal = when (val cell = row[column]) {
                    null -> continue
                    is Cell.Number -> cell.value
                    is Cell.Text -> if (cell.value.isBlank()) continue else refuse("not a number: ${cell.value}", cell.ref)
                    else -> refuse("not a number: $cell", cell.ref)
                }
                candidates += ObservationCandidate(
                    id, ReferencePeriod.month(key.month), value, ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "${table.sheet}!${Position(row.index, column)}")),
                )
            }
        }
        // The sheet states the whole run, so a month of it without a row is known to have nothing.
        val from: LocalDate = table.first.atDay(1)
        return Interpretation(candidates.sortedWith(compareBy({ it.seriesId }, { it.period.start })), read.map { StatedCoverage(it, from, last.atDay(1)) }, problems)
    }

    private companion object {
        val YEAR = Regex("""\d{4}""")
        val MONTH = Regex("""0[1-9]|1[0-2]""")
    }
}

/**
 * One of the MDIC's workbooks of a flow's monthly FOB value with one partner, in US$ million: a fixed address,
 * overwritten each month, with the whole history since 1997.
 *
 * - The title must name this flow, this partner and the unit, and the header must be the one we know.
 * - The months must run without a gap from 1997-01, each once, and the line of the source must end them. Otherwise
 *   nothing is read.
 * - Only the value is read. The change on a year earlier and the share of Brazil's total are not.
 * - The workbooks state no weight, and mark no month as preliminary.
 */
internal class ComexPartnerService(
    dataset: Dataset,
    private val distribution: Distribution,
    series: SeriesDescriptor,
    private val flow: TradeFlow,
    private val partner: ComexPartner,
    private val workbook: URI,
) : SourceService {
    override val interpreter = Interpreter(distribution.id, "1")
    override val datasets = listOf(DatasetDescriptor(dataset, listOf(DistributionDescriptor(distribution)), listOf(series)))
    private val seriesId = series.seriesId
    private val title = when (flow) {
        TradeFlow.EXPORTS -> "Exportações Brasileiras - Destino"
        TradeFlow.IMPORTS -> "Importações Brasileiras - Origem"
    } + " ${partner.titled} - Valor em US$ FOB Milhões"

    override fun plan(need: SyncNeed) = listOf(RequestGroup(listOf(seriesId), need.from, need.to, listOf(SourceRequest(distribution.id, workbook))))

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        fun unusable(message: String, locator: String? = null) =
            Interpretation(emptyList(), emptyList(), listOf(problem("mdic-comex.layout", artifact, message, locator)))
        val sheet = try {
            Xlsx.read(artifact.bytes).sheet(SHEET)
        } catch (e: UnreadableWorkbook) {
            return unusable("Not a readable workbook: ${e.message}")
        } ?: return unusable("No sheet '$SHEET'")
        fun text(row: Int, column: Int) = (sheet.row(row)?.get(column) as? Cell.Text)?.value?.trim()

        if (text(4, 1) != title) return unusable("The title is '${text(4, 1)}', not '$title'", "$SHEET!A4")
        if ((1..HEADER.size).map { text(6, it) } != HEADER) return unusable("Row 6 is not $HEADER", "$SHEET!A6")

        val rows = sheet.rows.filter { row -> row.index > 6 && row.cells.isNotEmpty() }
        val end = rows.indexOfFirst { text(it.index, 1)?.startsWith("Fonte:") == true }
        if (end < 0 || end != rows.lastIndex) return unusable("The line of the source does not end the sheet")

        val months = sortedMapOf<YearMonth, Row>()
        for (row in rows.dropLast(1)) {
            val month = text(row.index, 1)?.let(MONTH_YEAR::matchEntire)
                ?: return unusable("Row ${row.index} names no month", "$SHEET!A${row.index}")
            val (number, year) = month.destructured
            if (months.put(YearMonth.of(year.toInt(), number.toInt()), row) != null) {
                return unusable("${month.value} is listed twice", "$SHEET!A${row.index}")
            }
        }
        if (months.isEmpty()) return unusable("No months")
        val last = months.lastKey()
        val run = generateSequence(PARTNERS_FIRST) { it.plusMonths(1) }.takeWhile { it <= last }.toList()
        if (months.keys.toList() != run) return unusable("The months do not run from $PARTNERS_FIRST to $last without a gap")

        val candidates = months.mapNotNull { (month, row) ->
            val value = when (val cell = row[2]) {
                null -> null
                is Cell.Number -> cell.value
                is Cell.Text -> if (cell.value.isBlank()) null else return unusable("Not a number: ${cell.value}", "$SHEET!${cell.ref}")
                else -> return unusable("Not a number: $cell", "$SHEET!${cell.ref}")
            }
            value?.let {
                ObservationCandidate(
                    seriesId, ReferencePeriod.month(month), it, ValueKind.OBSERVED,
                    listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, "$SHEET!B${row.index}")),
                )
            }
        }
        return Interpretation(candidates, listOf(StatedCoverage(seriesId, PARTNERS_FIRST.atDay(1), last.atDay(1))), emptyList())
    }

    private companion object {
        const val SHEET = "Sheet 1"
        val HEADER = listOf("Data", "Valor", "Var. (%) Igual Período do Ano Anterior", "Part. (%) no Total Brasil")
        val MONTH_YEAR = Regex("""(0[1-9]|1[0-2])/(\d{4})""")
    }
}
