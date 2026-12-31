package observatorio.connectors

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.JsonNode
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
import observatorio.knowledge.Indicator
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionScheme
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Severity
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
import observatorio.source.RegisterReading
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/** The registers of IF.data. Each is a consolidation scope of its own: figures of two of them must never be added. */
internal enum class IfRegister(val number: Int, val label: String) {
    PRUDENTIAL(1009, "Prudential conglomerates and independent institutions"),
    FINANCIAL(1005, "Financial conglomerates and independent institutions"),
    INDIVIDUAL(1006, "Individual institutions"),
    ;

    /** As statements name it. */
    val id = "bcb-ifdata-$number"
    val dimension = Dimension(Dimension.CONSOLIDATION, "bcb-ifdata-register", "$number", label)
}

/**
 * A column of the report "Resumo". [name] is the publisher's. It is found by that name in each quarter's own files,
 * since the file that holds a column changes from quarter to quarter. [additive] must be what the publisher marks.
 */
internal data class IfColumn(val id: String, val name: String, val title: String, val description: String, val unit: MeasurementUnit, val additive: Boolean = true) {
    val indicator = Indicator("ifdata-$id", "IFDATA_${id.uppercase().replace('-', '_')}", name, BCB.id, description)
}

private val REAIS = MeasurementUnit("brl", "Reais", "R$")

internal val IF_COLUMNS = listOf(
    IfColumn("total-assets", "Ativo Total", "Total assets", "Total assets of one institution or group, as IF.data gives them", REAIS),
    IfColumn("credit-portfolio", "Carteira de Crédito", "Credit portfolio", "Loans, leases and other credit operations of one institution or group (IF.data)", REAIS),
    IfColumn("securities", "Títulos e Valores Mobiliários", "Securities", "Securities held by one institution or group, without derivatives (IF.data)", REAIS),
    IfColumn("liabilities", "Passivo Exigível", "Liabilities", "Liabilities to third parties of one institution or group (IF.data)", REAIS),
    IfColumn("funding", "Captações", "Funding", "Deposits, repurchase agreements, notes and borrowings of one institution or group (IF.data)", REAIS),
    IfColumn("equity", "Patrimônio Líquido", "Equity", "Equity of one institution or group, with the result of the current half-year (IF.data)", REAIS),
    IfColumn(
        "net-income", "Lucro Líquido", "Net income since the half-year began",
        "Net income of one institution or group, accumulated from January to the quarter's end in the first half-year and from July in the second. The second " +
            "and fourth quarters therefore include the one before (IF.data)",
        REAIS,
    ),
    IfColumn(
        "basel-ratio", "Índice de Basileia", "Basel ratio", "Regulatory capital as a share of risk-weighted assets of one institution or group, where 0.15 means 15% (IF.data)",
        MeasurementUnit("ratio", "Ratio, where 1 is 100%", "ratio"), additive = false,
    ),
)

/** An institution or group whose figures we read. [name] is only for titles: the registers say what it was called when. */
internal data class IfEntity(val scheme: InstitutionScheme, val code: String, val name: String) {
    val id = scheme.id(code)
}

/** Those of the three largest segments. The others are named by the registers, and have no series yet. */
internal val IF_ENTITIES: List<IfEntity> by lazy {
    checkNotNull(IfDataService::class.java.getResource("/ifdata/institutions-s1-s3.tsv")).readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
        val (scheme, code, name) = line.split('\t')
        IfEntity(InstitutionScheme.entries.single { it.code == scheme }, code, name)
    }
}

internal val IF_SEGMENTS = setOf("S1", "S2", "S3")

internal fun ifSeriesId(entity: IfEntity, column: IfColumn) = "bcb-ifdata-${entity.code.lowercase()}-${column.id}"

/** About nine weeks after March, June and September, and later after December. Our estimate, from the dates the files state. */
internal val IF_PUBLICATION = AfterPeriodEnds(Duration.ofDays(55), Duration.ofDays(100), KNOWLEDGE_ZONE)

/** Accounts follow another chart from this quarter on, so earlier ones would be other series. */
internal val IF_START: LocalDate = LocalDate.of(2025, 1, 1)

private const val REST = "https://www3.bcb.gov.br/ifdata/rest"

