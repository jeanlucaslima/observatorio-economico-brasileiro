package observatorio.postgres

import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID

/**
 * A throwaway schema in the test database.
 *
 * Defaults to `observatorio_test` on this machine, as the `observatorio` role with its password from
 * `~/.pgpass`. Set OBSERVATORIO_TEST_DATABASE_URL to use another. Tests fail, rather than being
 * skipped, if it cannot be reached.
 */
class TestDatabase : AutoCloseable {
    val url: String = reachableUrl.getOrThrow()
    val schema = "test_" + UUID.randomUUID().toString().replace("-", "")

    fun open(): PostgresKnowledgeStore {
        PostgresKnowledgeStore.migrate(url, schema)
        return PostgresKnowledgeStore.open(url, schema)
    }

    fun <T> sql(block: Connection.() -> T): T = DriverManager.getConnection(url).use {
        it.schema = schema
        it.block()
    }

    override fun close() = DriverManager.getConnection(url).use { connection ->
        connection.createStatement().use { it.execute("DROP SCHEMA IF EXISTS $schema CASCADE") }
        Unit
    }

    private companion object {
        /** Tried once per run, so a missing database fails every test at once instead of one by one. */
        val reachableUrl: Result<String> = runCatching {
            val url = System.getenv("OBSERVATORIO_TEST_DATABASE_URL")
                ?: "jdbc:postgresql://localhost:5432/observatorio_test?user=observatorio&loginTimeout=5"
            DriverManager.getConnection(url).close()
            url
        }
    }
}
