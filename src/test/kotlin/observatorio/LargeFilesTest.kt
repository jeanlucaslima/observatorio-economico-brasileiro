package observatorio

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import observatorio.connectors.Portfolio
import observatorio.ingestion.CaptureRequest
import observatorio.ingestion.CaptureResult
import observatorio.ingestion.Execution
import observatorio.memory.InMemoryKnowledgeStore
import org.junit.jupiter.api.io.TempDir

/** Files over the ordinary limit, through the same commands a person uses. */
class LargeFilesTest {
    @TempDir
    lateinit var home: Path

    private val store = InMemoryKnowledgeStore()

    @Test
    fun `only the distributions decided on may exceed the ordinary limit`() {
        assertEquals(setOf("mte-novo-caged-tables", "bcb-scr-data-files"), Portfolio().allowances.keys)
    }

    @Test
    fun `a file over 32 MiB is kept, checked, described and reported, and only where it is allowed`() = runBlocking<Unit> {
        val observatory = Observatory(store, home, http = { error("nothing is asked of the network") })
        val file = Files.createDirectories(observatory.inbox).resolve("scrdata_2025.zip")
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.putNextEntry(ZipEntry("scrdata_202501.csv"))
            zip.write("data_base;uf;carteira_ativa\n2025-01-31;SP;1,0\n".toByteArray())
            zip.putNextEntry(ZipEntry("noise.bin"))
            zip.write(Random(1).nextBytes(33 shl 20))
        }
        val asked = listOf(CaptureRequest(file.toUri()))
        assertContains(assertIs<CaptureResult.NotKept>(observatory.capture("bcb-ifdata-files", "test", asked).single()).reason, "larger than")
        val kept = assertIs<CaptureResult.Kept>(observatory.capture("bcb-scr-data-files", "test", asked).single())
        assertEquals(1 to emptyList(), observatory.verify())

        val said = observatory.inspect(kept.retrieval.contentSha256)
        listOf("bcb-scr-data-files, kept", "Archive of 2 entries", "Text, UTF-8, 2 lines, starting data_base;uf;carteira_ativa", "Not a text").forEach { assertContains(said, it) }
        assertFailsWith<IllegalArgumentException> { observatory.inspect("0".repeat(64)) }
        assertEquals(0L, store.head("bcb-scr-data"), "nothing is published")

        // What a stopped run left shows in the report.
        Files.write(home.resolve("incoming/${"a".repeat(32)}.part"), ByteArray(7))
        store.open(Execution(UUID.randomUUID().toString(), "s", "test", Instant.now()))
        assertContains(observatory.report(), "Unfinished files: 1, 7 bytes")
    }
}
