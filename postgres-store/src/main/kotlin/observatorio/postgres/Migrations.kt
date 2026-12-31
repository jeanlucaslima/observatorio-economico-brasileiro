package observatorio.postgres

import java.security.MessageDigest
import java.sql.Connection
import javax.sql.DataSource

/**
 * Brings one schema up to date by running the scripts in `resources/migrations`, in order.
 *
 * All pending scripts run in one transaction. A script that has already run must never be edited: its
 * checksum is compared whenever a store opens.
 */
object Migrations {
    private val scripts = listOf("V001__catalog_log_and_synchronization", "V002__http_metadata", "V003__acquisitions", "V004__measured_through", "V005__institutions", "V006__derivations")

    fun run(dataSource: DataSource, schema: String) {
        checkName(schema)
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            // Held until commit, so two processes starting together do not migrate twice.
            connection.query("SELECT pg_advisory_xact_lock(hashtext(?))", "observatorio:$schema") {}
            connection.createStatement().use {
                it.execute("CREATE SCHEMA IF NOT EXISTS $schema")
                it.execute("SET LOCAL search_path TO $schema")
                it.execute(
                    "CREATE TABLE IF NOT EXISTS schema_migrations " +
                        "(version text PRIMARY KEY, checksum text NOT NULL, applied_at timestamptz NOT NULL DEFAULT now())",
                )
            }
            pending(connection, schema).forEach { version ->
                connection.createStatement().use { it.execute(sql(version)) }
                connection.update("INSERT INTO schema_migrations (version, checksum) VALUES (?, ?)", version, checksum(version))
            }
            connection.commit()
        }
    }

    /** Fails unless every script has run, unchanged. */
    fun verify(dataSource: DataSource, schema: String) = checkName(schema).also {
        dataSource.connection.use { connection ->
            val exists = connection.query("SELECT to_regclass(?) IS NOT NULL found", "$schema.schema_migrations") { it.getBoolean("found") }
            check(exists.single()) { "Schema '$schema' does not exist. Run the migrations first" }
            connection.schema = schema
            val pending = pending(connection, schema)
            check(pending.isEmpty()) { "Schema '$schema' is out of date. Run the migrations first: $pending" }
        }
    }

    private fun checkName(schema: String) =
        require(Regex("[a-z][a-z0-9_]*").matches(schema)) { "Invalid schema name '$schema'" }

    private fun pending(connection: Connection, schema: String): List<String> {
        val applied = connection.query("SELECT version, checksum FROM schema_migrations") {
            it.text("version") to it.text("checksum")
        }.toMap()
        check(scripts.containsAll(applied.keys)) { "Schema '$schema' was migrated by a newer version of this code" }
        applied.forEach { (version, checksum) ->
            check(checksum == checksum(version)) { "Migration $version was changed after it ran on schema '$schema'" }
        }
        return scripts - applied.keys
    }

    private fun sql(version: String) =
        checkNotNull(javaClass.getResource("/migrations/$version.sql")) { "Missing migration $version" }.readText()

    private fun checksum(version: String) =
        MessageDigest.getInstance("SHA-256").digest(sql(version).toByteArray()).joinToString("") { "%02x".format(it) }
}
