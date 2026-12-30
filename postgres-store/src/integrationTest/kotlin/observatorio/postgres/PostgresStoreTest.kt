package observatorio.postgres

import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import observatorio.ingestion.CommitResult
import observatorio.ingestion.IngestionStoreContract
import observatorio.knowledge.QuarantinedRecord

/** The shared contract, plus what only a real database can show. */
class PostgresStoreTest : IngestionStoreContract() {
    private val database = TestDatabase()

    override fun newStore() = database.open()

    @AfterTest
    fun dropSchema() = database.close()

    private fun count(table: String): Int = database.sql { query("SELECT count(*) n FROM $table") { it.getInt("n") }.single() }

    @Test
    fun `everything survives reopening`() = runBlocking {
        store.publish(batch("b1", revision(1, "1")))
        val reopened = database.open()
        assertEquals(listOf("1"), reopened.values())
        assertEquals(1, reopened.head("d"))
        assertEquals(store.logs("s"), reopened.logs("s"))
        assertEquals(2, count("schema_migrations"), "migrations ran once")
    }

    @Test
    fun `a failure late in a commit leaves no trace`() = runBlocking {
        store.publish(batch("b1", revision(1, "1")))
        // Fails on the last table written, after revisions and evidence were inserted.
        database.sql { createStatement().execute("ALTER TABLE cursors ADD CONSTRAINT broken CHECK (cursor <> 'boom')") }
        val batch = batch("b2", revision(2, "2")).copy(cursors = mapOf("api" to "boom"))
        assertFailsWith<IllegalArgumentException> { store.commit(batch, 1, NOW) }
        val unstorable = batch("b3", revision(2, "2")).copy(quarantine = listOf(QuarantinedRecord("d", "s", null, "\u0000", listOf("rule"))))
        assertFailsWith<IllegalArgumentException> { store.commit(unstorable, 1, NOW) }
        assertEquals(listOf("1"), store.values())
        assertEquals(listOf(1, 1, 1), listOf("commits", "revisions", "evidence").map(::count))
        assertEquals(2, store.publish(batch.copy(cursors = emptyMap())).sequence, "the sequence has no gap")
    }

    @Test
    fun `of many concurrent writers exactly one wins`() = runBlocking {
        store.head("d")
        val results = (1..8).map { i ->
            async(Dispatchers.IO) { database.open().commit(batch("b$i", revision(i, "$i")), 0, NOW) }
        }.awaitAll()
        assertEquals(1, results.count { it is CommitResult.Committed })
        assertEquals(7, results.count { it == CommitResult.Stale(1) })
        assertEquals(1, count("revisions"))
    }

    @Test
    fun `the same batch committed concurrently is recorded once`() = runBlocking {
        store.head("d")
        val results = (1..8).map {
            async(Dispatchers.IO) { database.open().commit(batch("same", revision(1, "1")), 0, NOW) }
        }.awaitAll()
        assertEquals(1, results.count { it is CommitResult.Committed })
        assertEquals(7, results.count { it is CommitResult.AlreadyCommitted })
        assertEquals(1, count("revisions"))
    }

    @Test
    fun `the database refuses to change the log`() = runBlocking {
        store.publish(batch("b1", revision(1, "1")))
        listOf(
            "UPDATE revisions SET value = 2", "DELETE FROM evidence", "TRUNCATE retractions", "UPDATE commits SET recorded_at = now()",
        ).forEach { statement ->
            val error = assertFailsWith<SQLException> { database.sql { createStatement().execute(statement) } }
            assertEquals(true, error.message!!.contains("append-only"), statement)
        }
        assertEquals(listOf("1"), store.values())
    }

    @Test
    fun `opening never migrates`() = runBlocking<Unit> {
        assertFailsWith<IllegalStateException> { PostgresKnowledgeStore.open(database.url, database.schema) }
        store.head("d")
        database.sql { createStatement().execute("DELETE FROM schema_migrations WHERE version LIKE 'V002%'") }
        assertFailsWith<IllegalStateException> { PostgresKnowledgeStore.open(database.url, database.schema) }
    }

    @Test
    fun `an edited migration is detected`() = runBlocking<Unit> {
        store.head("d")
        database.sql { createStatement().execute("UPDATE schema_migrations SET checksum = 'other'") }
        assertFailsWith<IllegalStateException> { database.open() }
    }
}
