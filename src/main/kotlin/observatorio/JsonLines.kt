package observatorio

import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.time.InstantSource
import java.time.YearMonth
import java.time.ZoneOffset
import observatorio.ingestion.EventLog

/** Appends one JSON object per event to a monthly file in [directory]. Each line is written at once, so a crash loses none. */
class JsonLines(private val directory: Path, private val clock: InstantSource = InstantSource.system()) : EventLog {
    private val json = ObjectMapper()

    init {
        Files.createDirectories(directory)
    }

    @Synchronized
    override fun record(event: String, details: Map<String, Any?>) {
        val now = clock.instant()
        val line = linkedMapOf<String, Any?>("at" to now.toString(), "event" to event)
        details.forEach { (name, value) -> line[name] = plain(value) }
        val file = directory.resolve("ingestion-${YearMonth.from(now.atOffset(ZoneOffset.UTC))}.jsonl")
        Files.write(file, json.writeValueAsBytes(line) + '\n'.code.toByte(), CREATE, APPEND)
    }

    private fun plain(value: Any?): Any? = when (value) {
        null, is Number, is Boolean -> value
        is Map<*, *> -> value.entries.associate { it.key.toString() to plain(it.value) }
        is Collection<*> -> value.map(::plain)
        else -> value.toString()
    }
}
