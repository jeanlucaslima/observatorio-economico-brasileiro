package observatorio.postgres

import java.security.MessageDigest
import javax.sql.DataSource

/**
 * Brings one schema up to date by running the scripts in `resources/migrations`, in order.
 *
 * All pending scripts run in one transaction. A script that has already run must never be edited: its
 * checksum is compared on every start.
 */
object Migrations {
    private val scripts = listOf("V001__catalog_log_and_synchronization")

    fun run(dataSource: DataSource, schema: String) {
        require(Regex("[a-z][a-z0-9_]*").matches(schema)) { "Invalid schema name '$schema'" }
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
            val applied = connection.query("SELECT version, checksum FROM schema_migrations") {
                it.text("version") to it.text("checksum")
            }.toMap()
            check(scripts.containsAll(applied.keys)) { "Schema '$schema' was migrated by a newer version of this code" }
            scripts.forEach { version ->
                val sql = checkNotNull(javaClass.getResource("/migrations/$version.sql")) { "Missing migration $version" }.readText()
                val checksum = MessageDigest.getInstance("SHA-256").digest(sql.toByteArray()).joinToString("") { "%02x".format(it) }
                when (applied[version]) {
                    checksum -> Unit
                    null -> {
                        connection.createStatement().use { it.execute(sql) }
                        connection.update("INSERT INTO schema_migrations (version, checksum) VALUES (?, ?)", version, checksum)
                    }
                    else -> error("Migration $version was changed after it ran on schema '$schema'")
                }
            }
            connection.commit()
        }
    }
}
