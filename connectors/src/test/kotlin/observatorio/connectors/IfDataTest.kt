package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import observatorio.knowledge.InstitutionScheme
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.MissingReason
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.knowledge.ValueKind
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SourceRequest
import observatorio.source.SourceServiceContract
import observatorio.source.SyncNeed

private const val BB = "bcb-ifdata-c0080329"

/** Synthetic files in the shape of those read on 2026-12-31, of the quarters 2026-03 and 2026-06, between which the shape changed. */
class IfDataServiceTest : SourceServiceContract() {
    override val service = Portfolio().services.filterIsInstance<IfDataService>().single()
    override val need = SyncNeed(
        "bcb-ifdata", "bcb-ifdata-quarters", listOf("$BB-total-assets"), LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31"), setOf(NeedReason.REQUESTED),
    )
    override val retrievedAt: Instant = Instant.parse("2026-12-31T12:00:00Z")

    private var change: (String, String) -> String = { _, body -> body }

    override fun answer(request: SourceRequest): ByteArray {
        val address = request.uri.toString().substringBefore('#')
        val name = address.substringAfterLast('/').removeSuffix(".json")
        return change(name, body(name)).toByteArray()
    }

    private fun body(name: String): String {
        if (name == "relatorios2025a2030") {
            return listOf("202603", "202606").joinToString(",", "[", "]") { q ->
                val names = listOf("cadastro${q}_1005", "cadastro${q}_1006", "cadastro${q}_1009", "info$q", "dados${q}_1", "dados${q}_5")
                val files = names.joinToString(",") { """{"f":"ifdata_2025_2030//$q/$it.json"}""" }
                val columns = IF_COLUMNS.indices.joinToString(",") { """{"ifd":${it + 1},"a":${IF_COLUMNS[it].additive}}""" }
                """{"dt":$q,"files":[$files,{"f":"x//trel.json","trel":{"n":"Resumo","s":[{"id":1009}],"c":[$columns]}}]}"""
            }
        }
        val quarter = Regex("\\d{6}").find(name)!!.value
        // Until March 2026 a group's code was written as eight digits.
        fun group(code: Int) = if (quarter == "202603") "%08d".format(code) else "C%07d".format(code)
        fun row(number: Long, name: String, segment: String, financial: String, prudential: String) =
            """{"c0":"$number","c1":"$quarter","c2":"$name","c12":"$segment","c14":"$financial","c15":"$prudential","c33":"ignored"}"""
        return when {
            name.endsWith("_1009") -> listOf(
                row(1000080329, "BB - PRUDENCIAL", "S1", group(49906), group(80329)), row(1000080738, "CAIXA - PRUDENCIAL", "S1", "", group(80738)),
                row(309024, "CREMGE", "S3", "", ""), row(999, "SMALL", "S5", "", ""),
            )
            name.endsWith("_1005") -> listOf(row(49906, "BB", "S1", group(49906), group(80329)), row(999, "SMALL", "S5", "", ""))
            name.endsWith("_1006") -> listOf(row(0, "BCO DO BRASIL S.A.", "S1", group(49906), group(80329)), row(999, "SMALL", "S5", "", ""))
            name.startsWith("info") -> IF_COLUMNS.mapIndexed { i, column ->
                val file = if (column.id == "basel-ratio" && quarter == "202606") 5 else 1
                """{"id":${i + 1},"n":"${column.name}","a":$file,"lid":${100 + i}}"""
            }
            name.endsWith("_1") -> return """{"id":1,"values":[{"e":1000080329,"v":[{"i":100,"v":2500000000000.12},{"i":7,"v":1},{"i":101,"v":null},{"i":107,"v":0.15}]}]}"""
            else -> return """{"id":5,"values":[{"e":1000080329,"v":[{"i":107,"v":0.16}]}]}"""
        }.joinToString(",", "[", "]")
    }

    private fun quarter(name: String) = service.plan(need).single { it.requests.single().uri.fragment == name }.let { service.interpret(fetch(it)) }

    @Test
    fun `asks for the files the list names, one quarter at a time`() {
        val groups = service.plan(need)
        assertEquals(listOf("202603", "202606", "202609", "202612"), groups.map { it.requests.single().uri.fragment })
        val asked = fetch(groups[1]).map { it.retrieval.requestUrl.orEmpty() }
        assertEquals(7, asked.size)
        assertContains(asked, "https://www3.bcb.gov.br/ifdata/rest/arquivos?nomeArquivo=ifdata_2025_2030//202606/cadastro202606_1009.json#202606")
        assertEquals(1, fetch(groups[2]).size, "the list has no such quarter")
    }

    @Test
    fun `reads figures exactly, whichever file a quarter keeps them in`() {
        listOf("202603" to "0.15", "202606" to "0.16").forEach { (quarter, ratio) ->
            val result = quarter(quarter)
            val read = result.candidates.associateBy { it.seriesId }
            assertEquals("2500000000000.12", read.getValue("$BB-total-assets").value!!.toPlainString())
            assertEquals("/values/0/v/0/v", read.getValue("$BB-total-assets").evidence.single().locator)
            assertEquals(ratio, read.getValue("$BB-basel-ratio").value!!.toPlainString())
        }
        assertEquals(listOf("2026-04-01" to "2026-06-30"), quarter("202606").candidates.map { "${it.period.start}" to "${it.period.end}" }.distinct())
    }

