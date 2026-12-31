package observatorio.knowledge

import java.text.Normalizer

/** Accented letters and what they are searched as, position by position. Stores that search in SQL must use the same. */
const val ACCENTED = "ÀÁÂÃÄÅÇÈÉÊËÌÍÎÏÑÒÓÔÕÖÙÚÛÜÝàáâãäåçèéêëìíîïñòóôõöùúûüýÿªº"
const val UNACCENTED = "AAAAAACEEEEIIIINOOOOOUUUUYaaaaaaceeeeiiiinooooouuuuyyao"

private val FOLDED = ACCENTED.toList().zip(UNACCENTED.toList()).toMap()
private val BETWEEN_WORDS = Regex("[\\s,;/\"()\\[\\]]+")
private val CONNECTING = setOf(
    "a", "o", "e", "as", "os", "de", "da", "do", "das", "dos", "em", "no", "na", "nos", "nas", "por", "para", "com",
    "of", "the", "and", "in", "by", "to", "for",
)
private const val MAX_TEXT = 200
private const val MAX_WORDS = 12

/** Whoever types one of [typed] also finds titles and names that contain one of [found]. All are [folded]. */
private class Synonyms(typed: String, found: String) {
    val typed = typed.split(", ").toSet()
    val found = found.split(", ")
}

/**
 * The other language, and everyday words for official ones. Only terms the catalog uses.
 *
 * Not every row works both ways: whoever types IPCA does not want other indices. Left out are words that would find
 * too much, such as "tax", which is part of "taxa", and "employment", which is part of "unemployment".
 */
private val SYNONYMS = listOf(
    Synonyms("inflacao, inflation", "inflacao, inflation, ipca, inpc"),
    Synonyms("desemprego, unemployment, desocupacao", "desemprego, unemployment, desocupacao"),
    Synonyms("juros, interest", "juros, interest"),
    Synonyms("divida, dividas, debt", "divida, debt"),
    Synonyms("credito, credit", "credito, credit"),
    Synonyms("emprestimo, emprestimos, loan, loans", "loan, credito"),
    Synonyms("inadimplencia, delinquency, default", "inadimplencia, delinquency"),
    Synonyms("renda, rendimento, rendimentos, income, earnings", "renda, rendimento, income, earnings"),
    Synonyms("salario, salarios, wage, wages", "salario, wage"),
    Synonyms("dolar, dollar, usd", "dolar, dollar, usd"),
    Synonyms("cambio", "exchange rate"),
    Synonyms("pib, gdp", "pib, gdp"),
    Synonyms("energia, eletricidade, electricity", "electricity"),
    Synonyms("exportacao, exportacoes, export, exports", "exportac, export"),
    Synonyms("importacao, importacoes, import, imports", "importac, import"),
    Synonyms("populacao, population", "populacao, population"),
    Synonyms("receita, receitas, revenue, revenues", "receita, revenue"),
    Synonyms("despesa, despesas, gasto, gastos, expenditure, spending", "despesa, gasto, expenditure, expense, spending"),
    Synonyms("combustivel, combustiveis, fuel, fuels", "combustive, fuel"),
    Synonyms("imovel, imoveis, imobiliario", "imobiliari"),
    Synonyms("previdencia", "previdenci, social security"),
    Synonyms("familia, familias, household, households", "familia, household"),
)

/**
 * The series most people mean by an everyday word, best known first.
 *
 * Dozens of series match such a word equally well, and nothing in the catalog says which one makes the news. The
 * Selic does not even match "juros". They count only for a search of nothing but that word.
 */
private val HEADLINES = listOf(
    "inflacao, inflation" to listOf("ibge-sidra-1737-2265", "ibge-sidra-1737-63"),
    "juros, interest" to listOf("bcb-sgs-432", "bcb-sgs-11"),
    "dolar, dollar, usd, cambio" to listOf("bcb-sgs-1"),
    "desemprego, unemployment, desocupacao" to listOf("ibge-sidra-4099-4099"),
    "pib, gdp" to listOf("ibge-sidra-6784-9810", "ibge-sidra-6784-9808"),
).flatMap { (words, series) -> words.split(", ").map { it to series } }.toMap()

/** IDs of the series to put first for [terms], found even if their words do not match. */
fun headlines(terms: List<SearchTerm>): List<String> = terms.singleOrNull()?.let { HEADLINES[it.word] }.orEmpty()

/** One word of a search. [synonyms] count only in titles and names, where they say what a series is about. */
data class SearchTerm(val word: String, val synonyms: List<String> = emptyList())

