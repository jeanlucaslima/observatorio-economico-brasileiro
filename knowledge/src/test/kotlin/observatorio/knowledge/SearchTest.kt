package observatorio.knowledge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchTest {
    private val bcb = Source("bcb", "BCB", "Banco Central do Brasil")
    private val dataset = Dataset("sgs", "SGS", "Séries temporais", "bcb")
    private val rate = Indicator("juros", "CREDIT_RATE", "Taxa de juros do crédito", "bcb", "Average lending rate")

    private fun series(id: String, title: String, vararg dimensions: Dimension) = Series(
        id, "code-$id", title, rate.id, dataset.id, Frequency.MONTHLY, Transformation.NONE, MeasurementUnit("percent", "Percent", "%"), dimensions.toList(),
    )

    private fun rank(text: String, series: Series) = rank(searchTerms(text), series, rate, bcb, dataset, bcb)

    private val brazil = Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil")
    private val saoPaulo = Dimension.geography(GeographyScheme.STATE, "35", "São Paulo")

    @Test
    fun `every accented letter has one replacement`() {
        assertEquals(ACCENTED.length, UNACCENTED.length)
        assertEquals("credito acao coracao no", folded("CRÉDITO Ação corac\u0327a\u0303o nº"))
    }

    @Test
    fun `words are separated, folded and freed of connecting words`() {
        assertEquals(listOf("divida", "governo", "usd", "brl"), searchWords(" Dívida do GOVERNO, usd/brl dívida "))
        assertEquals(listOf("de"), searchWords("de"), "unless there is nothing else")
        assertEquals(emptyList(), searchWords(null))
        assertEquals(emptyList(), searchWords("  "))
        assertFailsWith<IllegalArgumentException> { searchWords("x".repeat(201)) }
        assertFailsWith<IllegalArgumentException> { searchWords((1..13).joinToString(" ") { "w$it" }) }
    }

    @Test
    fun `each word may be found in another place, but none may be missing`() {
        val series = series("a", "Average interest rate", saoPaulo)
        assertNotNull(rank("juros sao interest central percent lending", series))
        assertNull(rank("juros parana", series))
    }

    @Test
    fun `everyday and foreign words find the official ones, in titles and names only`() {
        val unemployment = series("u", "Unemployment rate", brazil)
        assertNotNull(rank("desemprego", unemployment))
        assertNotNull(rank("desemprego brasil", unemployment))
        assertNotNull(rank("INFLAÇÃO", series("i", "IPCA, monthly change", brazil)))
        assertNull(rank("ipca", series("i", "INPC, monthly change", brazil)), "one index is not another")
        assertNull(rank("desemprego", series("x", "Something", brazil.copy(label = "Unemployment"))), "a label is not the subject")
        assertEquals(listOf(SearchTerm("selic")), searchTerms("Selic"))
        assertEquals(listOf(SearchTerm("cambio", listOf("exchange rate"))), searchTerms("câmbio"))
    }

    @Test
    fun `the word itself comes before a synonym, but a national series before both`() {
        val typed = series("z", "Seguro desemprego", brazil, brazil.copy(dimension = "x"))
        val synonym = series("a", "Unemployment", brazil)
        val state = series("b", "Desemprego", saoPaulo)
        assertEquals(listOf("z", "a", "b"), listOf(state, synonym, typed).mapNotNull { rank("desemprego", it) }.sorted().map { it.id })
    }

    @Test
    fun `orders by code, then words in the title or name, then area, then simplicity`() {
        val exact = series("z", "Zzz", saoPaulo, brazil)
        val named = series("e", "Lending in Brasil", brazil)
        val elsewhere = series("a", "Lending", brazil)
        val state = series("b", "Lending in Brasil and São Paulo", brazil.copy(label = "x"), saoPaulo)
        fun order(text: String, vararg all: Series) = all.mapNotNull { rank(text, it) }.sorted().map { it.id }
        assertEquals(listOf("e", "b", "a"), order("lending brasil", elsewhere, state, named))
        assertTrue(rank("CODE-z", exact)!! < rank("lending", named)!!)
        assertEquals(listOf("c", "d"), order("rate", series("d", "Rate", brazil), series("c", "Rate", brazil)), "ties by ID")
    }
}
