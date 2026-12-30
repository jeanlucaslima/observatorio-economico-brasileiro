package observatorio.connectors

import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Severity
import observatorio.source.Artifact
import observatorio.source.NeedReason
import observatorio.source.SyncNeed

/** Against the catalogue's workbook as served on 2026-12-30, cut to five months: December 2000, January 2001 and August to October 2026. */
class DpfServiceTest {
    private val service = Portfolio().services.filterIsInstance<DpfService>().single()
    private val need = SyncNeed("stn-dpf-stock", "stn-dpf-stock-ckan", listOf("stn-dpf-2.1-dpf"), LocalDate.parse("2000-12-01"), LocalDate.parse("2026-12-30"), setOf(NeedReason.REQUESTED))

    private fun read(bytes: ByteArray) = service.plan(need).single().let { group ->
        service.interpret(listOf(Artifact(Retrieval("r", "stn-dpf-stock", "stn-dpf-stock-ckan", Instant.parse("2026-12-30T04:00:00Z"), group.requests.single().uri.toString(), "h"), bytes)))
    }

    @Test
    fun `asks for the one workbook, for every line`() {
        val group = service.plan(need).single()
        assertEquals(DPF_LINES.size, group.seriesIds.size)
        assertEquals(true, group.requests.single().uri.toString().endsWith("/resource/0402cb77-5e4c-4414-966f-0e87d802a29a/download/estoque-da-divida-publica-federal.xlsx"))
    }

    @Test
    fun `tells lines with the same name apart by their block, and leaves empty cells empty`() {
        val result = read(dpfWorkbook())
        assertEquals(emptyList(), result.problems)
        fun values(key: String) = result.candidates.filter { it.seriesId == "stn-dpf-2.1-$key" }.associate { it.period.start.toString() to it.value!!.toPlainString() }
        assertEquals(mapOf("2000-12-01" to "653.55906729339995", "2001-01-01" to "660.794689113", "2001-02-01" to "9500.5713774136602"), values("dpf"))
        // LTN held by the public, not the Banco Central's line of the same name further down.
        assertEquals(mapOf("2001-02-01" to "1251.90786949935"), values("dpmfi-ltn"))
        assertEquals(LocalDate.parse("2001-02-01") to LocalDate.parse("2001-02-01"), result.covers.single { it.seriesId == "stn-dpf-2.1-dpmfi-ltn" }.let { it.from to it.to })
        assertEquals("2.1!D7", result.candidates.single { it.seriesId == "stn-dpf-2.1-dpf" && it.period.start.monthValue == 2 }.evidence.single().locator)
        assertEquals("2001-02-28", result.candidates.first { it.period.start.monthValue == 2 }.period.end.toString())
    }

    @Test
    fun `refuses another unit, a gap in the months, or a start it does not expect`() {
        listOf(dpfWorkbook(unit = "(R\$ Milhões)"), dpfWorkbook(months = listOf("Dez/00", "Jan/01", "Mar/01")), dpfWorkbook(months = listOf("Jan/01", "Fev/01", "Mar/01"))).forEach {
            val result = read(it)
            assertEquals(0 to 0, result.candidates.size to result.covers.size)
            assertEquals(Severity.ERROR, result.problems.single().severity)
        }
    }
}

private fun dpfWorkbook(unit: String = "(R\$ Bilhões)", months: List<String> = listOf("Dez/00", "Jan/01", "Fev/01")): ByteArray {
    val lines = listOf(
        7 to ("DPF EM PODER DO PÚBLICO" to listOf("653.55906729339995", "660.794689113", "9500.5713774136602")), 9 to ("DPMFi" to listOf("510.69759999999997", "512.91916000000003", "9139.0954648965599")),
        10 to ("Tesouro Nacional" to listOf(null, null, null)), 11 to ("   LFT " to listOf(null, null, "4926.8827745355602")), 12 to ("   LTN" to listOf(null, null, "1251.90786949935")),
        13 to ("   NTN-B" to listOf(null, null, "2121.14415831719")), 14 to ("   NTN-B1" to listOf(null, null, "19.904331911130001")), 15 to ("   NTN-C" to listOf(null, null, "82.142244484040006")),
        17 to ("   NTN-F" to listOf(null, null, "720.98924068674")), 20 to ("   Demais" to listOf(null, null, "13.357926494100001")),
        24 to ("DPFe ¹" to listOf("142.86146729339998", "147.875529113", "361.47591251710003")), 25 to ("Dívida Mobiliária" to listOf("105.5177093448", "109.3933436797", "312.99029980792")),
        30 to ("   Demais" to listOf("3.8770869485999997", "3.8500333351", null)), 31 to (" Dívida Contratual" to listOf("37.3437579486", "38.482185433299996", "48.485612709180003")),
        36 to ("DPMFi EM PODER DO BANCO CENTRAL" to listOf("130.90119000000001", "138.75323", "2997.4477427934999")), 37 to ("    LTN" to listOf(null, null, "621.71358864223998")),
        41 to ("    Demais" to listOf(null, null, "8.1170969999999997E-5")), 44 to ("¹ Valores da DPFe convertidos de todas as moedas para US$" to listOf(null, null, null)),
    )
    val columns = listOf("B", "C", "D")
    val rows = """<row r="2">${text("A2", "ANEXO 2.1 - ESTOQUE DA DPF")}</row><row r="3">${text("A3", "                    ")}${text("D3", unit)}</row>""" +
        """<row r="5">${months.mapIndexed { i, month -> text("${columns[i]}5", month) }.joinToString("")}</row>""" +
        lines.joinToString("") { (row, line) ->
            """<row r="$row">${text("A$row", line.first)}${line.second.mapIndexed { i, v -> if (v == null) """<c r="${columns[i]}$row" s="2"/>""" else number("${columns[i]}$row", v) }.joinToString("")}</row>"""
        }
    return sheetWorkbook("2.1", rows)
}
