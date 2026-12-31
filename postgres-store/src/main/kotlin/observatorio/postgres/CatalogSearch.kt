package observatorio.postgres

import java.sql.Connection
import observatorio.knowledge.ACCENTED
import observatorio.knowledge.Dimension
import observatorio.knowledge.DimensionFacet
import observatorio.knowledge.DimensionValue
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Page
import observatorio.knowledge.SearchRank
import observatorio.knowledge.SearchTerm
import observatorio.knowledge.SeriesFilter
import observatorio.knowledge.UNACCENTED
import observatorio.knowledge.headlines
import observatorio.knowledge.searchTerms
import observatorio.knowledge.searchWords

/** Part of a statement, with the values of its parameters in order. */
internal class Fragment(val sql: String, val parameters: List<Any?> = emptyList()) {
    constructor(sql: String, vararg parameters: Any?) : this(sql, parameters.toList())
}

internal fun List<Fragment>.join(separator: String, none: String) =
    if (isEmpty()) Fragment(none) else Fragment(joinToString(separator) { it.sql }, flatMap { it.parameters })

/** The series `s` that match [filter]. */
internal fun matching(filter: SeriesFilter): Fragment = buildList {
    filter.indicatorId?.let { add(Fragment("s.indicator_id = ?", it)) }
    filter.datasetId?.let { add(Fragment("s.dataset_id = ?", it)) }
    filter.frequency?.let { add(Fragment("s.frequency = ?", it)) }
    filter.dimensions.forEach {
        add(
            Fragment(
                "EXISTS (SELECT 1 FROM series_dimensions x WHERE x.series_id = s.id AND x.dimension = ? AND x.code = ? " +
                    "AND (?::text IS NULL OR x.scheme = ?))",
                it.dimension, it.code, it.scheme, it.scheme,
            ),
        )
    }
}.join(" AND ", "true")

/** `folded` in SQL. Text without accents, which is most of it, skips the slow step. */
private fun folded(sql: String) =
    "lower(CASE WHEN octet_length($sql) = char_length($sql) THEN $sql ELSE translate($sql, '$ACCENTED', '$UNACCENTED') END)"

/** True if one of [columns] contains [word], which is one of the [observatorio.knowledge.searchWords], whatever its case and accents. */
internal fun containing(columns: List<String>, word: String) = contains(columns.map(::folded), word).let { Fragment("(${it.sql})", it.parameters) }

private fun literal(word: String) = word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

/** True if one of [columns] contains [word]. */
private fun contains(columns: List<String>, word: String) =
    columns.map { Fragment("$it LIKE ?", "%${literal(word)}%") }.join(" OR ", "false")

private fun containsAll(columns: List<String>, words: List<String>) =
    words.map { word -> contains(columns, word).let { Fragment("(${it.sql})", it.parameters) } }.join(" AND ", "true")

private fun Fragment.not() = Fragment("(NOT ($sql))::int", parameters)

private fun List<Fragment>.sum(name: String) = join(" + ", "0").let { Fragment("${it.sql} $name", it.parameters) }

/** True if [names] contain the word or a synonym of it. */
private fun named(names: List<String>, term: SearchTerm) =
    (listOf(term.word) + term.synonyms).map { contains(names, it) }.join(" OR ", "false")

/** True if every term is found: its word in any of [columns], or a synonym of it in [names]. */
private fun findsAll(columns: List<String>, names: List<String>, terms: List<SearchTerm>) = terms.map { term ->
    listOf(contains(columns, term.word), named(names, term)).join(" OR ", "false").let { Fragment("(${it.sql})", it.parameters) }
}.join(" AND ", "true")

/** The columns of [SearchRank] that depend on the words. [names] are among [columns]. */
private fun ranked(codes: List<String>, names: List<String>, columns: List<String>, terms: List<SearchTerm>): Fragment {
    val phrase = terms.joinToString(" ") { it.word }
    val first = listOf(terms.first().word) + terms.first().synonyms
    val parts = listOf(
        Fragment("NOT (${codes.joinToString(" OR ") { "$it = ?" }}) other_than_code", codes.map { phrase }),
        terms.map { named(names, it).not() }.sum("words_elsewhere"),
        terms.map { contains(columns, it.word).not() }.sum("words_through_synonyms"),
        names.flatMap { name -> first.map { Fragment("$name LIKE ?", "${literal(it)}%") } }.join(" OR ", "false")
            .let { Fragment("NOT (${it.sql}) begins_otherwise", it.parameters) },
    )
    return parts.join(", ", "")
}

/** One page of the IDs in `hits`, and how many there are. */
private fun Connection.idsOf(hits: Fragment, order: String, limit: Int, offset: Int): Page<String> = query(
    "WITH ${hits.sql} SELECT (SELECT count(*) FROM hits) total, ARRAY(SELECT id FROM hits ORDER BY $order LIMIT ? OFFSET ?) ids",
    *hits.parameters.toTypedArray(), limit, offset,
) { Page(it.getInt("total"), it.items<String>("ids")) }.single()

