package observatorio.connectors

import java.math.BigDecimal
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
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

private const val CKAN = "https://www.tesourotransparente.gov.br/ckan"
private const val PACKAGE = "transferencias-constitucionais-para-estados"

internal val STATE_TRANSFERS = Dataset(
    "stn-transfers", PACKAGE, "Transferências Constitucionais para Estados", STN.id, "$CKAN/dataset/$PACKAGE", "ODbL",
)

/** A transfer as the files name it in their column `Transferência`. [items] narrows it to some of the column `Item transferência`. */
internal class TransferFund(val key: String, val column: String, val title: String, val items: ((String) -> Boolean)? = null) {
    fun series(state: String) = "stn-transfers-$key-uf$state"

    /** The files have lost the dash that follows `LC 201/2023`, and write a question mark. So only the start of that name is fixed. */
    fun isNamed(name: String) = if (column == LC_201) name.startsWith(column) else name == column
}

private const val FUNDEB = "FUNDEB"
private const val LC_201 = "LC 201/2023"

internal val TRANSFER_FUNDS = listOf(
    TransferFund("fpe", "FPE", "FPE, the states' participation fund, after the deduction for Fundef and Fundeb"),
    TransferFund("ipi-exp", "IPI-Exp", "IPI-Exportação, the states' share of the tax on industrialised products for exporters, after the deduction for Fundef and Fundeb"),
    TransferFund("fundeb", FUNDEB, "Fundeb, the basic education fund, all sources including the federal complement"),
    TransferFund("fundeb-uniao", FUNDEB, "Fundeb, the federal government's complement (included in Fundeb)") { it.startsWith("COUN") },
    TransferFund("fundeb-ajuste", "AJUSTE FUNDEB", "Fundeb adjustments, which may be negative"),
    TransferFund("fundef", "FUNDEF", "Fundef, as the files name it, the fund that Fundeb replaced in 2007"),
    TransferFund("royalties", "Royalties", "royalties and other revenue shares from natural resources"),
    TransferFund("cide", "CIDE-Combustíveis", "CIDE on fuels"),
    TransferFund("iof-ouro", "IOF-Ouro", "IOF on gold"),
    TransferFund("lc87", "LC 87/96 (Lei Kandir)", "compensation under the Kandir law (LC 87/96)"),
    TransferFund("fex", "FEX", "FEX, the financial aid for the promotion of exports"),
    TransferFund("afm-afe", "AFM/AFE", "AFM/AFE, federal financial support"),
    TransferFund("lc173", "LC 173/2020 (PFEC)", "federal aid for the pandemic (LC 173/2020)"),
    TransferFund("lc176", "LC 176/2020 (ADO25)", "compensation under LC 176/2020 (ADO 25)"),
    TransferFund("lc201", LC_201, "compensation for ICMS under LC 201/2023"),
    TransferFund("cessao-onerosa", "Cessão Onerosa", "the states' share of the signature bonus of the transfer of rights (cessão onerosa) areas"),
)

/** The 26 states and the Federal District, by the letters the files use. */
private val TRANSFER_STATES = mapOf(
    "RO" to "11", "AC" to "12", "AM" to "13", "RR" to "14", "PA" to "15", "AP" to "16", "TO" to "17", "MA" to "21", "PI" to "22",
    "CE" to "23", "RN" to "24", "PB" to "25", "PE" to "26", "AL" to "27", "SE" to "28", "BA" to "29", "MG" to "31", "ES" to "32",
    "RJ" to "33", "SP" to "35", "PR" to "41", "SC" to "42", "RS" to "43", "MS" to "50", "MT" to "51", "GO" to "52", "DF" to "53",
)

private val TRANSFERS_FIRST: LocalDate = LocalDate.of(1997, 1, 1)