    @Test
    fun `an institution listed without a figure is recorded as missing, by its row in the register`() {
        val read = quarter("202606").candidates.associateBy { it.seriesId }
        listOf("$BB-credit-portfolio", "bcb-ifdata-c0080738-total-assets", "bcb-ifdata-00309024-total-assets").forEach {
            assertEquals(ValueKind.MISSING to MissingReason.NOT_STATED, read.getValue(it).run { kind to missingReason })
        }
        assertEquals("/1", read.getValue("bcb-ifdata-c0080738-total-assets").evidence.single().locator)
        assertNull(read["bcb-ifdata-c0080075-total-assets"], "nothing is claimed of one the register does not list")
        assertEquals(3 * IF_COLUMNS.size, read.size)
    }

    @Test
    fun `tells groups, institutions and companies apart, however a quarter writes their codes`() {
        val before = quarter("202603").registers
        val after = quarter("202606").registers
        assertEquals(before.map { register -> register.institutions.map { it.id } }, after.map { register -> register.institutions.map { it.id } })
        val (prudential, financial, individual) = after
        val group = "bcb-prudential-conglomerate-C0080329"
        assertEquals(group to emptyList(), prudential.statements.first().run { institutionId to groupIds })
        assertEquals("S1", prudential.statements.first().attributes[InstitutionStatement.SEGMENT])
        assertEquals("bcb-financial-conglomerate-C0049906" to listOf(group), financial.statements.first().run { institutionId to groupIds })
        assertEquals("bcb-institution-00000000" to listOf("bcb-financial-conglomerate-C0049906", group), individual.statements.first().run { institutionId to groupIds })
        assertEquals("cnpj-root-00000000", individual.institutions.single { it.id == "bcb-institution-00000000" }.legalEntityId)
    }

    @Test
    fun `an unpublished quarter claims nothing but that it is not there`() {
        val result = quarter("202609")
        assertEquals(emptyList(), result.candidates)
        assertEquals("2026-07-01", result.covers.first().from.toString())
        assertEquals(emptyList(), quarter("202612").covers, "the quarter had not ended")
    }

    @Test
    fun `refuses a text served in place of a file, and anything unlike what it knows`() {
        fun refused(file: String, body: (String) -> String): String {
            change = { name, usual -> if (name == file) body(usual) else usual }
            val result = quarter("202606")
            assertEquals(0, result.candidates.size + result.covers.size, file)
            return result.problems.single { it.severity == Severity.ERROR }.ruleId
        }
        assertEquals("bcb-ifdata.values", refused("dados202606_1") { "Erro interno" })
        assertEquals("bcb-ifdata.values", refused("dados202606_1") { it.dropLast(20) })
        assertEquals("bcb-ifdata.values", refused("dados202606_1") { it.replace("\"id\":1", "\"id\":2") })
        assertEquals("bcb-ifdata.register", refused("cadastro202606_1009") { "Erro interno" })
        assertEquals("bcb-ifdata.register", refused("cadastro202606_1009") { it.replace("202606", "202603") })
        assertEquals("bcb-ifdata.register", refused("cadastro202606_1009") { it.replace("\"c15\":\"C0080329\"", "\"c15\":\"C0080330\"") })
        assertEquals("bcb-ifdata.info", refused("info202606") { "{}" })
        assertEquals("bcb-ifdata.list", refused("relatorios2025a2030") { "Erro interno" })
    }

    @Test
    fun `a column that is gone or marked otherwise is an error, and the others are read`() {
        change = { name, body -> if (name == "info202606") body.replace("Ativo Total", "Ativo") else body }
        val result = quarter("202606")
        assertEquals(listOf("bcb-ifdata.column"), result.problems.filter { it.severity == Severity.ERROR }.map { it.ruleId })
        assertTrue(result.candidates.isNotEmpty() && result.candidates.none { it.seriesId.endsWith("total-assets") })
        change = { name, body -> if (name == "relatorios2025a2030") body.replace("\"ifd\":8,\"a\":false", "\"ifd\":8,\"a\":true") else body }
        assertEquals("bcb-ifdata.additive", quarter("202606").problems.first { it.severity == Severity.ERROR }.ruleId)
    }

    @Test
    fun `says which institutions of the segments it reads have no series`() {
        change = { name, body -> if (name == "cadastro202606_1009") body.replace("\"SMALL\",\"c12\":\"S5\"", "\"SMALL\",\"c12\":\"S2\"") else body }
        assertContains(quarter("202606").problems.single { it.severity == Severity.WARNING }.message, "SMALL (bcb-institution-00000999, S2)")
    }

    @Test
    fun `notes entities with values that no register lists`() {
        change = { name, body -> if (name == "dados202606_1") body.replace("{\"e\":1000080329", "{\"e\":5,\"v\":[]},{\"e\":1000080329") else body }
        assertContains(quarter("202606").problems.single().message, "1 entities with values are in no register")
    }

    @Test
    fun `knows every group and institution of the three largest segments once`() {
        assertEquals(87, IF_ENTITIES.map { it.id }.distinct().size)
        assertEquals(70, IF_ENTITIES.count { it.scheme == InstitutionScheme.BCB_PRUDENTIAL_CONGLOMERATE })
    }

    private fun assertContains(list: List<String>, element: String) = assertTrue(element in list, "$list")
}