/** The licence is the one the Banco Central's open data catalogue states for IFData. */
private val IFDATA = Dataset(
    "bcb-ifdata", "IFDATA", "IF.data: dados selecionados de instituições financeiras", BCB.id, "https://www3.bcb.gov.br/ifdata/", "ODbL",
)

/** Selected figures of each financial institution, from the files that the query page itself reads. */
internal fun ifData(url: String = REST): PortfolioPart {
    val dataset = IFDATA
    val distribution = Distribution("bcb-ifdata-quarters", dataset.id, "The JSON files of each quarter, as the query page reads them", "$url/relatorios2025a2030")
    val described = IF_ENTITIES.flatMap { entity -> IF_COLUMNS.map { entity to it } }
    return PortfolioPart(
        datasets = listOf(dataset),
        distributions = listOf(
            distribution,
            Distribution("bcb-ifdata-files", IFDATA.id, "The JSON files that the query page reads", "https://www3.bcb.gov.br/ifdata/rest/relatorios2025a2030"),
            // The page builds the CSV in the browser and adds up the totals by segment itself: the Banco Central does not state them.
            Distribution("bcb-ifdata-page-exports", IFDATA.id, "CSV files made by the query page, for checking a reader. Not data", IFDATA.url),
        ),
        indicators = IF_COLUMNS.map { it.indicator },
        series = described.map { (entity, column) ->
            Series(
                ifSeriesId(entity, column), "${IfRegister.PRUDENTIAL.number}/${entity.code}/${column.name}", "${column.title}, ${entity.name}", column.indicator.id, dataset.id,
                Frequency.QUARTERLY, Transformation.NONE, column.unit,
                BRAZIL + Dimension(Dimension.INSTITUTION, entity.scheme.code, entity.code, entity.name) + IfRegister.PRUDENTIAL.dimension,
            )
        },
        services = listOf(IfDataService(dataset, distribution, url)),
        // Some 25 MB a quarter, and new four times a year.
        onRequest = true,
    )
}

/**
 * IF.data, a quarter at a time: the list of files, three registers, the description of the columns, and two files of values.
 *
 * - Who a row is about is told by its number (`c0`) and its group codes (`c14`, `c15`), never by its name nor by `c33`:
 *   until March 2026 the files write a group's code as eight digits there, exactly like a company's.
 * - A wrong address answers 200 with a text, so every file must be JSON of the expected shape.
 * - An institution that the register lists without a figure ("NI" on the page) is recorded as missing, not left out.
 * - The totals on the page are sums the page makes. None is in the files, so none is read.
 */
class IfDataService(private val dataset: Dataset, private val distribution: Distribution, private val url: String = REST) : SourceService {
    override val interpreter = Interpreter("bcb-ifdata", "1")

    private val series = IF_ENTITIES.flatMap { entity -> IF_COLUMNS.map { ifSeriesId(entity, it) } }

    override val datasets = listOf(
        DatasetDescriptor(
            dataset, listOf(DistributionDescriptor(distribution)),
            series.map {
                SeriesDescriptor(
                    it, distribution.id, EveryMonths.QUARTERLY, IF_PUBLICATION, HistoricalCoverage(IF_START),
                    // The figures of the last four quarters are published again each December.
                    RevisionPolicy(RevisionScope.Latest(5), Duration.ofDays(90)), Duration.ofDays(7),
                )
            },
        ),
    )

    override fun plan(need: SyncNeed): List<RequestGroup> {
        require(need.to >= IF_START) { "IF.data is read from $IF_START on: earlier accounts follow another chart" }
        val first = quarterOf(maxOf(need.from, IF_START))
        return generateSequence(first) { it.plusMonths(3) }.takeWhile { it <= need.to }.map { start ->
            RequestGroup(
                need.seriesIds, if (start == first) need.from else start, minOf(need.to, start.plusMonths(3).minusDays(1)),
                listOf(SourceRequest(distribution.id, URI("$url/$LIST#${key(start)}"))),
            )
        }.toList()
    }

    override fun followUps(artifact: Artifact): List<SourceRequest> {
        val (file, quarter) = described(artifact)
        if (file != LIST) return emptyList()
        val files = entry(artifact, quarter)?.path("files")?.map { it.path("f").asText() }.orEmpty()
        return wanted(quarter).mapNotNull { name -> files.find { it.endsWith("/$name.json") } }
            .map { SourceRequest(distribution.id, URI("$url/$FILE$it#$quarter")) }
    }

