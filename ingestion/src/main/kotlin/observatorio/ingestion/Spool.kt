package observatorio.ingestion

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import observatorio.source.BytesContent
import observatorio.source.Content
import observatorio.source.FileContent
import observatorio.source.HeldContent
import observatorio.source.Scratch

/** Taking more would leave the disk too full. Nothing is ever deleted to make room. */
class NoRoom(message: String) : IOException(message)

/** The answer is longer than its distribution may send. */
class TooLarge(val limit: Long) : IOException("Larger than the $limit bytes allowed here")

/** Another process is writing this very file. */
class PartInUse(address: String) : IOException("Another process is already downloading $address")

/** A complete file, still outside the store. It is ours until closed, and is then kept for a later run, or discarded. */
interface SpooledFile : AutoCloseable {
    val path: Path
    val size: Long

    /** Of what is on the disk, read back from its first byte to its last. */
    val sha256: String

    /** Removes what is left of it here. Also the way to end once the store has adopted it. */
    fun discard()
}

/** Something a capture or an inspection left in the directory. [inUse] if a process is still writing it. */
data class Leftover(val name: String, val address: String?, val bytes: Long, val total: Long?, val changedAt: Instant, val inUse: Boolean)

/**
 * Where large files arrive before they are artifacts: `KEY.part`, with what is known about it in `KEY.meta`, and
 * `*.scratch` for what is unpacked for a while.
 *
 * [directory] must be on the filesystem of the artifact store, so that a finished file is moved there and not copied.
 * It is not inside the store, so no backup copies it. While a process uses a file it holds an operating system lock, on
 * a place in the file `in-use` that stands for that name. The lock ends with the process, so whatever is not locked was
 * left behind. It is not on the file itself, because closing any other reader of a file would release it.
 */