/** The National Treasury's constitutional and legal transfers to the state governments. */
internal fun treasuryTransfers(listing: String = "$CKAN/api/3/action/package_show?id=$PACKAGE"): PortfolioPart {
    val distribution = Distribution("stn-transfers-ckan", STATE_TRANSFERS.id, "CSV files of the Tesouro Transparente catalogue, one per month after 2016", listing)
    val names = STATES.toMap()
    val all = TRANSFER_FUNDS.flatMap { fund -> TRANSFER_STATES.values.map { fund to it } }
    // The files of 2025 and 2026 were uploaded on the 4th to 8th of the following month, but on 2026-12-30 the latest was
    // that of September. Both bounds are our estimates. A year's months may be revised within it, says the metadata.
    val descriptors = all.map { (fund, state) ->
        SeriesDescriptor(
            fund.series(state), distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ofDays(3), Duration.ofDays(100), KNOWLEDGE_ZONE),
            HistoricalCoverage(TRANSFERS_FIRST), RevisionPolicy(RevisionScope.Latest(12), Duration.ofDays(30)), Duration.ofDays(1),
        )
    }
    val reais = MeasurementUnit("brl", "Reais", "R$")
    return PortfolioPart(
        datasets = listOf(STATE_TRANSFERS),
        distributions = listOf(distribution),
        indicators = TRANSFER_FUNDS.map {
            Indicator(
                "state-transfer-${it.key}", "STATE_TRANSFER_${it.key.uppercase().replace('-', '_')}", "Transfers to states: ${it.column}", STN.id,
                "Federal transfer to a state government: ${it.title}. Cash basis, the sum of the month's three ten-day distributions",
            )
        },
        series = all.map { (fund, state) ->
            Series(
                fund.series(state), "${fund.column}${if (fund.items != null) "/COUN" else ""}/$state", "${names.getValue(state)}: ${fund.title}", "state-transfer-${fund.key}",
                STATE_TRANSFERS.id, Frequency.MONTHLY, Transformation.NONE, reais,
                listOf(
                    Dimension.geography(GeographyScheme.STATE, state, names.getValue(state)),
                    Dimension("institutional-sector", "observatorio-sector", "state-governments", "Governos Estaduais"),
                ),
            )
        },
        services = listOf(TreasuryTransfersService(distribution, descriptors)),
        // One request per month since August 2016, and a few more: about 130 for the whole history, of the 500 a run may make.
        onRequest = true,
    )
}

/**
 * The catalogue's files of transfers to the states: a line per state, month, source of money and transfer, with the amounts
 * of the month's three ten-day periods (decêndios), in reais.
 *
 * - The catalogue's listing is asked first, and the files are follow-ups. 1997 to 2015 is one file, January to July 2016
 *   another, and every later month its own. The span of the need travels in the fragment of the listing's address, which is
 *   never sent, so a short need fetches few files.
 * - A file's name is not its month: it is that month or the one after. Months are read from the lines.
 * - A value is the exact sum of the three amounts over the lines of one transfer. The files state no monthly figure, and no
 *   total for Brazil, which is therefore not offered.
 * - Some files were taken before the month's payments were over. A month is left out if its file is older than its end, or
 *   states nothing of the FPE in the third ten-day period, which by law is paid in every one.
 * - Where several files state a month, the one added to the catalogue last among the complete ones is read.
 */
internal class TreasuryTransfersService(private val distribution: Distribution, series: List<SeriesDescriptor>) : SourceService {
    override val interpreter = Interpreter("stn-transfers", "1")
    override val datasets = listOf(DatasetDescriptor(STATE_TRANSFERS, listOf(DistributionDescriptor(distribution)), series))
    private val seriesIds = series.map { it.seriesId }

    override fun plan(need: SyncNeed) = listOf(
        RequestGroup(seriesIds, need.from, need.to, listOf(SourceRequest(distribution.id, URI("${checkNotNull(distribution.url)}#${YearMonth.from(need.from)}_${YearMonth.from(need.to)}")))),
    )

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        val (from, to) = SPAN.find(artifact.retrieval.requestUrl)?.destructured ?: return emptyList()
        val first = YearMonth.parse(from)
        val last = YearMonth.parse(to)
        return resources(artifact).orEmpty().filter { resource ->
            val named = MONTHLY.matchEntire(resource.name)?.let { yearMonth(it.groupValues[1], it.groupValues[2]) }
            if (named != null) named >= first && named <= last.plusMonths(1) else isHistory(resource) && first <= HISTORY_END
        }.map { SourceRequest(distribution.id, URI(it.url)) }
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val (listings, files) = artifacts.partition { "package_show" in it.retrieval.requestUrl }
        val listing = listings.singleOrNull() ?: return Interpretation(emptyList(), emptyList(), listOf(problem("stn-transfers.listing", artifacts.first(), "No single listing of the files")))
        val listed = resources(listing) ?: return unusable("stn-transfers.listing", listing, "Not the catalogue's listing of $PACKAGE")
        val added = listed.associate { it.url to it.created }

