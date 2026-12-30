package observatorio.connectors

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import observatorio.knowledge.Frequency

class BcbSgsTest {
    private val entries = SGS_SERIES.associateBy { it.code }

    private fun unit(code: Int) = entries.getValue(code).unit.code

    private fun dimensions(code: Int) = entries.getValue(code).let { entry -> (entry.geography + entry.dimensions).map { it.code } }

    @Test
    fun `each code is listed once, and shared indicators tell their series apart`() {
        assertEquals(SGS_SERIES.size, entries.size)
        assertEquals(332, SGS_SERIES.size)
        val identities = SGS_SERIES.map { entry -> Triple(entry.indicator.id, entry.frequency, (entry.geography + entry.dimensions).map { it.code }.toSet()) }
        assertEquals(identities.size, identities.toSet().size)
        assertEquals(SGS_SERIES.map { it.indicator }.distinct().size, SGS_SERIES.map { it.indicator.id }.distinct().size)
    }

    /** Series 4513 and 13762 were registered without a sector, and a series cannot change what it measures. */
    @Test
    fun `every fiscal series says which part of the public sector it measures`() {
        val fiscal = SGS_SERIES.filter { entry -> listOf("public-sector-", "public-net-debt", "general-government-", "gross-government-").any(entry.indicator.id::startsWith) }
        assertEquals(40, fiscal.size)
        assertEquals(listOf(4513, 13762), fiscal.filter { entry -> entry.dimensions.none { it.dimension == "institutional-sector" } }.map { it.code }.sorted())
    }

    @Test
    fun `monthly series start on the first day of a month`() {
        assertEquals(emptyList(), SGS_SERIES.filter { it.frequency == Frequency.MONTHLY && it.from.dayOfMonth != 1 }.map { it.code })
        assertEquals(LocalDate.parse("1994-07-01"), entries.getValue(1788).from)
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