class Spool(
    private val directory: Path,
    /** What must stay free on the disk, whatever we were asked to fetch. */
    private val keepFree: Long = 20L shl 30,
    private val clock: InstantSource = InstantSource.system(),
    /** After so many bytes they are flushed and noted as safe to go on from, and the free space is looked at again. */
    private val checkpoint: Long = 8L shl 20,
    private val freeSpace: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) : Scratch {
    /** What an earlier try left of the same request, up to [offset], and what must still be true of the source to go on. */
    data class Resume(val offset: Long, val validator: String, val total: Long?)

    /** Takes over what an earlier try left of [key], or starts empty. Throws [PartInUse]. */
    fun begin(key: String, address: String, limit: Long): Part {
        require(KEY.matches(key)) { "Not a request key: '$key'" }
        Files.createDirectories(directory)
        return Part(directory.resolve("$key.part"), directory.resolve("$key.meta"), address, limit)
    }

    /** Throws [NoRoom] if [more] bytes would leave less than what must stay free. */
    fun requireRoom(more: Long) {
        val free = freeSpace(directory)
        if (free - more < keepFree) throw NoRoom("Only $free bytes are free. $more more would leave less than the $keepFree that must stay free")
    }

    inner class Part internal constructor(private val file: Path, private val notes: Path, private val address: String, private val limit: Long) : AutoCloseable {
        private val lock: FileLock = lockOn(file) ?: throw PartInUse(address)
        private val channel: FileChannel
        private var closed = false
        private var validator: String? = null
        private var total: Long? = null
        private var safe = 0L

        /** Bytes in the file. */
        @get:Synchronized
        var size = 0L
            private set

        /** Null if there is nothing to go on from, or no way to know that the source still serves the same file. */
        val resume: Resume?

        init {
            channel = try {
                FileChannel.open(file, CREATE, READ, WRITE)
            } catch (e: Throwable) {
                lock.release()
                throw e
            }
            resume = try {
                readNotes(notes)?.let { known ->
                    val done = known.getProperty("safe")?.toLongOrNull() ?: 0
                    val whole = known.getProperty("total")?.toLongOrNull()
                    val mark = known.getProperty("validator")
                    val possible = known.getProperty("address") == address && mark != null && done in 1..minOf(channel.size(), limit) && (whole == null || done <= whole)
                    // Even of a complete file one byte is asked for again: the answer says whether it is still the one served.
                    if (possible) Resume(if (done == whole) done - 1 else done, mark!!, whole).takeIf { it.offset > 0 } else null
                }
            } catch (e: Throwable) {
                channel.close()
                lock.release()
                throw e
            }
        }

        /** From the first byte. [total] is the length the source declares. */
        @Synchronized
        fun startOver(validator: String?, total: Long?) = place(0, validator, total)

        /** From where [resume] says, after the source has confirmed it. */
        @Synchronized
        fun goOn(total: Long) = place(resume!!.offset, resume.validator, total)

        private fun place(at: Long, validator: String?, total: Long?) {
            check(!closed)
            if (total != null && total > limit) throw TooLarge(limit)
            requireRoom((total ?: 0) - at)
            channel.truncate(at)
            channel.position(at)
            size = at
            this.validator = validator
            this.total = total
            note()
        }

        /** Throws [TooLarge] or [NoRoom] before writing what is too much. */
        @Synchronized
        fun write(bytes: ByteBuffer) {
            if (closed) throw IOException("The download was given up")
            val count = bytes.remaining()
            if (size + count > limit) throw TooLarge(limit)
            while (bytes.hasRemaining()) channel.write(bytes)
            size += count
            if (size - safe >= checkpoint) {
                note()
                requireRoom(maxOf(0, (total ?: 0) - size))
            }
        }

        private fun note() {
            channel.force(true)
            safe = size
            val known = Properties()
            known["address"] = address
            known["safe"] = safe.toString()
            validator?.let { known["validator"] = it }
            total?.let { known["total"] = it.toString() }
            val fresh = notes.resolveSibling("${notes.fileName}.new")
            Files.newOutputStream(fresh).use { known.store(it, null) }
            Files.move(fresh, notes, ATOMIC_MOVE, REPLACE_EXISTING)
        }

        /** Flushes the file and hashes all of it, whichever run each part came from. */
        @Synchronized
        fun finish(): SpooledFile {
            check(!closed)
            note()
            val hash = sha256(FileContent(file))
            val length = size
            return object : SpooledFile {
                override val path = file
                override val size = length
                override val sha256 = hash

                override fun discard() = this@Part.discard()

                override fun close() = this@Part.close()
            }
        }

        /** Leaves the file for a later try. */
        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            // A run that never got an answer has written nothing, and must not spoil what an earlier one noted.
            lock.use { channel.use { if (size > safe) note() } }
        }

        @Synchronized
        fun discard() {
            Files.deleteIfExists(notes)
            // Gone from the store's side already if it was adopted.
            Files.deleteIfExists(file)
            closed = true
            lock.use { channel.close() }
        }
    }

    override fun hold(content: InputStream, limit: Long): HeldContent {
        Files.createDirectories(directory)
        val file = directory.resolve("${UUID.randomUUID()}.scratch")
        val lock = checkNotNull(lockOn(file))
        val channel = FileChannel.open(file, CREATE_NEW, WRITE)
        try {
            requireRoom(0)
            val buffer = ByteArray(BUFFER)
            var size = 0L
            var looked = 0L
            while (true) {
                val count = content.read(buffer)
                if (count < 0) break
                size += count
                if (size > limit) throw TooLarge(limit)
                if (size - looked >= checkpoint) {
                    requireRoom(0)
                    looked = size
                }
                val bytes = ByteBuffer.wrap(buffer, 0, count)
                while (bytes.hasRemaining()) channel.write(bytes)
            }
            return object : HeldContent, Content by FileContent(file) {
                override fun close() = lock.use { Files.deleteIfExists(file) }.let { }
            }
        } catch (e: Throwable) {
            lock.use { Files.deleteIfExists(file) }
            throw e
        } finally {
            channel.close()
        }
    }

    /** What is here now, for people. */
    fun leftovers(): List<Leftover> = files("part", "scratch").mapNotNull { file ->
        try {
            val known = readNotes(file.resolveSibling("${file.fileName.toString().removeSuffix(".part")}.meta"))
            val free = lockOn(file)?.release() != null
            Leftover(
                file.fileName.toString(), known?.getProperty("address"), Files.size(file), known?.getProperty("total")?.toLongOrNull(),
                Files.getLastModifiedTime(file).toInstant(), inUse = !free,
            )
        } catch (_: java.nio.file.NoSuchFileException) {
            null // Finished meanwhile.
        }
    }

    /**
     * Removes what no process uses any more: downloads nobody went on with for [after], and everything unpacked.
     * Gives what it removed. Only files of this directory, never an artifact.
     */
    fun discardStale(after: Duration = Duration.ofDays(7)): List<String> {
        val removed = files("part", "scratch").filter { file ->
            val old = file.toString().endsWith(".scratch") || runCatching { Files.getLastModifiedTime(file).toInstant() + after <= clock.instant() }.getOrDefault(false)
            old && lockOn(file)?.use {
                Files.deleteIfExists(file.resolveSibling("${file.fileName.toString().removeSuffix(".part")}.meta"))
                Files.deleteIfExists(file)
            } == true
        }
        return removed.map { it.fileName.toString() }
    }

    private fun files(vararg kinds: String): List<Path> =
        if (!Files.isDirectory(directory)) emptyList()
        else Files.list(directory).use { all -> all.filter { file -> kinds.any { file.toString().endsWith(".$it") } }.sorted().toList() }

    /** Null if it is in use, by another process or by another part of this one. */
    private fun lockOn(file: Path): FileLock? = try {
        val place = sha256(BytesContent(file.fileName.toString().toByteArray())).take(15).toLong(16)
        lockFile().tryLock(place, 1, false)
    } catch (_: OverlappingFileLockException) {
        null
    }

    private fun lockFile(): FileChannel {
        Files.createDirectories(directory)
        return LOCK_FILES.compute(directory.toRealPath()) { real, open ->
            open?.takeIf { it.isOpen } ?: FileChannel.open(real.resolve("in-use"), CREATE, WRITE)
        }!!
    }

    private fun readNotes(file: Path): Properties? = try {
        Files.newInputStream(file).use { Properties().apply { load(it) } }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        val KEY = Regex("[0-9a-f]{32}")
        const val BUFFER = 64 * 1024

        /** One for each directory and process, never closed: closing it would release every lock on it. */
        val LOCK_FILES = ConcurrentHashMap<Path, FileChannel>()
    }
}

/** In small pieces, however large [content] is. */
fun sha256(content: Content): String {
    val digest = MessageDigest.getInstance("SHA-256")
    content.channel().use { channel ->
        val buffer = ByteBuffer.allocate(1 shl 20)
        while (channel.read(buffer) >= 0) {
            digest.update(buffer.flip())
            buffer.clear()
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
