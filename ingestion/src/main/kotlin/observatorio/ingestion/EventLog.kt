package observatorio.ingestion

/** Where a run says what it is doing, as it happens. For people and scripts. Ingestion never reads it. */
fun interface EventLog {
    fun record(event: String, details: Map<String, Any?>)

    companion object {
        val None = EventLog { _, _ -> }
    }
}
