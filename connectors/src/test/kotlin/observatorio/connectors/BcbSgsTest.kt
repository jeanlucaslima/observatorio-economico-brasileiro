package observatorio.connectors

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Frequency
import observatorio.knowledge.Retrieval
import observatorio.source.Artifact
import observatorio.source.Interpretation
import observatorio.source.NeedReason
import observatorio.source.SyncNeed

class BcbSgsTest {
    private val entries = SGS_SERIES.associateBy { it.code }

    private fun unit(code: Int) = entries.getValue(code).unit.code

    private fun dimensions(code: Int) = entries.getValue(code).let { entry -> (entry.geography + entry.dimensions).map { it.code } }

    @Test
    fun `each code is listed once, and shared indicators tell their series apart`() {
        assertEquals(SGS_SERIES.size, entries.size)
        assertEquals(731, SGS_SERIES.size)
        val identities = SGS_SERIES.map { entry -> Triple(entry.indicator.id, entry.frequency, (entry.geography + entry.dimensions).map { it.code }.toSet()) }
        assertEquals(identities.size, identities.toSet().size)
        assertEquals(SGS_SERIES.map { it.indicator }.distinct().size, SGS_SERIES.map { it.indicator.id }.distinct().size)
    }

    /** Series 4513 and 13762 were registered without a sector, and a series cannot change what it measures. */
    @Test
    fun `every fiscal series says which part of the public sector it measures`() {
        val fiscal = SGS_SERIES.filter { entry -> listOf("public-sector-", "public-net-debt", "general-government-", "gross-government-").any(entry.indicator.id::startsWith) }
        assertEquals(143, fiscal.size)
        assertEquals(listOf(4513, 13762), fiscal.filter { entry -> entry.dimensions.none { it.dimension == "institutional-sector" } }.map { it.code }.sorted())
    }

    @Test
    fun `monthly series start on the first day of a month`() {
        assertEquals(emptyList(), SGS_SERIES.filter { it.frequency == Frequency.MONTHLY && it.from.dayOfMonth != 1 }.map { it.code })
        assertEquals(LocalDate.parse("1994-07-01"), entries.getValue(1788).from)
    }