        val problems = mutableListOf<Finding>()
        fun warn(rule: String, artifact: Artifact, message: String, locator: String? = null, period: LocalDate? = null) {
            problems += problem("stn-transfers.$rule", artifact, message, locator, period = period).copy(severity = Severity.WARNING)
        }
        listed.filter { it.csv && !MONTHLY.matches(it.name) && !it.name.startsWith(HISTORY_NAME) }
            .forEach { warn("unknown-file", listing, "A file this parser does not fetch: '${it.name}'") }
        if (files.isEmpty()) {
            problems += problem("stn-transfers.no-files", listing, "The catalogue lists no file for the period asked")
            return Interpretation(emptyList(), emptyList(), problems)
        }

        val complete = mutableMapOf<YearMonth, Month>()
        val incomplete = sortedMapOf<YearMonth, Pair<Artifact, String>>()
        val unknown = mutableSetOf<String>()
        for (file in files) {
            val url = file.retrieval.requestUrl
            val created = added[url]
            if (created == null) {
                problems += problem("stn-transfers.unlisted", file, "The listing does not name $url")
                continue
            }
            val lines = lines(file) ?: run {
                problems += problem("stn-transfers.layout", file, "Not a file of transfers to the states: $url")
                null
            } ?: continue
            for ((month, stated) in lines.groupBy { it.month }) {
                val why = when {
                    created.date <= month.atEndOfMonth() -> "it was added to the catalogue on ${created.date}, before the month ended"
                    file.retrieval.retrievedAt.atZone(KNOWLEDGE_ZONE).toLocalDate() <= month.atEndOfMonth() -> "the month had not ended"
                    stated.filter { it.transfer == FPE && it.item == FPE }.none { (it.amounts?.last()?.signum() ?: 0) > 0 } ->
                        "it states nothing of the FPE in the third ten-day period"
                    else -> null
                }
                if (why != null) {
                    incomplete.putIfAbsent(month, file to why)
                    continue
                }
                val other = complete[month]
                if (other == null || compareValuesBy(Month(file, created, stated), other, { it.added }, { it.artifact.retrieval.requestUrl }) > 0) {
                    complete[month] = Month(file, created, stated)
                }
                stated.map { it.transfer }.distinct().filter { name -> TRANSFER_FUNDS.none { it.isNamed(name) } && unknown.add(name) }
                    .forEach { warn("unknown-transfer", file, "A transfer this parser does not read: '$it'") }
            }
        }
        incomplete.filterKeys { it !in complete }.forEach { (month, found) ->
            warn("incomplete", found.first, "$month is left out: ${found.second}", period = month.atDay(1))
        }

