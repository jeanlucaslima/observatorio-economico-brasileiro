package observatorio.artifacts

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import observatorio.ingestion.ArtifactCondition
import observatorio.ingestion.ArtifactStore
import observatorio.ingestion.CorruptArtifact
import observatorio.ingestion.sha256
import observatorio.source.BytesContent
import observatorio.source.Content
import observatorio.source.FileContent

/**
 * Stores each artifact in [root] as `ab/cd…`, named by its SHA-256.
 *
 * A file appears under its final name only once complete and flushed, so a crash leaves at most a
 * stray `.tmp` file.
 */
class FileArtifactStore(private val root: Path) : ArtifactStore {
    override suspend fun put(bytes: ByteArray): String = withContext(Dispatchers.IO) {
        val sha256 = sha256(BytesContent(bytes))
        val target = path(sha256)
        if (Files.exists(target) && sha256(FileContent(target)) == sha256) return@withContext sha256

        Files.createDirectories(target.parent)
        val temporary = Files.createTempFile(target.parent, "artifact", ".tmp")
        try {
            FileChannel.open(temporary, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            settle(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
        sha256
    }

    override suspend fun get(sha256: String): ByteArray? = withContext(Dispatchers.IO) {
        val bytes = try {
            Files.readAllBytes(path(sha256))
        } catch (_: NoSuchFileException) {
            return@withContext null
        }
        if (sha256(BytesContent(bytes)) != sha256) throw CorruptArtifact(sha256)
        bytes
    }

    override suspend fun adopt(file: Path, sha256: String): Unit = withContext(Dispatchers.IO) {
        val target = path(sha256)
        if (sha256(FileContent(file)) != sha256) throw CorruptArtifact(sha256)
        Files.createDirectories(target.parent)
        // Also when the store has it already: the same bytes, and a damaged copy is repaired.
        settle(file, target)
    }

    override suspend fun content(sha256: String): Content? = withContext(Dispatchers.IO) {
        try {
            FileContent(path(sha256))
        } catch (_: NoSuchFileException) {
            null
        }
    }

    override suspend fun check(sha256: String): ArtifactCondition = withContext(Dispatchers.IO) {
        try {
            if (sha256(FileContent(path(sha256))) == sha256) ArtifactCondition.INTACT else ArtifactCondition.DAMAGED
        } catch (_: NoSuchFileException) {
            ArtifactCondition.MISSING
        }
    }

    private fun settle(complete: Path, target: Path) {
        try {
            Files.move(complete, target, ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            throw IllegalStateException("$root must be on a filesystem with atomic moves, and the same as $complete", e)
        }
        // Makes the new directory entries durable too, not just the content.
        listOf(target.parent, root).forEach { FileChannel.open(it, READ).use { directory -> directory.force(true) } }
    }

    private fun path(sha256: String): Path {
        require(SHA256.matches(sha256)) { "Not a SHA-256: '$sha256'" }
        return root.resolve(sha256.take(2)).resolve(sha256.drop(2))
    }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
