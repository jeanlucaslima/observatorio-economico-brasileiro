package observatorio.source

import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A line too long to be one, so probably a file that is not what we take it for. */
class LineTooLong(number: Long, limit: Int) : java.io.IOException("Line $number is longer than $limit characters")

/**
 * The lines of [input] one at a time, for files too large to hold. Throws [LineTooLong] beyond [limit] characters,
 * and [java.nio.charset.CharacterCodingException] at bytes that are not [charset], instead of replacing them.
 *
 * A line ends at `\n`, `\r\n` or `\r`, and quotes mean nothing: a CSV with line breaks inside its values cannot be read this way.
 * A byte order mark is dropped. Reads once, and leaves closing [input] to the caller.
 */
fun boundedLines(input: InputStream, charset: Charset = Charsets.UTF_8, limit: Int = 1 shl 16): Sequence<String> = sequence {
    val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val reader = InputStreamReader(input, decoder)
    val buffer = CharArray(8192)
    val line = StringBuilder()
    var number = 1L
    var afterReturn = false
    var first = true
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        for (i in 0 until count) {
            val char = buffer[i]
            if (first) {
                first = false
                if (char == '\uFEFF') continue
            }
            if (char == '\n' && afterReturn) {
                afterReturn = false
                continue
            }
            afterReturn = char == '\r'
            if (char == '\n' || char == '\r') {
                yield(line.toString())
                line.setLength(0)
                number++
            } else {
                if (line.length >= limit) throw LineTooLong(number, limit)
                line.append(char)
            }
        }
    }
    if (line.isNotEmpty()) yield(line.toString())
}.constrainOnce()
