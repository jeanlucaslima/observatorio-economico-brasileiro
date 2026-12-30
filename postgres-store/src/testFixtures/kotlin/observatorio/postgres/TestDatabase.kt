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
 *
 * Set OBSERVATORIO_TEST_RUNTIME_DATABASE_URL, for the restricted role, to also run the tests that need it.
 */
class TestDatabase : AutoCloseable {
    val url: String = reachableUrl.getOrThrow()
    val schema = "test_" + UUID.randomUUID().toString().replace("-", "")

    fun open(): PostgresKnowledgeStore {
        PostgresKnowledgeStore.migrate(url, schema)
        return PostgresKnowledgeStore.open(url, schema)
    }

    val runtimeUrl: String get() = checkNotNull(System.getenv(RUNTIME_URL)) { "$RUNTIME_URL is not set" }

    /** Migrated by the owner, used by the restricted role. */
    fun openRestricted(): PostgresKnowledgeStore {
        val role = DriverManager.getConnection(runtimeUrl).use { it.metaData.userName }
        PostgresKnowledgeStore.migrate(url, schema, role)
        return PostgresKnowledgeStore.open(runtimeUrl, schema)
    }

    fun <T> sql(block: Connection.() -> T): T = connected(url, block)

    fun <T> restrictedSql(block: Connection.() -> T): T = connected(runtimeUrl, block)

    private fun <T> connected(url: String, block: Connection.() -> T): T = DriverManager.getConnection(url).use {
        it.schema = schema
        it.block()
    }

    override fun close() = DriverManager.getConnection(url).use { connection ->
        connection.createStatement().use { it.execute("DROP SCHEMA IF EXISTS $schema CASCADE") }
        Unit
    }

    companion object {
        const val RUNTIME_URL = "OBSERVATORIO_TEST_RUNTIME_DATABASE_URL"

        /** Tried once per run, so a missing database fails every test at once instead of one by one. */
        private val reachableUrl: Result<String> = runCatching {
            val url = System.getenv("OBSERVATORIO_TEST_DATABASE_URL")
                ?: "jdbc:postgresql://localhost:5432/observatorio_test?user=observatorio&loginTimeout=5"
            DriverManager.getConnection(url).close()
            url
        }
    }
}