        val candidates = mutableListOf<ObservationCandidate>()
        for ((month, found) in complete.toSortedMap()) {
            for ((state, stated) in found.lines.groupBy { it.state }) {
                for (fund in TRANSFER_FUNDS) {
                    val parts = stated.filter { fund.isNamed(it.transfer) && fund.items?.invoke(it.item) != false }
                    if (parts.isEmpty()) continue
                    val series = fund.series(state)
                    val locator = "lines ${parts.joinToString(",") { "${it.number}" }}, columns 4-6"
                    val bad = parts.firstOrNull { it.amounts == null }
                    val repeated = parts.groupBy { it.item }.values.firstOrNull { it.size > 1 }
                    if (bad != null || repeated != null) {
                        val message = if (bad != null) "Line ${bad.number} has an amount that is not a number" else "'${repeated!!.first().item}' is stated twice"
                        problems += problem("stn-transfers.value", found.artifact, message, locator, series, month.atDay(1))
                        continue
                    }
                    candidates += ObservationCandidate(
                        series, ReferencePeriod.month(month), parts.flatMap { it.amounts!! }.reduce(BigDecimal::add), ValueKind.OBSERVED,
                        listOf(Evidence(found.artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                    )
                }
            }
        }
        // Coverage is claimed only where a value was read: a transfer without a line may not have been paid, or not be listed.
        val covers = candidates.groupBy { it.seriesId }.flatMap { (series, read) ->
            val runs = mutableListOf<Pair<YearMonth, YearMonth>>()
            for (month in read.map { YearMonth.from(it.period.start) }.sorted()) {
                if (runs.lastOrNull()?.second?.plusMonths(1) == month) runs[runs.lastIndex] = runs.last().first to month else runs += month to month
            }
            runs.map { StatedCoverage(series, it.first.atDay(1), it.second.atDay(1)) }
        }
        return Interpretation(candidates, covers, problems)
    }

    private class Resource(val name: String, val url: String, val created: Added, val csv: Boolean)

    /** When a file entered the catalogue, as the catalogue writes it, such as `2026-10-08T11:00:04.293035`. Such texts sort by time. */
    private class Added(val written: String, val date: LocalDate) : Comparable<Added> {
        override fun compareTo(other: Added) = written.compareTo(other.written)
    }

    private class Month(val artifact: Artifact, val added: Added, val lines: List<Line>)

    /** [amounts] is null if one of the three is not a number. */
    private class Line(val number: Int, val state: String, val month: YearMonth, val item: String, val transfer: String, val amounts: List<BigDecimal>?)

    private fun resources(listing: Artifact): List<Resource>? {
        val root = listing.json() ?: return null
        if (!root.path("success").asBoolean() || root.path("result").path("name").asText() != PACKAGE) return null
        return root.path("result").path("resources").map {
            val url = it.path("url").asText()
            val created = it.path("created").asText()
            val date = try {
                LocalDate.parse(created.take(10))
            } catch (_: DateTimeParseException) {
                return null
            }
            if (!url.startsWith("$CKAN/")) return null
            Resource(it.path("name").asText(), url, Added(created, date), it.path("format").asText() == "CSV")
        }.takeIf { it.isNotEmpty() }
    }

    /** The files of the years up to 2016. The catalogue also holds many test uploads under the same name, told apart by their address. */
    private fun isHistory(resource: Resource) = resource.name.startsWith(HISTORY_NAME) && "homologacao" !in resource.url

    /** The lines of a file, or null if it does not have the known header or a line cannot be placed. */
    private fun lines(file: Artifact): List<Line>? {
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.bytes)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            String(file.bytes, WINDOWS_1252)
        }
        val rows = text.lines().map { it.split(';') }
        if (rows.first().take(HEADER.size) != HEADER || rows.first().drop(HEADER.size).any { it.isNotEmpty() }) return null
        return rows.withIndex().drop(1).filter { (_, fields) -> fields.any { it.isNotEmpty() } }.map { (index, fields) ->
            if (fields.size < HEADER.size || fields.drop(HEADER.size).any { it.isNotEmpty() }) return null
            val state = TRANSFER_STATES[fields[0]] ?: return null
            val month = yearMonth(fields[1], fields[2]) ?: return null
            val amounts = fields.subList(3, 6).map { if (AMOUNT.matches(it)) BigDecimal(it) else null }
            Line(index + 1, state, month, fields[6].trim(), fields[7].trim(), if (null in amounts) null else amounts.filterNotNull())
        }.takeIf { it.isNotEmpty() }
    }

    private fun yearMonth(year: String, month: String): YearMonth? {
        val y = year.toIntOrNull()?.takeIf { it in 1997..2100 } ?: return null
        val m = month.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        return YearMonth.of(y, m)
    }

    private companion object {
        const val FPE = "FPE"
        const val HISTORY_NAME = "Transferencia_Estados_"
        val HISTORY_END: YearMonth = YearMonth.of(2016, 7)
        val MONTHLY = Regex("""Transferencia_Mensal_Estados_(\d{4})(\d{2})(?:\.csv)?""")
        val SPAN = Regex("""#(\d{4}-\d{2})_(\d{4}-\d{2})$""")
        val AMOUNT = Regex("""-?\d+(\.\d+)?""")
        val WINDOWS_1252: Charset = Charset.forName("windows-1252")
        val HEADER = listOf("UF", "ANO", "Mês", "1º Decêndio", "2º Decêndio", "3º Decêndio", "Item transferência", "Transferência")
    }
}
