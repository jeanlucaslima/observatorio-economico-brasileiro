package observatorio.source

import java.time.Duration
import java.time.Instant
import java.time.InstantSource

/** Time moves only when a test says so. */
class TestClock(private var now: Instant) : InstantSource {
    constructor(now: String) : this(Instant.parse(now))

    override fun instant(): Instant = now

    fun advance(by: Duration) {
        now += by
    }

    fun set(to: String) {
        now = Instant.parse(to)
    }
}