internal fun Connection.findSeriesByText(text: String, filter: SeriesFilter, limit: Int, offset: Int): Page<String> {
    val terms = searchTerms(text)
    val selected = matching(filter)
    if (terms.isEmpty()) {
        return idsOf(Fragment("hits AS (SELECT s.id FROM series s WHERE ${selected.sql})", selected.parameters), "id COLLATE \"C\"", limit, offset)
    }
    val names = listOf("t.title", "i.name")
    val columns = names + listOf("t.code", "i.code", "t.unit", "i.other", "d.other", "v.labels")
    val rank = ranked(listOf("t.code", "i.code"), names, columns, terms)
    val found = findsAll(columns, names, terms)
    val headlines = texts(headlines(terms))
    // Each text is folded once, however many words and series need it.
    val hits = Fragment(
        """
        i AS MATERIALIZED (
            SELECT i.id, ${folded("i.code")} code, ${folded("i.name")} "name",
                ${folded("concat_ws(' ', i.description, p.code, p.name)")} other
            FROM indicators i JOIN sources p ON p.id = i.producer_id
        ), d AS MATERIALIZED (
            SELECT d.id, ${folded("concat_ws(' ', d.code, d.title, p.code, p.name)")} other
            FROM datasets d JOIN sources p ON p.id = d.publisher_id
        ), v AS MATERIALIZED (
            SELECT series_id, ${folded("string_agg(label, ' ')")} labels, count(*) dimensions,
                max(CASE scheme WHEN '${GeographyScheme.STATE.code}' THEN 1 WHEN '${GeographyScheme.MUNICIPALITY.code}' THEN 2 ELSE 0 END)
                    FILTER (WHERE dimension = '${Dimension.GEOGRAPHY}') area
            FROM series_dimensions GROUP BY series_id
        ), t AS MATERIALIZED (
            SELECT s.id, s.indicator_id, s.dataset_id, ${folded("s.title")} title, ${folded("s.external_code")} code,
                ${folded("concat_ws(' ', s.unit_code, s.unit_name, s.unit_symbol)")} unit
            FROM series s WHERE ${selected.sql}
        ), hits AS (
            SELECT t.id, ${rank.sql}, coalesce(v.area, 0) area, coalesce(v.dimensions, 0) dimensions, char_length(t.title) "length",
                array_position(?, t.id) headline
            FROM t JOIN i ON i.id = t.indicator_id JOIN d ON d.id = t.dataset_id LEFT JOIN v ON v.series_id = t.id
            WHERE t.id = ANY (?) OR (${found.sql})
        )
        """,
        selected.parameters + rank.parameters + headlines + headlines + found.parameters,
    )
    return idsOf(hits, "headline, other_than_code, words_elsewhere, area, words_through_synonyms, dimensions, begins_otherwise, \"length\", id COLLATE \"C\"", limit, offset)
}

internal fun Connection.findIndicatorsByText(text: String?, limit: Int, offset: Int): Page<String> {
    val terms = searchTerms(text)
    if (terms.isEmpty()) return idsOf(Fragment("hits AS (SELECT id FROM indicators)"), "id COLLATE \"C\"", limit, offset)
    val names = listOf("i.name")
    val columns = names + listOf("i.code", "i.other")
    val rank = ranked(listOf("i.code"), names, columns, terms)
    val found = findsAll(columns, names, terms)
    val hits = Fragment(
        """
        i AS MATERIALIZED (
            SELECT i.id, ${folded("i.code")} code, ${folded("i.name")} "name",
                ${folded("concat_ws(' ', i.description, p.code, p.name)")} other
            FROM indicators i JOIN sources p ON p.id = i.producer_id
        ), hits AS (SELECT i.id, ${rank.sql}, char_length(i.name) "length" FROM i WHERE ${found.sql})
        """,
        rank.parameters + found.parameters,
    )
    return idsOf(hits, "other_than_code, words_elsewhere, words_through_synonyms, begins_otherwise, \"length\", id COLLATE \"C\"", limit, offset)
}

internal fun Connection.findDimensions(filter: SeriesFilter): List<DimensionFacet> {
    val selected = matching(filter)
    return query(
        "SELECT dimension, scheme, count(DISTINCT code) codes, count(DISTINCT series_id) used FROM series_dimensions " +
            "JOIN series s ON s.id = series_id WHERE ${selected.sql} GROUP BY dimension, scheme " +
            "ORDER BY used DESC, dimension COLLATE \"C\", scheme COLLATE \"C\"",
        *selected.parameters.toTypedArray(),
    ) { DimensionFacet(it.text("dimension"), it.text("scheme"), it.getInt("codes"), it.getInt("used")) }
}

internal fun Connection.findDimensionValues(
    dimension: String, scheme: String?, filter: SeriesFilter, search: String?, limit: Int, offset: Int,
): Page<DimensionValue> {
    val selected = matching(filter)
    val found = containsAll(listOf("folded_label", "folded_code"), searchWords(search))
    val hits = "WITH uses AS (" +
        "SELECT v.scheme, v.code, mode() WITHIN GROUP (ORDER BY v.label COLLATE \"C\") label, count(DISTINCT v.series_id) used " +
        "FROM series_dimensions v JOIN series s ON s.id = v.series_id WHERE v.dimension = ? AND (?::text IS NULL OR v.scheme = ?) " +
        "AND ${selected.sql} GROUP BY v.scheme, v.code" +
        "), hits AS (SELECT * FROM (SELECT *, ${folded("label")} folded_label, ${folded("code")} folded_code FROM uses) f WHERE ${found.sql})"
    val parameters = listOf(dimension, scheme, scheme) + selected.parameters + found.parameters
    val total = query("$hits SELECT count(*) total FROM hits", *parameters.toTypedArray()) { it.getInt("total") }.single()
    val values = query(
        "$hits SELECT * FROM hits ORDER BY used DESC, scheme COLLATE \"C\", code COLLATE \"C\" LIMIT ? OFFSET ?",
        *parameters.toTypedArray(), limit, offset,
    ) { DimensionValue(dimension, it.text("scheme"), it.text("code"), it.text("label"), it.getInt("used")) }
    return Page(total, values)
}