    private fun wanted(quarter: String) =
        IfRegister.entries.map { "cadastro${quarter}_${it.number}" } + "info$quarter" + VALUE_FILES.map { "dados${quarter}_$it" }

    private fun entry(list: Artifact, quarter: String): JsonNode? = list.json()?.takeIf { it.isArray }?.find { it.path("dt").asText() == quarter }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val list = artifacts.first()
        val quarter = described(list).second
        val period = periodOf(quarter)
        val root = list.json()
        if (root == null || !root.isArray || root.isEmpty || root.any { !it.path("dt").isInt }) return unusable("bcb-ifdata.list", list, "Not a list of quarters")
        // The list has every quarter there is, so one it leaves out is not published yet.
        val ended = period.end < list.retrieval.retrievedAt.knowledgeDate()
        val covers = if (ended) series.map { StatedCoverage(it, period.start, period.start) } else emptyList()
        val entry = entry(list, quarter) ?: return Interpretation(emptyList(), covers)

        val files = artifacts.drop(1).associateBy { described(it).first.substringAfterLast('/').removeSuffix(".json") }
        wanted(quarter).find { it !in files }?.let { return unusable("bcb-ifdata.files", list, "The list of $quarter has no file $it") }

        val problems = mutableListOf<Finding>()
        val registers = IfRegister.entries.map { register ->
            val file = files.getValue("cadastro${quarter}_${register.number}")
            readRegister(register, period, quarter, file) ?: return unusable("bcb-ifdata.register", file, "Not a register of $quarter as we know it")
        }
        val prudential = registers.single { it.reading.register == IfRegister.PRUDENTIAL.id }

        val info = files.getValue("info$quarter")
        val places = info.json()?.takeIf { it.isArray }?.associateBy { it.path("id").asInt() } ?: return unusable("bcb-ifdata.info", info, "Not a description of columns")
        val report = entry.path("files").map { it.path("trel") }
            .find { it.path("n").asText() == REPORT && it.path("s").any { scope -> scope.path("id").asInt() == IfRegister.PRUDENTIAL.number } }
            ?: return unusable("bcb-ifdata.report", list, "$quarter has no report '$REPORT' for register ${IfRegister.PRUDENTIAL.number}")
        val columns = IF_COLUMNS.mapNotNull { column ->
            val found = report.path("c").mapNotNull { stated -> places[stated.path("ifd").asInt()]?.let { stated to it } }.filter { (_, place) -> place.path("n").asText().trim() == column.name }
            val (stated, place) = found.singleOrNull() ?: (null to null)
            val file = place?.path("a")?.asInt()
            when {
                stated == null || place == null -> problems += problem("bcb-ifdata.column", info, "$quarter has ${found.size} columns '${column.name}' in '$REPORT'")
                stated.path("a").asBoolean() != column.additive -> problems += problem("bcb-ifdata.additive", list, "'${column.name}' is marked otherwise than we know: may be added = ${stated.path("a")}")
                file !in VALUE_FILES -> problems += problem("bcb-ifdata.file", info, "'${column.name}' is in file $file, which we do not read")
                else -> return@mapNotNull Place(column, file!!, place.path("lid").asInt())
            }
            null
        }

        val numbers = prudential.numbers
        val values = VALUE_FILES.associateWith { number ->
            val file = files.getValue("dados${quarter}_$number")
            val read = try {
                readValues(file, columns.filter { it.file == number }.map { it.item }.toSet(), number)
            } catch (e: JsonProcessingException) {
                null
            }
            read ?: return unusable("bcb-ifdata.values", file, "Not a file of values as we know it: a list of entities with their items")
        }
        val candidates = IF_ENTITIES.filter { it.id in numbers }.flatMap { entity ->
            columns.map { place ->
                val file = values.getValue(place.file)
                val cell = file.cells[numbers.getValue(entity.id) to place.item]
                val value = cell?.first
                ObservationCandidate(
                    ifSeriesId(entity, place.column), period, value, if (value == null) ValueKind.MISSING else ValueKind.OBSERVED,
                    // Without a figure, the evidence is the row of the register that lists the institution all the same.
                    listOf(
                        if (cell != null) Evidence(file.artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, cell.second)
                        else Evidence(prudential.artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, prudential.places.getValue(entity.id)),
                    ),
                )
            }
        }