/** The [searchWords] of [text], each with its synonyms. */
fun searchTerms(text: String?): List<SearchTerm> = searchWords(text).map { word ->
    // What contains a synonym that contains the word is found by the word itself.
    SearchTerm(word, SYNONYMS.filter { word in it.typed }.flatMap { it.found }.distinct().filter { word !in it })
}

/** Text as it is compared in searches: without case or accents. */
fun folded(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC).map { FOLDED[it] ?: it }.joinToString("").lowercase()

/**
 * The distinct words that something must all contain to be found, [folded].
 *
 * Connecting words count only if there is nothing else, because they would exclude names in the other language.
 */
fun searchWords(text: String?): List<String> {
    if (text == null) return emptyList()
    requireReadable(text)
    require(text.length <= MAX_TEXT) { "Search text must have at most $MAX_TEXT characters" }
    val words = folded(text).split(BETWEEN_WORDS).filter { it.isNotEmpty() }.distinct()
    return words.filter { it !in CONNECTING }.ifEmpty { words }
        .also { require(it.size <= MAX_WORDS) { "Search text must have at most $MAX_WORDS words" } }
}

/**
 * Where a match belongs among all matches. Smaller is better, field by field in this order.
 *
 * Stores that search in SQL must order by the same.
 */
data class SearchRank(
    /** Position among the [headlines] of the search, or past them all. */
    val headline: Int,
    /** False if the words are exactly the code of what was found. */
    val otherThanCode: Boolean,
    /** Words found neither in the title of a series nor in the name of its indicator, even through a synonym. */
    val wordsElsewhere: Int,
    /** 0 for a country or no geography, 1 for a state, 2 for a municipality. */
    val area: Int,
    /** Words found nowhere, only a synonym of them. */
    val wordsThroughSynonyms: Int,
    val dimensions: Int,
    /** False if a title or name begins with the first word or a synonym of it. */
    val beginsOtherwise: Boolean,
    val length: Int,
    val id: String,
) : Comparable<SearchRank> {
    override fun compareTo(other: SearchRank) = compareValuesBy(
        this, other, { it.headline }, { it.otherThanCode }, { it.wordsElsewhere }, { it.area }, { it.wordsThroughSynonyms }, { it.dimensions }, { it.beginsOtherwise }, { it.length }, { it.id },
    )
}

/** Ranks [series] for [terms], or gives null if one is missing from everything that describes it. */
fun rank(
    terms: List<SearchTerm>, series: Series, indicator: Indicator, producer: Source, dataset: Dataset, publisher: Source,
): SearchRank? = rank(
    terms, headlines(terms).indexOf(series.id), listOf(series.externalCode, indicator.code), listOf(series.title, indicator.name),
    listOfNotNull(
        indicator.description, producer.code, producer.name, dataset.code, dataset.title, publisher.code, publisher.name,
        series.unit.code, series.unit.name, series.unit.symbol,
    ) + series.dimensions.map { it.label },
    series.dimensions.filter { it.dimension == Dimension.GEOGRAPHY }.maxOfOrNull {
        when (it.scheme) {
            GeographyScheme.STATE.code -> 1
            GeographyScheme.MUNICIPALITY.code -> 2
            else -> 0
        }
    } ?: 0,
    series.dimensions.size, series.id,
)

/** Ranks [indicator] for [terms], or gives null if one is missing from everything that describes it. */
fun rank(terms: List<SearchTerm>, indicator: Indicator, producer: Source): SearchRank? = rank(
    terms, -1, listOf(indicator.code), listOf(indicator.name), listOfNotNull(indicator.description, producer.code, producer.name), 0, 0, indicator.id,
)

/** The first of [names] is the one whose length counts. [headline] is negative for all but headlines. */
private fun rank(
    terms: List<SearchTerm>, headline: Int, codes: List<String>, names: List<String>, others: List<String>, area: Int, dimensions: Int, id: String,
): SearchRank? {
    val code = codes.map(::folded)
    val name = names.map(::folded)
    val all = code + name + others.map(::folded)
    fun SearchTerm.typed() = all.any { word in it }
    fun SearchTerm.named() = name.any { text -> word in text || synonyms.any { it in text } }
    if (headline < 0 && !terms.all { it.typed() || it.named() }) return null
    return SearchRank(
        if (headline < 0) Int.MAX_VALUE else headline,
        terms.joinToString(" ") { it.word } !in code,
        terms.count { !it.named() },
        area,
        terms.count { !it.typed() },
        dimensions,
        terms.isNotEmpty() && name.none { text -> (terms.first().synonyms + terms.first().word).any(text::startsWith) },
        name.first().length, id,
    )
}
