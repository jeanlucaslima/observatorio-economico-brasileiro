package observatorio.source

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path

/** Sizes that decide whether a file may be held in memory, and whether it may be kept at all. */
object ArtifactSize {
    /** What an answer may take when its distribution has no [Allowance]. Up to here a file may be held whole in memory. */
    const val ORDINARY: Long = 32L shl 20

    /** No distribution may be allowed more. */
    const val CEILING: Long = 512L shl 20
}

/** How much a distribution of large files may take, in bytes: each file, and all the different ones we keep of it. */
data class Allowance(val perFile: Long, val inAll: Long) {
    init {
        require(perFile in 1..ArtifactSize.CEILING) { "A file may be allowed at most ${ArtifactSize.CEILING} bytes, not $perFile" }
        require(inAll >= perFile) { "All files together cannot be allowed less than one" }
    }
}

/** Bytes that can be read as often as needed, from any place, without holding them all in memory. */
interface Content {
    val size: Long

    /** Read-only, at the start. The caller closes it. */
    fun channel(): SeekableByteChannel

    /** The caller closes it. */
    fun open(): InputStream = Channels.newInputStream(channel())
}

class FileContent(val path: Path) : Content {
    override val size: Long = Files.size(path)

    override fun channel(): SeekableByteChannel = Files.newByteChannel(path)
}

class BytesContent(private val bytes: ByteArray) : Content {
    override val size = bytes.size.toLong()

    override fun open(): InputStream = bytes.inputStream()

    override fun channel() = object : SeekableByteChannel {
        private var at = 0L
        private var open = true

        override fun read(target: ByteBuffer): Int {
            if (!open) throw ClosedChannelException()
            if (at >= bytes.size) return -1
            val count = minOf(target.remaining(), bytes.size - at.toInt())
            target.put(bytes, at.toInt(), count)
            at += count
            return count
        }

        override fun position() = at

        override fun position(newPosition: Long) = apply { at = newPosition }

        override fun size() = bytes.size.toLong()

        override fun isOpen() = open

        override fun close() {
            open = false
        }

        override fun write(source: ByteBuffer) = throw NonWritableChannelException()

        override fun truncate(size: Long) = throw NonWritableChannelException()
    }
}

/** Something unpacked for a while. Closing it gives the space back. */
interface HeldContent : Content, AutoCloseable

/** Where an archive inside an archive is unpacked, since it can only be read from a place of its own. */
fun interface Scratch {
    /** Takes all of [content], and throws [java.io.IOException] if it is longer than [limit]. Does not close it. */
    fun hold(content: InputStream, limit: Long): HeldContent

    companion object {
        /** In memory, so for no more than an ordinary answer. */
        val MEMORY = Scratch { content, limit ->
            val most = minOf(limit, ArtifactSize.ORDINARY).toInt()
            val bytes = content.readNBytes(most)
            if (content.read() >= 0) throw java.io.IOException("Unpacks to more than $most bytes")
            object : HeldContent, Content by BytesContent(bytes) {
                override fun close() = Unit
            }
        }
    }
}
