package observatorio.postgres

import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import observatorio.ingestion.IngestionStoreContract
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

private const val INSUFFICIENT_PRIVILEGE = "42501"

/** The shared contract again, as the restricted role, plus what that role must not be able to do. */
@EnabledIfEnvironmentVariable(named = TestDatabase.RUNTIME_URL, matches = ".+", disabledReason = "Needs a second role: see docs/deployment.md")
class RuntimeRoleTest : IngestionStoreContract() {
    private val database = TestDatabase()

    override fun newStore() = database.openRestricted()

    @AfterTest
    fun dropSchema() = database.close()

    @Test
    fun `cannot change the schema, the triggers or the log`() = runBlocking {
        store.publish(batch("b1", revision(1, "1")))
        listOf(
            "ALTER TABLE revisions DISABLE TRIGGER append_only", "DROP TRIGGER append_only ON revisions", "ALTER TABLE revisions ADD x int",
            "DROP TABLE revisions", "TRUNCATE revisions", "DELETE FROM revisions", "UPDATE revisions SET value = 2", "CREATE TABLE x (y int)",
            "UPDATE schema_migrations SET checksum = 'x'", "DELETE FROM sources", "DELETE FROM executions", "DELETE FROM log_head",
            "CREATE OR REPLACE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NULL; END'",
        ).forEach { statement ->
            val error = assertFailsWith<SQLException>(statement) { database.restrictedSql { createStatement().execute(statement) } }
            assertEquals(INSUFFICIENT_PRIVILEGE, error.sqlState, "$statement: ${error.message}")
        }
        assertEquals(listOf("1"), store.values())
    }

    @Test
    fun `cannot migrate`() = runBlocking<Unit> {
        store.head("d")
        assertFailsWith<SQLException> { PostgresKnowledgeStore.migrate(database.runtimeUrl, database.schema + "_other") }
    }

    @Test
    fun `a table without a rule is noticed`() = runBlocking<Unit> {
        store.head("d")
        database.sql { createStatement().execute("CREATE TABLE forgotten (x int)") }
        val error = assertFailsWith<IllegalStateException> { database.openRestricted() }
        assertEquals(true, "forgotten" in error.message!!)
    }

    @Test
    fun `the owner is refused as a restricted role`() = runBlocking<Unit> {
        store.head("d")
        val owner = database.sql { query("SELECT current_user name") { it.getString("name") }.single() }
        assertFailsWith<IllegalArgumentException> { PostgresKnowledgeStore.migrate(database.url, database.schema, owner) }
    }
}
