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
    /** False if the words are exactly the code of what was found. */
    val otherThanCode: Boolean,
    /** Words found neither in the title of a series nor in the name of its indicator, but only elsewhere. */
    val wordsElsewhere: Int,
    /** 0 for a country or no geography, 1 for a state, 2 for a municipality. */
    val area: Int,
    val dimensions: Int,
    /** False if a title or name begins with the first word. */
    val beginsOtherwise: Boolean,
    val length: Int,
    val id: String,
) : Comparable<SearchRank> {
    override fun compareTo(other: SearchRank) = compareValuesBy(
        this, other, { it.otherThanCode }, { it.wordsElsewhere }, { it.area }, { it.dimensions }, { it.beginsOtherwise }, { it.length }, { it.id },
    )
}

/** Ranks [series] for [words], or gives null if any word is missing from everything that describes it. */
fun rank(
    words: List<String>, series: Series, indicator: Indicator, producer: Source, dataset: Dataset, publisher: Source,
): SearchRank? = rank(
    words, listOf(series.externalCode, indicator.code), listOf(series.title, indicator.name),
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

/** Ranks [indicator] for [words], or gives null if any word is missing from everything that describes it. */
fun rank(words: List<String>, indicator: Indicator, producer: Source): SearchRank? = rank(
    words, listOf(indicator.code), listOf(indicator.name), listOfNotNull(indicator.description, producer.code, producer.name), 0, 0, indicator.id,
)

/** The first of [names] is the one whose length counts. */
private fun rank(
    words: List<String>, codes: List<String>, names: List<String>, others: List<String>, area: Int, dimensions: Int, id: String,
): SearchRank? {
    val code = codes.map(::folded)
    val name = names.map(::folded)
    val all = code + name + others.map(::folded)
    if (!words.all { word -> all.any { word in it } }) return null
    return SearchRank(
        words.joinToString(" ") !in code,
        words.count { word -> name.none { word in it } },
        area, dimensions,
        words.isNotEmpty() && name.none { it.startsWith(words.first()) },
        name.first().length, id,
    )
}
