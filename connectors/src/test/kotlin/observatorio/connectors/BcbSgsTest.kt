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
        assertEquals(148, SGS_SERIES.size)
        val identities = SGS_SERIES.map { entry -> Triple(entry.indicator.id, entry.frequency, (entry.geography + entry.dimensions).map { it.code }.toSet()) }
        assertEquals(identities.size, identities.toSet().size)
        assertEquals(SGS_SERIES.map { it.indicator }.distinct().size, SGS_SERIES.map { it.indicator.id }.distinct().size)
    }

    /** Series 4513 and 13762 were registered without a sector, and a series cannot change what it measures. */
    @Test
    fun `every fiscal series says which part of the public sector it measures`() {
        val fiscal = SGS_SERIES.filter { entry -> listOf("public-sector-", "public-net-debt", "general-government-", "gross-government-").any(entry.indicator.id::startsWith) }
        assertEquals(32, fiscal.size)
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
    }
}
