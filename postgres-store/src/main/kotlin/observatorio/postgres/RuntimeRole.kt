package observatorio.postgres

import javax.sql.DataSource

/**
 * What the role that ingests and queries may do, table by table. It owns nothing, so it can neither change
 * the schema nor remove the triggers that keep the log append-only.
 */
internal object RuntimeRole {
    private val privileges: Map<String, String> = buildMap {
        put("schema_migrations", "SELECT")
        put("log_head", "SELECT, UPDATE")
        listOf(
            "retrievals", "retrieval_groups", "retrieval_group_members", "commits", "observations", "revisions", "evidence",
            "retractions", "checks", "dataset_interpretations", "notices", "findings", "quarantine", "cursors", "attempts", "acquisitions",
            "institutions", "institution_statements", "derivations", "derivation_inputs",
        ).forEach { put(it, "SELECT, INSERT") }
        listOf("sources", "datasets", "distributions", "methodologies", "indicators", "series", "executions")
            .forEach { put(it, "SELECT, INSERT, UPDATE") }
        // Rewritten whenever their indicator or series is registered again.
        listOf("indicator_methodologies", "series_dimensions").forEach { put(it, "SELECT, INSERT, DELETE") }
    }

    /** Replaces whatever [role] could do in [schema] with the list above. Run it as the owner, after every migration. */
    fun grant(dataSource: DataSource, schema: String, role: String) {
        listOf(schema, role).forEach { require(Regex("[a-z][a-z0-9_]*").matches(it)) { "Invalid name '$it'" } }
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            val exists = connection.query("SELECT 1 FROM pg_roles WHERE rolname = ?", role) {}.isNotEmpty()
            require(exists) { "Role '$role' does not exist" }
            // True for the owner itself and for superusers too.
            val owns = connection.query("SELECT pg_has_role(?, current_user, 'MEMBER') owns", role) { it.getBoolean("owns") }.single()
            require(!owns) { "Role '$role' has the owner's rights, so nothing would restrict it" }
            val tables = connection.query("SELECT tablename FROM pg_tables WHERE schemaname = ?", schema) { it.text("tablename") }.toSet()
            check(tables == privileges.keys) { "Decide what '$role' may do with ${(tables - privileges.keys) + (privileges.keys - tables)}" }
            connection.createStatement().use { statement ->
                statement.execute("REVOKE ALL ON SCHEMA $schema FROM $role")
                statement.execute("REVOKE ALL ON ALL TABLES IN SCHEMA $schema FROM $role")
                statement.execute("GRANT USAGE ON SCHEMA $schema TO $role")
                privileges.forEach { (table, allowed) -> statement.execute("GRANT $allowed ON $schema.$table TO $role") }
            }
            connection.commit()
        }
    }
}
