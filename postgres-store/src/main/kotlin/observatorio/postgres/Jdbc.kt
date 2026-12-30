package observatorio.postgres

import java.math.BigDecimal
import java.sql.Array as SqlArray
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** A list parameter with its PostgreSQL element type. */
internal class Items(val type: String, val values: Collection<Any?>)

internal fun texts(values: Collection<String?>) = Items("text", values)

internal fun PreparedStatement.bind(parameters: List<Any?>) = parameters.forEachIndexed { index, value ->
    val i = index + 1
    when (value) {
        null -> setNull(i, Types.NULL)
        is Instant -> setObject(i, value.atOffset(ZoneOffset.UTC))
        is Enum<*> -> setString(i, value.name)
        is BigDecimal -> setBigDecimal(i, value)
        is Items -> setArray(i, connection.createArrayOf(value.type, value.values.toTypedArray()))
        else -> setObject(i, value)
    }
}

internal fun Connection.update(sql: String, vararg parameters: Any?): Int =
    prepareStatement(sql).use { it.bind(parameters.toList()); it.executeUpdate() }

/** Inserts one row per element of [rows], in batches. */
internal fun Connection.insert(table: String, columns: String, rows: List<List<Any?>>) {
    if (rows.isEmpty()) return
    val marks = rows.first().joinToString { "?" }
    prepareStatement("INSERT INTO $table ($columns) VALUES ($marks)").use { statement ->
        rows.chunked(1000).forEach { chunk ->
            chunk.forEach { statement.bind(it); statement.addBatch() }
            statement.executeBatch()
        }
    }
}

internal fun <T> Connection.query(sql: String, vararg parameters: Any?, read: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        statement.bind(parameters.toList())
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(read(rows)) } }
    }

internal fun ResultSet.text(column: String): String = getString(column)

internal fun ResultSet.textOrNull(column: String): String? = getString(column)

internal fun ResultSet.instant(column: String): Instant = getObject(column, OffsetDateTime::class.java).toInstant()

internal fun ResultSet.instantOrNull(column: String): Instant? = getObject(column, OffsetDateTime::class.java)?.toInstant()

internal fun ResultSet.date(column: String): LocalDate = getObject(column, LocalDate::class.java)

internal fun ResultSet.dateOrNull(column: String): LocalDate? = getObject(column, LocalDate::class.java)

@Suppress("UNCHECKED_CAST")
internal fun <T> ResultSet.items(column: String): List<T> {
    val array: SqlArray = getArray(column)
    return (array.array as kotlin.Array<*>).toList() as List<T>
}
