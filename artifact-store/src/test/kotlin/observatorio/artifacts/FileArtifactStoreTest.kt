package observatorio.artifacts

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import observatorio.ingestion.ArtifactCondition
import observatorio.ingestion.CorruptArtifact
import org.junit.jupiter.api.io.TempDir

class FileArtifactStoreTest {
    @TempDir
    lateinit var root: Path

    private fun files() = Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).toList() }

    @Test
    fun `bytes survive a new instance and are stored once`() = runBlocking {
        val hash = FileArtifactStore(root).put("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash)
        assertEquals(hash, FileArtifactStore(root).put("abc".toByteArray()))
        assertContentEquals("abc".toByteArray(), FileArtifactStore(root).get(hash))
        assertEquals(1, files().size, "no copies or temporary files remain")
    }

    @Test
    fun `damaged bytes are reported, and repaired by storing them again`() = runBlocking<Unit> {
        val store = FileArtifactStore(root)
        val hash = store.put("abc".toByteArray())
        Files.write(files().single(), "abd".toByteArray())
        assertFailsWith<CorruptArtifact> { store.get(hash) }
        store.put("abc".toByteArray())
        assertContentEquals("abc".toByteArray(), store.get(hash))
    }

    @Test
    fun `unknown and malformed hashes`() = runBlocking<Unit> {
        assertNull(FileArtifactStore(root).get("0".repeat(64)))
        assertFailsWith<IllegalArgumentException> { FileArtifactStore(root).get("../../etc/passwd") }
    }

    @Test
    fun `adopts a finished file by moving it, and only if it is what it is said to be`() = runBlocking<Unit> {
        val store = FileArtifactStore(root.resolve("artifacts"))
        val file = Files.write(root.resolve("file.part"), "abc".toByteArray())
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertFailsWith<CorruptArtifact> { store.adopt(file, "0".repeat(64)) }
        assertEquals(listOf(file), files(), "refused, and still where it was")
        assertEquals(ArtifactCondition.MISSING to null, store.check(hash) to store.content(hash))

        store.adopt(file, hash)
        assertEquals(1, files().size)
        assertContentEquals("abc".toByteArray(), store.get(hash))
        assertContentEquals("abc".toByteArray(), store.content(hash)!!.open().use { it.readBytes() })
        assertEquals(ArtifactCondition.INTACT, store.check(hash))

        // The same bytes again take no more room, and repair a damaged copy.
        Files.write(files().single(), "abd".toByteArray())
        assertEquals(ArtifactCondition.DAMAGED, store.check(hash))
        store.adopt(Files.write(file, "abc".toByteArray()), hash)
        assertEquals(1 to ArtifactCondition.INTACT, files().size to store.check(hash))
    }
}