    /** Read from the excerpt of series 3684 as served on 2026-12-30. */
    @Test
    fun `a quarterly value covers its quarter, and one of the running quarter is left out`() {
        val service = Portfolio().services.filterIsInstance<SgsService>().single()
        fun read(retrievedAt: String): Interpretation {
            val need = SyncNeed("bcb-sgs", "bcb-sgs-api", listOf("bcb-sgs-3684"), LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31"), setOf(NeedReason.REQUESTED))
            val url = service.plan(need).single().requests.single().uri.toString()
            val bytes = javaClass.getResourceAsStream("/recorded/sgs-3684-2026.json")!!.readBytes()
            return service.interpret(listOf(Artifact(Retrieval("r", "bcb-sgs", "bcb-sgs-api", Instant.parse(retrievedAt), url, "h", httpStatus = 200), bytes)))
        }
        val whole = read("2026-12-30T12:00:00Z")
        assertEquals(listOf("2026-01-01/2026-03-31", "2026-04-01/2026-06-30", "2026-07-01/2026-09-30"), whole.candidates.map { "${it.period.start}/${it.period.end}" })
        assertEquals(BigDecimal("424019.11"), whole.candidates.last().value)
        val early = read("2026-09-15T12:00:00Z")
        assertEquals(2, early.candidates.size)
        assertEquals(LocalDate.parse("2026-06-30"), early.covers.single().to)
    }

    @Test
    fun `quarterly series start on the first day of a quarter`() {
        assertEquals(emptyList(), SGS_SERIES.filter { it.frequency == Frequency.QUARTERLY && (it.from.dayOfMonth != 1 || it.from.monthValue % 3 != 1) }.map { it.code })
    }

    @Test
    fun `codes carry the unit and the dimensions of their source`() {
        assertEquals("brl-thousand", unit(27791))
        assertEquals("brl-million", unit(4649))
        assertEquals("usd-million", unit(4538))
        assertEquals("percentage-points", unit(20809))
        assertEquals("index-1994-06", unit(11752))
        assertEquals("index", unit(24364))
        assertEquals(listOf("BR", "individuals", "non-earmarked"), dimensions(20740))
        assertEquals(listOf("BR", "federal-government-and-central-bank"), dimensions(4639))
        assertEquals(listOf("35", "seasonally-adjusted"), dimensions(25394))
        assertEquals(listOf("43", "seasonally-adjusted"), dimensions(25404))
        assertEquals(listOf("BR", "individuals", "non-earmarked", "credit-card-revolving"), dimensions(22022))
        assertEquals(listOf("BR", "ex3"), dimensions(27839))
        assertEquals(listOf("BR", "metal", "usd"), dimensions(29040))
        assertEquals(listOf("BR", "state-owned-companies"), dimensions(4509))
        assertEquals(listOf("BR", "all", "seasonally-adjusted"), dimensions(28784))
        assertEquals(listOf("BR", "health-social", "unadjusted"), dimensions(28782))
        assertEquals("brl-million-latest-month-prices", unit(29025))
        assertEquals(listOf("BR", "constant-ipca", "seasonally-adjusted"), dimensions(29027))
        assertEquals("brl-per-eur", unit(21619))
        assertEquals("months", unit(20924))
        assertEquals(listOf("BR", "legal-entities", "micro-small-medium"), dimensions(27701))
        assertEquals(listOf("BR", "individuals", "non-earmarked", "payroll-deducted-personal-inss"), dimensions(20578))
        assertEquals(listOf("BR", "foreign"), dimensions(12150))
        assertEquals(listOf("BR", "social-security"), dimensions(7854))
        assertEquals(listOf("BR", "state-governments-state-owned-companies"), dimensions(4614))
        assertEquals(listOf("BR", "federal-government", "external"), dimensions(4491))
    }

    @Test
    fun `a part of the balance of payments says which part it is, and its total does not`() {
        assertEquals(listOf("BR"), dimensions(22969))
        assertEquals(listOf("BR", "travel"), dimensions(22742))
        assertEquals("services-debit", entries.getValue(22742).indicator.id)
        assertEquals(entries.getValue(22719).indicator, entries.getValue(22740).indicator)
        assertEquals(listOf("BR", "direct-investment", "distributed-profits-and-dividends"), dimensions(22812))
        assertEquals(listOf("BR", "liabilities", "debt-securities", "abroad"), dimensions(22945))
    }

    @Test
    fun `new lending of a modality has the dimensions of its balance`() {
        assertEquals("credit-new-lending", entries.getValue(20644).indicator.id)
        assertEquals(listOf("BR", "legal-entities", "non-earmarked", "overdraft"), dimensions(20644))
        for ((lending, balance) in listOf(20666 to 20574, 20673 to 20581, 20701 to 20609, 20704 to 20612)) assertEquals(dimensions(balance), dimensions(lending))
        assertEquals(listOf("BR", "individuals", "earmarked", "bndes"), dimensions(20708))
        assertEquals(listOf("BR", "non-earmarked", "seasonally-adjusted"), dimensions(24442))
    }

    /** The source numbers the states by name, not by IBGE code. */
    @Test
    fun `each state series is of the state the source names`() {
        assertEquals(81, SGS_SERIES.count { it.code in 14002..14055 || it.code in 15925..15951 })
        assertEquals(listOf("12", "individuals"), dimensions(14002))
        assertEquals(listOf("53", "individuals"), dimensions(14008))
        assertEquals(listOf("31", "legal-entities"), dimensions(14041))
        assertEquals(listOf("35", "legal-entities"), dimensions(14053))
        assertEquals(listOf("17"), dimensions(15951))
    }
}