        val known = IF_ENTITIES.mapTo(mutableSetOf()) { it.id }
        val unknown = prudential.reading.statements.filter { it.attributes[InstitutionStatement.SEGMENT] in IF_SEGMENTS && it.institutionId !in known }
        if (unknown.isNotEmpty()) {
            problems += note(prudential.artifact, "Of the segments we read, ${unknown.size} have no series: ${unknown.joinToString { "${it.name} (${it.institutionId}, ${it.attributes[InstitutionStatement.SEGMENT]})" }}", Severity.WARNING, period)
        }
        val listed = registers.flatMapTo(mutableSetOf()) { it.numbers.values }
        val unlisted = values.getValue(VALUE_FILES.first()).entities.count { it !in listed }
        if (unlisted > 0) problems += note(files.getValue("dados${quarter}_${VALUE_FILES.first()}"), "$unlisted entities with values are in no register. They were not read", Severity.INFO, period)
        return Interpretation(candidates, covers, problems, registers = registers.map { it.reading })
    }

    private class Place(val column: IfColumn, val file: Int, val item: Int)

    /** [numbers] is how the files of values refer to each institution, and [places] where the register lists it. */
    private class ReadRegister(val artifact: Artifact, val reading: RegisterReading, val numbers: Map<String, Long>, val places: Map<String, String>)

    private fun readRegister(register: IfRegister, period: ReferencePeriod, quarter: String, artifact: Artifact): ReadRegister? {
        val rows = artifact.json()?.takeIf { it.isArray && !it.isEmpty } ?: return null
        val identities = linkedMapOf<String, Institution>()
        val numbers = linkedMapOf<String, Long>()
        val places = mutableMapOf<String, String>()
        val statements = rows.mapIndexed { i, row ->
            fun text(column: Int) = row.path("c$column").asText().trim()
            val number = text(0).toLongOrNull() ?: return null
            val name = text(2)
            if (text(1) != quarter || name.isEmpty()) return null
            val financial = group(InstitutionScheme.BCB_FINANCIAL_CONGLOMERATE, text(14)) ?: return null
            val prudential = group(InstitutionScheme.BCB_PRUDENTIAL_CONGLOMERATE, text(15)) ?: return null
            val self = when {
                register == IfRegister.PRUDENTIAL && number >= PRUDENTIAL_NUMBERS -> prudential.singleOrNull()?.takeIf { it.digits() == number - PRUDENTIAL_NUMBERS } ?: return null
                register == IfRegister.FINANCIAL && financial.singleOrNull()?.digits() == number -> financial.single()
                number in 0..MAX_ROOT -> {
                    val root = "%08d".format(number)
                    val company = Institution(InstitutionScheme.CNPJ_ROOT, root).also { identities[it.id] = it }
                    Institution(InstitutionScheme.BCB_INSTITUTION, root, company.id)
                }
                else -> return null
            }
            // The register of prudential groups also names the financial one each contains. That is not a membership.
            val groups = if (self.scheme == InstitutionScheme.BCB_PRUDENTIAL_CONGLOMERATE) emptyList() else (financial + prudential).filter { it.id != self.id }
            (groups + self).forEach { identities[it.id] = it }
            if (numbers.put(self.id, number) != null) return null
            places[self.id] = "/$i"
            InstitutionStatement(
                self.id, register.id, period, name, ArtifactPointer(artifact.retrieval.id, "/$i"), groups.map { it.id },
                ATTRIBUTES.mapValues { (_, column) -> text(column) }.filterValues { it.isNotEmpty() },
            )
        }
        return ReadRegister(artifact, RegisterReading(register.id, period, identities.values.toList(), statements), numbers, places)
    }

    /** One group, none if [text] is empty, or null if it is no group code. Both `C0080099` and `00080099` are written. */
    private fun group(scheme: InstitutionScheme, text: String): List<Institution>? {
        if (text.isEmpty()) return emptyList()
        val number = text.removePrefix("C").takeIf { it.length in 7..8 }?.toIntOrNull()?.takeIf { it in 1..9_999_999 } ?: return null
        return listOf(Institution(scheme, "C%07d".format(number)))
    }

    private fun Institution.digits() = code.removePrefix("C").toLong()

    private class Values(val artifact: Artifact, val entities: List<Long>, val cells: Map<Pair<Long, Int>, Pair<BigDecimal, String>>)

    /** Reads only [items], as a stream: a file has millions of numbers. Null if it is not laid out as expected. */
    private fun readValues(artifact: Artifact, items: Set<Int>, number: Int): Values? = JsonFactory().createParser(artifact.bytes).use { json ->
        val entities = mutableListOf<Long>()
        val cells = mutableMapOf<Pair<Long, Int>, Pair<BigDecimal, String>>()
        var id: Int? = null
        if (json.nextToken() != JsonToken.START_OBJECT) return null
        while (json.nextToken() == JsonToken.FIELD_NAME) {
            val field = json.currentName()
            json.nextToken()
            when (field) {
                "id" -> id = json.intValue
                "values" -> {
                    if (json.currentToken() != JsonToken.START_ARRAY) return null
                    while (json.nextToken() == JsonToken.START_OBJECT) {
                        var entity: Long? = null
                        while (json.nextToken() == JsonToken.FIELD_NAME) {
                            val inner = json.currentName()
                            json.nextToken()
                            if (inner == "e") {
                                entity = json.longValue
                            } else if (inner == "v") {
                                val owner = entity ?: return null
                                if (json.currentToken() != JsonToken.START_ARRAY) return null
                                var position = 0
                                while (json.nextToken() == JsonToken.START_OBJECT) {
                                    var item: Int? = null
                                    var value: BigDecimal? = null
                                    while (json.nextToken() == JsonToken.FIELD_NAME) {
                                        val name = json.currentName()
                                        val token = json.nextToken()
                                        if (name == "i") item = json.intValue
                                        if (name == "v" && token.isNumeric && item in items) value = json.decimalValue
                                        json.skipChildren()
                                    }
                                    if (item in items && value != null && cells.put(owner to item!!, value to "/values/${entities.size}/v/$position/v") != null) return null
                                    position++
                                }
                            } else {
                                json.skipChildren()
                            }
                        }
                        entities += entity ?: return null
                    }
                    if (json.currentToken() != JsonToken.END_ARRAY) return null
                }
                else -> json.skipChildren()
            }
        }
        Values(artifact, entities, cells).takeIf { id == number && entities.isNotEmpty() && entities.distinct().size == entities.size }
    }

    private fun note(artifact: Artifact, message: String, severity: Severity, period: ReferencePeriod) = Finding(
        "bcb-ifdata.institutions", QualityDimension.COMPLETENESS, severity, dataset.id, message, periodStart = period.start, evidence = listOf(ArtifactPointer(artifact.retrieval.id)),
    )

    /** The file an artifact is, and the quarter it was asked for, which our own addresses carry after the `#`. */
    private fun described(artifact: Artifact): Pair<String, String> {
        val (address, quarter) = artifact.retrieval.requestUrl.split('#').also { check(it.size == 2) { "Not an IF.data request" } }
        return address.removePrefix("$url/").removePrefix(FILE) to quarter
    }

    private fun quarterOf(day: LocalDate): LocalDate = LocalDate.of(day.year, (day.monthValue - 1) / 3 * 3 + 1, 1)

    /** A quarter is named by its last month. */
    private fun key(start: LocalDate) = start.plusMonths(2).let { "%d%02d".format(it.year, it.monthValue) }

    private fun periodOf(quarter: String): ReferencePeriod {
        val start = LocalDate.of(quarter.take(4).toInt(), quarter.drop(4).toInt(), 1).minusMonths(2)
        return ReferencePeriod(start, start.plusMonths(3).minusDays(1))
    }

    private companion object {
        const val LIST = "relatorios2025a2030"
        const val FILE = "arquivos?nomeArquivo="
        const val REPORT = "Resumo"

        /** The numbers of prudential groups in the files of values are their codes plus this. */
        const val PRUDENTIAL_NUMBERS = 1_000_000_000L
        const val MAX_ROOT = 99_999_999L

        /** The Basel ratio moved from the first to the second in the middle of 2026. */
        val VALUE_FILES = listOf(1, 5)
        val ATTRIBUTES = linkedMapOf(InstitutionStatement.SEGMENT to 12, "type" to 3, "control" to 7, "state" to 10, "city" to 11)
    }
}
