package observatorio.postgres

import java.math.BigDecimal
import java.sql.Connection
import java.sql.Date
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import observatorio.ingestion.Acquired
import observatorio.ingestion.Acquisition
import observatorio.ingestion.AnotherWriter
import observatorio.ingestion.Attempt
import observatorio.ingestion.AttemptOutcome
import observatorio.ingestion.BatchContext
import observatorio.ingestion.CatalogEntries
import observatorio.ingestion.CommitResult
import observatorio.ingestion.Execution
import observatorio.ingestion.ExecutionOutcome
import observatorio.ingestion.IngestionStore
import observatorio.ingestion.PublicationBatch
import observatorio.ingestion.Recorded
import observatorio.ingestion.RetrievalGroup
import observatorio.ingestion.checkAcquisition
import observatorio.ingestion.citedInstitutions
import observatorio.ingestion.citedRetrievals
import observatorio.ingestion.citedRevisions
import observatorio.ingestion.nextRecordedAt
import observatorio.ingestion.requireSameSeries
import observatorio.ingestion.validate
import observatorio.knowledge.ArtifactAcquisition
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Check
import observatorio.knowledge.CheckEntry
import observatorio.knowledge.Commit
import observatorio.knowledge.Dataset
import observatorio.knowledge.DatasetInterpretationEntry
import observatorio.knowledge.Derivation
import observatorio.knowledge.DerivationInput
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.EvidenceEntry
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.Indicator
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionFilter
import observatorio.knowledge.InstitutionScheme
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasuredThrough
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Methodology
import observatorio.knowledge.MissingReason
import observatorio.knowledge.ModificationDateMeaning
import observatorio.knowledge.NamedInstitution
import observatorio.knowledge.Noted
import observatorio.knowledge.Observation
import observatorio.knowledge.ObservationLog
import observatorio.knowledge.Page
import observatorio.knowledge.ObservationPage
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.QuarantinedRecord
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.RecordingSpan
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.ReleaseStage
import observatorio.knowledge.RetractionEntry
import observatorio.knowledge.Retrieval
import observatorio.knowledge.RevisionEntry
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesCoverage
import observatorio.knowledge.SeriesFilter
import observatorio.knowledge.SeriesOrigin
import observatorio.knowledge.Severity
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.knowledge.observation
import observatorio.knowledge.requireReadable
import observatorio.knowledge.requireReadableTimes
import observatorio.knowledge.searchWords
import org.postgresql.ds.PGSimpleDataSource

private const val COMMIT_COLUMNS =
    "c.id commit_id, c.sequence commit_sequence, c.recorded_at, c.service_id, c.parser_version, c.execution_id"

/** Marks a period that is not sub-daily, because primary key columns cannot be null. */
private val NO_START = OffsetDateTime.MIN

/**
 * Keeps everything in one PostgreSQL schema.
 *
 * SQL only selects log entries. What they mean is decided by the same Kotlin rules as in every store.
 */
class PostgresKnowledgeStore private constructor(private val dataSource: DataSource) : IngestionStore {
    companion object {
        private fun source(url: String) = PGSimpleDataSource().apply { setURL(url) }

        /**
         * Creates or updates [schema]. Needs a role that may change it. [url] has no `currentSchema`.
         * [runtimeRole], if given, may afterwards ingest and query, and nothing else.
         */
        fun migrate(url: String, schema: String = "knowledge", runtimeRole: String? = null) {
            Migrations.run(source(url), schema)
            if (runtimeRole != null) RuntimeRole.grant(source(url), schema, runtimeRole)
        }

        /** Opens [schema], which must already be up to date. Changes nothing, so any role that can read it will do. */
        fun open(url: String, schema: String = "knowledge"): PostgresKnowledgeStore {
            Migrations.verify(source(url), schema)
            return PostgresKnowledgeStore(source(url).apply { currentSchema = schema })
        }
    }

    /** One transaction on one snapshot. */
    private suspend fun <T> read(block: suspend Connection.() -> T): T = transaction(Connection.TRANSACTION_REPEATABLE_READ, true, block)

    private suspend fun <T> write(block: suspend Connection.() -> T): T = transaction(Connection.TRANSACTION_READ_COMMITTED, false, block)

    private suspend fun <T> transaction(isolation: Int, readOnly: Boolean, block: suspend Connection.() -> T): T =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { connection ->
                connection.transactionIsolation = isolation
                connection.isReadOnly = readOnly
                connection.autoCommit = false
                // Closing without a commit rolls back.
                connection.block().also { connection.commit() }
            }
        }

    /** Held by a connection of its own, so PostgreSQL releases it as soon as this process is gone. */
    override suspend fun <T> exclusively(block: suspend () -> T): T {
        val connection = withContext(Dispatchers.IO) { dataSource.connection }
        try {
            val locked = withContext(Dispatchers.IO) {
                connection.query("SELECT pg_try_advisory_lock(hashtext(current_schema() || ':writer')) locked") { it.getBoolean("locked") }
            }.single()
            if (!locked) throw AnotherWriter()
            return block()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { connection.close() }
        }
    }

    // Catalog

    override suspend fun register(entries: CatalogEntries) = write {
        query("SELECT pg_advisory_xact_lock(hashtext(current_schema() || ':catalog'))") {}
        fun <T> unique(kind: String, items: List<T>, id: (T) -> String) =
            require(items.distinctBy(id).size == items.size) { "Duplicate $kind IDs" }
        unique("source", entries.sources) { it.id }
        unique("dataset", entries.datasets) { it.id }
        unique("distribution", entries.distributions) { it.id }
        unique("indicator", entries.indicators) { it.id }
        unique("methodology", entries.methodologies) { it.id }
        unique("series", entries.series) { it.id }

        entries.sources.forEach {
            update(
                "INSERT INTO sources VALUES (?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET code = excluded.code, " +
                    "name = excluded.name, url = excluded.url",
                it.id, it.code, it.name, it.url,
            )
        }
        entries.datasets.forEach {
            exists("sources", "source", it.publisherId)
            val updated = update(
                "INSERT INTO datasets VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET code = excluded.code, " +
                    "title = excluded.title, url = excluded.url, license = excluded.license " +
                    "WHERE datasets.publisher_id = excluded.publisher_id",
                it.id, it.code, it.title, it.publisherId, it.url, it.license,
            )
            require(updated == 1) { "Dataset '${it.id}' cannot change publisher" }
        }
        entries.distributions.forEach {
            exists("datasets", "dataset", it.datasetId)
            val updated = update(
                "INSERT INTO distributions VALUES (?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET title = excluded.title, " +
                    "url = excluded.url WHERE distributions.dataset_id = excluded.dataset_id",
                it.id, it.datasetId, it.title, it.url,
            )
            require(updated == 1) { "Distribution '${it.id}' cannot change dataset" }
        }
        entries.methodologies.forEach {
            update(
                "INSERT INTO methodologies VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET title = excluded.title, " +
                    "summary = excluded.summary, url = excluded.url, effective_from = excluded.effective_from, " +
                    "effective_to = excluded.effective_to",
                it.id, it.title, it.summary, it.url, it.effectiveFrom, it.effectiveTo,
            )
        }
        entries.indicators.forEach { indicator ->
            exists("sources", "source", indicator.producerId)
            val updated = update(
                "INSERT INTO indicators VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET code = excluded.code, " +
                    "name = excluded.name, description = excluded.description " +
                    "WHERE indicators.producer_id = excluded.producer_id",
                indicator.id, indicator.code, indicator.name, indicator.producerId, indicator.description,
            )
            require(updated == 1) { "Indicator '${indicator.id}' cannot change producer" }
            indicator.methodologyIds.forEach { exists("methodologies", "methodology", it) }
            update("DELETE FROM indicator_methodologies WHERE indicator_id = ?", indicator.id)
            insert(
                "indicator_methodologies", "indicator_id, position, methodology_id",
                indicator.methodologyIds.mapIndexed { i, id -> listOf(indicator.id, i, id) },
            )
        }
        val existing = findSeries("s.id = ANY (?)", texts(entries.series.map { it.id })).associateBy { it.id }
        entries.series.forEach { new ->
            exists("indicators", "indicator", new.indicatorId)
            exists("datasets", "dataset", new.datasetId)
            existing[new.id]?.let { requireSameSeries(it, new) }
            update(
                "INSERT INTO series (id, external_code, title, indicator_id, dataset_id, frequency, transformation, unit_code, unit_name, unit_symbol, " +
                    "measured_through, origin) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET title = excluded.title, " +
                    "unit_name = excluded.unit_name, unit_symbol = excluded.unit_symbol, measured_through = excluded.measured_through",
                new.id, new.externalCode, new.title, new.indicatorId, new.datasetId, new.frequency, new.transformation,
                new.unit.code, new.unit.name, new.unit.symbol, new.measuredThrough?.toString(), new.origin,
            )
            update("DELETE FROM series_dimensions WHERE series_id = ?", new.id)
            insert(
                "series_dimensions", "series_id, position, dimension, scheme, code, label",
                new.dimensions.mapIndexed { i, it -> listOf(new.id, i, it.dimension, it.scheme, it.code, it.label) },
            )
        }
    }

    private fun Connection.exists(table: String, kind: String, id: String) =
        require(query("SELECT 1 FROM $table WHERE id = ?", id) {}.isNotEmpty()) { "Unknown $kind '$id'" }

    override suspend fun sources() = read { query("SELECT * FROM sources ORDER BY id COLLATE \"C\"", read = ::source) }

    override suspend fun datasets(publisherId: String?) = read {
        requireReadable(publisherId)
        query("SELECT * FROM datasets WHERE ?::text IS NULL OR publisher_id = ? ORDER BY id COLLATE \"C\"", publisherId, publisherId, read = ::dataset)
    }

    override suspend fun indicators(search: String?, limit: Int, offset: Int) = read {
        requireReadable(search)
        val pattern = search?.replace("\\", "\\\\")?.replace("%", "\\%")?.replace("_", "\\_")?.let { "%$it%" }
        findIndicators(
            "?::text IS NULL OR i.code ILIKE ? OR i.name ILIKE ? OR i.description ILIKE ?", pattern, pattern, pattern, pattern,
            limit = limit, offset = offset,
        )
    }

    override suspend fun series(filter: SeriesFilter, limit: Int, offset: Int) = read {
        val selected = matching(filter)
        findSeries(selected.sql, *selected.parameters.toTypedArray(), limit = limit, offset = offset)
    }

    override suspend fun searchSeries(text: String, filter: SeriesFilter, limit: Int, offset: Int) =
        read { findSeriesByText(text, filter, limit, offset) }

    override suspend fun searchIndicators(text: String?, limit: Int, offset: Int) = read { findIndicatorsByText(text, limit, offset) }

    override suspend fun dimensions(filter: SeriesFilter) = read { findDimensions(filter) }

    override suspend fun dimensionValues(dimension: String, scheme: String?, filter: SeriesFilter, search: String?, limit: Int, offset: Int) = read {
        requireReadable(dimension, scheme)
        findDimensionValues(dimension, scheme, filter, search, limit, offset)
    }

    override suspend fun sourcesById(ids: Set<String>) =
        read { query("SELECT * FROM sources WHERE id = ANY (?)", texts(ids), read = ::source) }.associateBy { it.id }

    override suspend fun datasetsById(ids: Set<String>) =
        read { query("SELECT * FROM datasets WHERE id = ANY (?)", texts(ids), read = ::dataset) }.associateBy { it.id }

    override suspend fun distributionsById(ids: Set<String>) = read {
        query("SELECT * FROM distributions WHERE id = ANY (?)", texts(ids)) {
            Distribution(it.text("id"), it.text("dataset_id"), it.text("title"), it.textOrNull("url"))
        }
    }.associateBy { it.id }

    override suspend fun indicatorsById(ids: Set<String>) =
        read { findIndicators("i.id = ANY (?)", texts(ids)) }.associateBy { it.id }

    override suspend fun methodologiesById(ids: Set<String>) = read {
        query("SELECT * FROM methodologies WHERE id = ANY (?)", texts(ids)) {
            Methodology(
                it.text("id"), it.text("title"), it.textOrNull("summary"), it.textOrNull("url"),
                it.dateOrNull("effective_from"), it.dateOrNull("effective_to"),
            )
        }
    }.associateBy { it.id }

    override suspend fun seriesById(ids: Set<String>) = read { findSeries("s.id = ANY (?)", texts(ids)) }.associateBy { it.id }

    override suspend fun retrievalsById(ids: Set<String>) = read { findRetrievals(ids) }

    override suspend fun acquisitionsOf(retrievalIds: Set<String>) = read {
        query("SELECT * FROM acquisitions WHERE retrieval_id = ANY (?)", texts(retrievalIds)) {
            it.text("retrieval_id") to ArtifactAcquisition(
                it.text("actor"), it.instant("acquired_at"), it.textOrNull("source_page"), it.textOrNull("origin_url"),
                it.textOrNull("file_name"), it.textOrNull("note"),
            )
        }
    }.toMap()

    private fun Connection.findIndicators(
        condition: String, vararg parameters: Any?, limit: Int = Int.MAX_VALUE, offset: Int = 0,
    ): List<Indicator> = query(
        "SELECT i.*, ARRAY(SELECT methodology_id FROM indicator_methodologies m WHERE m.indicator_id = i.id ORDER BY position) " +
            "methodology_ids FROM indicators i WHERE $condition ORDER BY i.id COLLATE \"C\" LIMIT ? OFFSET ?",
        *parameters, limit, offset,
    ) {
        Indicator(
            it.text("id"), it.text("code"), it.text("name"), it.text("producer_id"), it.textOrNull("description"),
            it.items("methodology_ids"),
        )
    }

    private fun Connection.findSeries(
        condition: String, vararg parameters: Any?, limit: Int = Int.MAX_VALUE, offset: Int = 0,
    ): List<Series> {
        val found = query("SELECT s.* FROM series s WHERE $condition ORDER BY s.id COLLATE \"C\" LIMIT ? OFFSET ?", *parameters, limit, offset) {
            Series(
                it.text("id"), it.text("external_code"), it.text("title"), it.text("indicator_id"), it.text("dataset_id"),
                Frequency.valueOf(it.text("frequency")), Transformation.valueOf(it.text("transformation")),
                MeasurementUnit(it.text("unit_code"), it.text("unit_name"), it.text("unit_symbol")),
                measuredThrough = it.textOrNull("measured_through")?.let(MeasuredThrough::parse), origin = SeriesOrigin.valueOf(it.text("origin")),
            )
        }
        val dimensions = query(
            "SELECT * FROM series_dimensions WHERE series_id = ANY (?) ORDER BY series_id, position", texts(found.map { it.id }),
        ) { it.text("series_id") to Dimension(it.text("dimension"), it.text("scheme"), it.text("code"), it.text("label")) }
            .groupBy({ it.first }, { it.second })
        return found.map { it.copy(dimensions = dimensions[it.id].orEmpty()) }
    }

    private fun Connection.findRetrievals(ids: Set<String>): Map<String, Retrieval> =
        query("SELECT * FROM retrievals WHERE id = ANY (?)", texts(ids), read = ::retrieval).associateBy { it.id }

    // Log

    override suspend fun head(datasetId: String): Long = read { headOf(datasetId) }

    private fun Connection.headOf(datasetId: String): Long =
        query("SELECT coalesce(max(sequence), 0) head FROM commits WHERE dataset_id = ?", datasetId) { it.getLong("head") }.single()

    override suspend fun commit(batch: PublicationBatch, basedOn: Long, now: Instant): CommitResult = try {
        insertBatch(batch, basedOn, now)
    } catch (e: SQLException) {
        // Invalid data, a broken constraint or an exceeded limit: the batch is at fault, and will be next time.
        if (e.sqlState?.take(2) in setOf("22", "23", "54")) throw IllegalArgumentException("The database refused the batch: ${e.message}", e)
        throw e
    }

    private suspend fun insertBatch(batch: PublicationBatch, basedOn: Long, now: Instant): CommitResult = write {
        // Taken first and held to the end, so writers go one at a time and each sees all earlier commits.
        val (lastSequence, lastRecordedAt) = query("SELECT * FROM log_head FOR UPDATE") {
            it.getLong("sequence") to it.instantOrNull("recorded_at")
        }.single()
        query("SELECT $COMMIT_COLUMNS FROM commits c WHERE id = ?", batch.id, read = ::commit).singleOrNull()
            ?.let { return@write CommitResult.AlreadyCommitted(it) }
        val head = headOf(batch.datasetId)
        if (head != basedOn) return@write CommitResult.Stale(head)

        batch.validate(contextOf(batch))
        batch.groupId?.let { exists("retrieval_groups", "retrieval group", it) }
        batch.cursors.keys.forEach { exists("distributions", "distribution", it) }

        val commit = Commit(batch.id, lastSequence + 1, nextRecordedAt(lastRecordedAt, now), batch.interpreter, batch.executionId)
        update("UPDATE log_head SET sequence = ?, recorded_at = ?", commit.sequence, commit.recordedAt)
        update(
            "INSERT INTO commits (sequence, id, dataset_id, recorded_at, service_id, parser_version, execution_id, group_id) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            commit.sequence, commit.id, batch.datasetId, commit.recordedAt, commit.interpreter.serviceId,
            commit.interpreter.version, commit.executionId, batch.groupId,
        )
        insertEntries(batch, commit.sequence)
        CommitResult.Committed(commit)
    }

    private fun Connection.contextOf(batch: PublicationBatch): BatchContext {
        val dataset = query("SELECT * FROM datasets WHERE id = ?", batch.datasetId, read = ::dataset).singleOrNull()
        val cited = batch.citedRevisions() + batch.revisions.map { it.id }
        val revisions = findRevisions("r.id = ANY (?)", texts(cited)).associate { it.id to it.revision }
        val series = (batch.revisions.map { it.revision.seriesId } + batch.checks.map { it.seriesId } +
            batch.notices.map { it.seriesId } + revisions.values.map { it.seriesId }).toSet()
        val methodologies = (batch.revisions.flatMap { it.revision.evidence } + batch.evidence.map { it.evidence })
            .filter { it.claim == EvidenceClaim.METHODOLOGY }.mapNotNull { it.refersTo }
        return BatchContext(
            requireNotNull(dataset) { "Unknown dataset '${batch.datasetId}'" },
            findSeries("s.id = ANY (?)", texts(series)).associateBy { it.id },
            query("SELECT id FROM methodologies WHERE id = ANY (?)", texts(methodologies)) { it.text("id") }.toSet(),
            findRetrievals(batch.citedRetrievals()),
            revisions,
            findInstitutions(batch.citedInstitutions()),
        )
    }

    private fun Connection.insertEntries(batch: PublicationBatch, sequence: Long) {
        fun rows(entries: List<List<Any?>>) = entries.mapIndexed { i, it -> listOf<Any?>(sequence, i) + it }

        val periods = batch.revisions.map { it.revision.seriesId to it.revision.period }.distinct()
        prepareStatement(
            "INSERT INTO observations (series_id, period_start, start_at, period_end, end_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
        ).use { statement ->
            periods.forEach { (series, it) ->
                statement.bind(listOf(series, it.start, it.startAt ?: NO_START, it.end, it.endAt))
                statement.addBatch()
            }
            statement.executeBatch()
        }
        insert(
            "revisions", "sequence, position, id, series_id, period_start, start_at, value, kind, stage, missing_reason",
            rows(
                batch.revisions.map { (id, it) ->
                    listOf(id, it.seriesId, it.period.start, it.period.startAt ?: NO_START, it.value, it.kind, it.stage, it.missingReason)
                },
            ),
        )
        // An existing period with another end was left alone above, so it shows up here.
        val stored = query("SELECT r.id, o.period_end, o.end_at FROM revisions r JOIN observations o USING (series_id, period_start, start_at) WHERE r.sequence = ?", sequence) {
            it.text("id") to (it.date("period_end") to it.instantOrNull("end_at"))
        }.toMap()
        batch.revisions.forEach { (id, it) ->
            require(stored[id] == it.period.end to it.period.endAt) { "${it.seriesId} has different periods with the same start" }
        }
        val derived = batch.revisions.mapNotNull { (id, it) -> it.derivation?.let { derivation -> id to derivation } }
        insert(
            "derivations", "revision_id, sequence, expected, missing, not_applicable",
            derived.map { (id, it) -> listOf(id, sequence, it.expected, texts(it.missing), texts(it.notApplicable)) },
        )
        insert(
            "derivation_inputs", "revision_id, position, input_revision_id",
            derived.flatMap { (id, it) -> it.inputs.mapIndexed { i, input -> listOf(id, i, input.revisionId) } },
        )
        // Legal entities first, since institutions refer to them.
        batch.institutions.sortedBy { it.legalEntityId != null }.forEach {
            update(
                "INSERT INTO institutions (id, kind, scheme, code, legal_entity_id) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                it.id, it.kind, it.scheme.code, it.code, it.legalEntityId,
            )
        }
        insert(
            "institution_statements",
            "sequence, position, institution_id, register, period_start, period_end, listed, name, attribute_names, attribute_values, group_ids, retrieval_id, locator",
            rows(
                batch.statements.map {
                    listOf(
                        it.institutionId, it.register, it.period.start, it.period.end, it.listed, it.name, texts(it.attributes.keys), texts(it.attributes.values),
                        texts(it.groupIds), it.source.retrievalId, it.source.locator,
                    )
                },
            ),
        )
        insert(
            "evidence", "sequence, position, revision_id, retrieval_id, claim, locator, claim_date, refers_to",
            rows(
                (batch.revisions.flatMap { (id, revision) -> revision.evidence.map { id to it } } +
                    batch.evidence.map { it.revisionId to it.evidence })
                    .map { (id, it) -> listOf(id, it.retrievalId, it.claim, it.locator, it.date, it.refersTo) },
            ),
        )
        batch.retractions.forEach {
            val inserted = update(
                "INSERT INTO retractions (revision_id, sequence, reason) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
                it.revisionId, sequence, it.reason,
            )
            require(inserted == 1) { "Revision '${it.revisionId}' is already retracted" }
        }
        insert(
            "checks", "sequence, position, series_id, distribution_id, from_date, to_date, checked_at, retrieval_ids, except_dates",
            rows(
                batch.checks.map {
                    listOf(
                        it.seriesId, it.distributionId, it.from, it.to, it.checkedAt, texts(it.retrievalIds),
                        Items("date", it.except.sorted().map(Date::valueOf)),
                    )
                },
            ),
        )
        batch.modificationDateMeaning?.let {
            update(
                "INSERT INTO dataset_interpretations (sequence, dataset_id, modification_date_meaning) VALUES (?, ?, ?)",
                sequence, batch.datasetId, it,
            )
        }
        insert(
            "notices", "sequence, position, series_id, period_start, retrieval_id, locator, published_on, modified_on",
            rows(
                batch.notices.map {
                    listOf(it.seriesId, it.periodStart, it.source.retrievalId, it.source.locator, it.publishedOn, it.modifiedOn)
                },
            ),
        )
        insert(
            "findings",
            "sequence, position, dataset_id, rule_id, dimension, severity, message, series_id, period_start, evidence_retrievals, evidence_locators",
            rows(
                batch.findings.map {
                    listOf(it.datasetId, it.ruleId, it.dimension, it.severity, it.message, it.seriesId, it.periodStart) + pointers(it.evidence)
                },
            ),
        )
        insert(
            "quarantine",
            "sequence, position, dataset_id, series_id, period_start, content, reasons, evidence_retrievals, evidence_locators",
            rows(
                batch.quarantine.map {
                    listOf(it.datasetId, it.seriesId, it.periodStart, it.content, texts(it.reasons)) + pointers(it.evidence)
                },
            ),
        )
        batch.cursors.forEach { (distribution, cursor) ->
            update("INSERT INTO cursors (distribution_id, sequence, cursor) VALUES (?, ?, ?)", distribution, sequence, cursor)
        }
    }

    private fun Connection.findRevisions(condition: String, vararg parameters: Any?): List<RevisionEntry> {
        class Row(val id: String, val commit: Commit, val derived: Boolean, val revision: (List<Evidence>, List<DerivationInput>) -> RecordedRevision)

        val rows = query(
            "SELECT r.*, o.period_end, o.end_at, d.expected, d.missing, d.not_applicable, $COMMIT_COLUMNS FROM revisions r JOIN commits c USING (sequence) " +
                "JOIN observations o USING (series_id, period_start, start_at) LEFT JOIN derivations d ON d.revision_id = r.id WHERE $condition " +
                "ORDER BY r.period_start, r.start_at, r.sequence, r.position",
            *parameters,
        ) {
            val endAt = it.instantOrNull("end_at")
            val seriesId = it.text("series_id")
            val period = ReferencePeriod(
                it.date("period_start"), it.date("period_end"), if (endAt == null) null else it.instant("start_at"), endAt,
            )
            val value: BigDecimal? = it.getBigDecimal("value")
            val kind = ValueKind.valueOf(it.text("kind"))
            val stage = ReleaseStage.valueOf(it.text("stage"))
            val reason = it.textOrNull("missing_reason")?.let(MissingReason::valueOf)
            val expected = it.getInt("expected").takeUnless { _ -> it.wasNull() }
            val missing = if (expected == null) emptyList() else it.items<String>("missing")
            val notApplicable = if (expected == null) emptyList() else it.items<String>("not_applicable")
            Row(it.text("id"), commit(it), expected != null) { evidence, inputs ->
                RecordedRevision(seriesId, period, value, kind, evidence, stage, reason, expected?.let { Derivation(inputs, expected, missing, notApplicable) })
            }
        }
        val derived = rows.filter { it.derived }.map { it.id }
        val inputs = if (derived.isEmpty()) emptyMap() else query(
            "SELECT i.*, r.series_id FROM derivation_inputs i JOIN revisions r ON r.id = i.input_revision_id WHERE i.revision_id = ANY (?) ORDER BY i.revision_id, i.position", texts(derived),
        ) { it.text("revision_id") to DerivationInput(it.text("input_revision_id"), it.text("series_id")) }.groupBy({ it.first }, { it.second })
        // The revision's own evidence is what was recorded in the same commit.
        val evidence = query(
            "SELECT e.* FROM evidence e JOIN revisions r ON r.id = e.revision_id AND r.sequence = e.sequence " +
                "WHERE e.revision_id = ANY (?) ORDER BY e.sequence, e.position",
            texts(rows.map { it.id }),
        ) { it.text("revision_id") to evidence(it) }.groupBy({ it.first }, { it.second })
        return rows.map { RevisionEntry(it.id, it.revision(evidence.getValue(it.id), inputs[it.id].orEmpty()), it.commit) }
    }

    override suspend fun logs(seriesId: String, from: LocalDate?, to: LocalDate?) = read { findLogs(seriesId, from, to) }

    private fun Connection.findLogs(seriesId: String, from: LocalDate?, to: LocalDate?): Map<ReferencePeriod, ObservationLog> = findLogs(
        "r.series_id = ? AND r.period_start BETWEEN coalesce(?::date, '-infinity') AND coalesce(?::date, 'infinity')", seriesId, from, to,
    )[seriesId].orEmpty()

    /** The logs of every period starting on one of [days], which are in either order. */
    private fun Connection.findLogs(seriesId: String, days: List<LocalDate>): Map<ReferencePeriod, ObservationLog> = findLogs(
        "r.series_id = ? AND r.period_start BETWEEN ? AND ? AND r.period_start = ANY (?)",
        seriesId, days.min(), days.max(), Items("date", days.map(Date::valueOf)),
    )[seriesId].orEmpty()

    /** The logs of every period starting on one of [days], each a series and a date. */
    private fun Connection.findLogs(days: List<Pair<String, LocalDate>>): Map<String, Map<ReferencePeriod, ObservationLog>> = findLogs(
        "(r.series_id, r.period_start) IN (SELECT * FROM unnest(?, ?))",
        texts(days.map { it.first }), Items("date", days.map { Date.valueOf(it.second) }),
    )

    /** By series, then by period in order, for the revisions `r` that meet [condition]. It must not split a period's revisions. */
    private fun Connection.findLogs(condition: String, vararg parameters: Any?): Map<String, Map<ReferencePeriod, ObservationLog>> {
        val revisions = findRevisions(condition, *parameters)
        if (revisions.isEmpty()) return emptyMap()
        val ids = texts(revisions.map { it.id })
        val series = texts(revisions.map { it.revision.seriesId }.distinct())
        val evidence = query(
            "SELECT e.*, $COMMIT_COLUMNS FROM evidence e JOIN commits c USING (sequence) JOIN revisions r ON r.id = e.revision_id " +
                "WHERE e.revision_id = ANY (?) AND e.sequence > r.sequence ORDER BY e.sequence, e.position",
            ids,
        ) { EvidenceEntry(it.text("revision_id"), evidence(it), commit(it)) }.groupBy { it.revisionId }
        val retractions = query(
            "SELECT t.*, $COMMIT_COLUMNS FROM retractions t JOIN commits c USING (sequence) WHERE revision_id = ANY (?)", ids,
        ) { RetractionEntry(it.text("revision_id"), it.text("reason"), commit(it)) }.associateBy { it.revisionId }
        val checks = query(
            "SELECT k.*, $COMMIT_COLUMNS FROM checks k JOIN commits c USING (sequence) WHERE series_id = ANY (?) ORDER BY sequence, position", series,
        ) { CheckEntry(check(it), commit(it)) }.groupBy { it.check.seriesId }
        val meanings = query(
            "SELECT s.id series_id, d.*, $COMMIT_COLUMNS FROM dataset_interpretations d JOIN commits c USING (sequence) " +
                "JOIN series s ON s.dataset_id = d.dataset_id WHERE s.id = ANY (?) ORDER BY sequence",
            series,
        ) {
            it.text("series_id") to DatasetInterpretationEntry(
                it.text("dataset_id"), ModificationDateMeaning.valueOf(it.text("modification_date_meaning")), commit(it),
            )
        }.groupBy({ it.first }, { it.second })
        return revisions.groupBy { it.revision.seriesId }.mapValues { (id, ofSeries) ->
            ofSeries.groupBy { it.revision.period }.mapValues { (period, entries) ->
                ObservationLog(
                    entries,
                    entries.flatMap { evidence[it.id].orEmpty() },
                    entries.mapNotNull { retractions[it.id] },
                    checks[id].orEmpty().filter { it.check.covers(period) },
                    meanings[id].orEmpty(),
                )
            }
        }
    }

    /** Applies the shared rules to stored logs, keeping their order. */
    private fun Connection.answer(logs: Collection<ObservationLog>, asOf: LocalDate?, recordedBy: Instant?): List<Observation> {
        val cited = logs.flatMapTo(mutableSetOf()) { log ->
            log.revisions.flatMap { it.revision.evidence }.map { it.retrievalId } + log.evidence.map { it.evidence.retrievalId }
        }
        val retrievals = findRetrievals(cited)
        return logs.mapNotNull { it.observation(asOf, recordedBy, retrievals::getValue) }
    }

    /**
     * True unless what is known of revision `r` at the two times of [timesOf] cannot include it.
     *
     * Leaves the decision on the others to the shared rules. Written as scalar subqueries because PostgreSQL would
     * answer EXISTS by reading all evidence there is.
     */
    private val maybeKnown = "(?::timestamptz IS NULL OR (SELECT c.recorded_at <= ? FROM commits c WHERE c.sequence = r.sequence)) " +
        "AND (?::date IS NULL OR (SELECT true FROM evidence e JOIN retrievals t ON t.id = e.retrieval_id " +
        "WHERE e.revision_id = r.id AND (e.claim_date <= ? OR t.retrieved_at < ?) LIMIT 1))"

    /** The parameters of [maybeKnown]. */
    private fun timesOf(asOf: LocalDate?, recordedBy: Instant?): Array<Any?> =
        arrayOf(recordedBy, recordedBy, asOf, asOf, asOf?.plusDays(1)?.atStartOfDay(KNOWLEDGE_ZONE)?.toInstant())

    override suspend fun observations(query: ObservationQuery): ObservationPage = read {
        val found = mutableListOf<Observation>()
        var from = query.from
        var to = query.to
        val direction = if (query.latest) "DESC" else "ASC"
        var periods = query.limit + 1
        // Some periods may turn out to be unknown, so keep reading until there are enough.
        while (found.size <= query.limit) {
            currentCoroutineContext().ensureActive()
            val days = query(
                "SELECT DISTINCT r.period_start, r.start_at FROM revisions r WHERE r.series_id = ? " +
                    "AND r.period_start BETWEEN coalesce(?::date, '-infinity') AND coalesce(?::date, 'infinity') AND $maybeKnown " +
                    "ORDER BY r.period_start $direction, r.start_at $direction LIMIT ?",
                query.seriesId, from, to, *timesOf(query.asOf, query.recordedBy), periods,
            ) { it.date("period_start") }
            if (days.isEmpty()) break
            // All periods that start on the last day belong to this part, even those beyond its size.
            val part = answer(findLogs(query.seriesId, days.distinct()).values, query.asOf, query.recordedBy)
            if (query.latest) found.addAll(0, part) else found += part
            if (days.size < periods) break
            if (query.latest) to = days.last().minusDays(1) else from = days.last().plusDays(1)
            // The more were in vain, the more to try at once.
            periods = (periods * 10L).coerceIn(1_000, 10_000).toInt()
        }
        val snapshot = query(
            "SELECT recorded_at FROM commits WHERE ?::timestamptz IS NULL OR recorded_at <= ? ORDER BY sequence DESC LIMIT 1",
            query.recordedBy, query.recordedBy,
        ) { it.instant("recorded_at") }.singleOrNull()
        val kept = if (query.latest) found.takeLast(query.limit) else found.take(query.limit)
        ObservationPage(kept, truncated = found.size > query.limit, snapshot)
    }

    override suspend fun observation(
        seriesId: String,
        periodStart: LocalDate,
        startAt: Instant?,
        asOf: LocalDate?,
        recordedBy: Instant?,
    ): Observation? = read {
        requireReadableTimes(listOf(periodStart, asOf), listOf(startAt, recordedBy))
        val log = findLogs(seriesId, periodStart, periodStart).entries.find { it.key.startAt == startAt }?.value
        answer(listOfNotNull(log), asOf, recordedBy).singleOrNull()
    }

    override suspend fun latest(seriesIds: Set<String>, asOf: LocalDate?, recordedBy: Instant?): Map<String, Observation> = read {
        requireReadableTimes(listOf(asOf), listOf(recordedBy))
        val found = mutableMapOf<String, Observation>()
        // Where to go on looking, backwards. A null date is the end of the series.
        var open: Map<String, LocalDate?> = seriesIds.associateWith { null }
        var days = 1
        while (open.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val candidates = query(
                "SELECT w.series_id, p.period_start FROM unnest(?, ?) w (series_id, before) CROSS JOIN LATERAL (" +
                    "SELECT DISTINCT r.period_start FROM revisions r WHERE r.series_id = w.series_id " +
                    "AND r.period_start < coalesce(w.before, 'infinity') AND r.kind <> 'MISSING' AND $maybeKnown " +
                    "ORDER BY r.period_start DESC LIMIT ?) p",
                texts(open.keys), Items("date", open.values.map { it?.let(Date::valueOf) }), *timesOf(asOf, recordedBy), days,
            ) { it.text("series_id") to it.date("period_start") }
            val logs = findLogs(candidates)
            logs.forEach { (id, periods) ->
                answer(periods.values, asOf, recordedBy).lastOrNull { it.holdsValue }?.let { found[id] = it }
            }
            open = candidates.groupBy({ it.first }, { it.second }).filter { (id, tried) -> id !in found && tried.size == days }
                .mapValues { (_, tried) -> tried.min() }
            days = minOf(days * 10, 1000)
        }
        found
    }

    override suspend fun coverage(seriesIds: Set<String>): Map<String, SeriesCoverage> = read {
        val ids = texts(seriesIds)
        // Whichever version of a period is current, it has a value if all versions have one, and none if none has.
        val versions = "WITH versions AS (SELECT r.series_id, r.period_start, r.start_at, bool_or(r.kind = 'MISSING') some_missing, " +
            "bool_and(r.kind = 'MISSING') all_missing, max(r.sequence) latest FROM revisions r WHERE r.series_id = ANY (?) " +
            "AND NOT EXISTS (SELECT 1 FROM retractions t WHERE t.revision_id = r.id) GROUP BY r.series_id, r.period_start, r.start_at) "
        val undecided = query(
            versions + "SELECT DISTINCT series_id, period_start FROM versions WHERE some_missing AND NOT all_missing", ids,
        ) { it.text("series_id") to it.date("period_start") }
        // So only the others need the shared rules.
        val decided = findLogs(undecided).mapValues { (_, periods) ->
            // Days may also have periods that are decided already.
            val mixed = periods.filterValues { log ->
                val retracted = log.retractions.mapTo(mutableSetOf()) { it.revisionId }
                log.revisions.filter { it.id !in retracted }.distinctBy { it.revision.kind == ValueKind.MISSING }.size > 1
            }
            answer(mixed.values, null, null)
        }
        query(
            versions + "SELECT s.id, v.*, o.period_end, o.start_at last_start, o.end_at, c.recorded_at, " +
                "(SELECT max(k.checked_at) FROM checks k WHERE k.series_id = s.id) checked_at FROM series s LEFT JOIN (" +
                "SELECT series_id, count(*) periods, count(*) FILTER (WHERE all_missing) missing, min(period_start) first_period, " +
                "max(period_start) last_period, max(period_start) FILTER (WHERE NOT some_missing) last_value, max(latest) latest " +
                "FROM versions GROUP BY series_id) v ON v.series_id = s.id LEFT JOIN LATERAL (" +
                "SELECT * FROM observations o WHERE o.series_id = s.id AND o.period_start = v.last_period AND EXISTS (" +
                "SELECT 1 FROM revisions r WHERE (r.series_id, r.period_start, r.start_at) = (o.series_id, o.period_start, o.start_at) " +
                "AND NOT EXISTS (SELECT 1 FROM retractions t WHERE t.revision_id = r.id)) ORDER BY o.start_at DESC LIMIT 1) o ON true " +
                "LEFT JOIN commits c ON c.sequence = v.latest WHERE s.id = ANY (?)",
            ids, ids,
        ) {
            val others = decided[it.text("id")].orEmpty()
            val endAt = it.instantOrNull("end_at")
            it.text("id") to SeriesCoverage(
                it.dateOrNull("first_period"),
                it.dateOrNull("last_period")?.let { start -> ReferencePeriod(start, it.date("period_end"), endAt?.let { _ -> it.instant("last_start") }, endAt) },
                (others.filter(Observation::holdsValue).map { other -> other.period.start } + listOfNotNull(it.dateOrNull("last_value"))).maxOrNull(),
                it.getInt("periods"),
                it.getInt("missing") + others.count { other -> !other.holdsValue },
                it.instantOrNull("recorded_at"),
                it.instantOrNull("checked_at"),
            )
        }.toMap()
    }

    override suspend fun findingsAbout(seriesId: String, periodStart: LocalDate?, limit: Int) = read {
        requireReadableTimes(listOf(periodStart))
        findFindings("f.series_id = ? AND (?::date IS NULL OR f.period_start = ?) ORDER BY sequence DESC, position DESC LIMIT ?", seriesId, periodStart, periodStart, limit)
            .map { (it, commit) -> Noted(it, commit) }
    }

    override suspend fun quarantinedOf(seriesId: String, periodStart: LocalDate?, limit: Int) = read {
        requireReadableTimes(listOf(periodStart))
        findQuarantine("q.series_id = ? AND (?::date IS NULL OR q.period_start = ?) ORDER BY sequence DESC, position DESC LIMIT ?", seriesId, periodStart, periodStart, limit)
            .map { (it, commit) -> Noted(it, commit) }
    }

    override suspend fun recordingSpan(): RecordingSpan? = read {
        query("SELECT min(recorded_at) first, max(recorded_at) last FROM commits HAVING count(*) > 0") { RecordingSpan(it.instant("first"), it.instant("last")) }
            .singleOrNull()
    }

    // Institutions

    private fun Connection.findInstitutions(ids: Set<String>): Map<String, Institution> =
        query("SELECT * FROM institutions WHERE id = ANY (?)", texts(ids), read = ::institution).associateBy { it.id }

    override suspend fun institutionsById(ids: Set<String>) = read { findNamed("i.id = ANY (?)", texts(ids)) }.associateBy { it.institution.id }

    /** The name is the one of the latest period, as last corrected. */
    private fun Connection.findNamed(condition: String, vararg parameters: Any?, limit: Int = Int.MAX_VALUE, offset: Int = 0): List<NamedInstitution> = query(
        "SELECT i.*, (SELECT s.name FROM institution_statements s WHERE s.institution_id = i.id AND s.listed ORDER BY s.period_start DESC, s.sequence DESC, s.position DESC LIMIT 1) name " +
            "FROM institutions i WHERE $condition ORDER BY i.id COLLATE \"C\" LIMIT ? OFFSET ?",
        *parameters, limit, offset,
    ) { NamedInstitution(institution(it), it.textOrNull("name")) }

    override suspend fun institutions(search: String?, filter: InstitutionFilter, limit: Int, offset: Int) = read {
        val conditions = searchWords(search).map { word ->
            val columns = containing(listOf("i.code"), word)
            val names = containing(listOf("s.name"), word)
            Fragment("(${columns.sql} OR EXISTS (SELECT 1 FROM institution_statements s WHERE s.institution_id = i.id AND ${names.sql}))", columns.parameters + names.parameters)
        } + listOfNotNull(
            filter.kind?.let { Fragment("i.kind = ?", it) },
            filter.memberOf?.let {
                Fragment("i.id IN (SELECT l.institution_id FROM ($LATEST_STATEMENTS s.period_start = ? $LATEST_ORDER) l WHERE l.listed AND ? = ANY (l.group_ids))", filter.periodStart, it)
            },
        )
        val all = conditions.join(" AND ", "true")
        val total = query("SELECT count(*) total FROM institutions i WHERE ${all.sql}", *all.parameters.toTypedArray()) { it.getInt("total") }.single()
        Page(total, findNamed(all.sql, *all.parameters.toTypedArray(), limit = limit, offset = offset))
    }

    override suspend fun register(register: String, periodStart: LocalDate) = read {
        requireReadable(register)
        requireReadableTimes(listOf(periodStart))
        query(
            "SELECT l.*, $COMMIT_COLUMNS FROM ($LATEST_STATEMENTS s.register = ? AND s.period_start = ? $LATEST_ORDER) l " +
                "JOIN commits c USING (sequence) WHERE l.listed ORDER BY l.institution_id COLLATE \"C\"",
            register, periodStart, read = ::statement,
        )
    }

    override suspend fun statementsAbout(institutionId: String, limit: Int) = read {
        requireReadable(institutionId)
        query(
            "SELECT s.*, $COMMIT_COLUMNS FROM institution_statements s JOIN commits c USING (sequence) WHERE s.institution_id = ? " +
                "ORDER BY s.period_start DESC, s.sequence DESC, s.position DESC LIMIT ?",
            institutionId, limit, read = ::statement,
        )
    }

    override suspend fun registerPeriods(register: String) = read {
        requireReadable(register)
        query("SELECT DISTINCT period_start FROM institution_statements WHERE register = ? ORDER BY period_start", register) { it.date("period_start") }
    }

    // Retrieval and synchronization

    override suspend fun record(retrieval: Retrieval, requestKey: String): Unit = write { insertRetrieval(retrieval, requestKey) }

    override suspend fun record(retrieval: Retrieval, requestKey: String, acquisition: Acquisition): Unit = write {
        checkAcquisition(retrieval, acquisition)
        insertRetrieval(retrieval, requestKey)
        update(
            "INSERT INTO acquisitions (retrieval_id, actor, acquired_at, source_page, origin_url, file_name, note) VALUES (?, ?, ?, ?, ?, ?, ?)",
            retrieval.id, acquisition.actor, acquisition.acquiredAt, acquisition.sourcePage, acquisition.originUrl, acquisition.fileName,
            acquisition.note,
        )
    }

    override suspend fun acquired(datasetId: String): List<Acquired> = read {
        query(
            "SELECT r.*, a.actor, a.acquired_at, a.source_page, a.origin_url, a.file_name, a.note, " +
                "EXISTS (SELECT 1 FROM retrieval_group_members m WHERE m.retrieval_id = r.id) claimed " +
                "FROM acquisitions a JOIN retrievals r ON r.id = a.retrieval_id WHERE r.dataset_id = ? ORDER BY r.retrieved_at, r.id",
            datasetId,
        ) {
            Acquired(
                retrieval(it),
                Acquisition(
                    it.text("id"), it.text("actor"), it.instant("acquired_at"), it.textOrNull("source_page"), it.textOrNull("origin_url"),
                    it.textOrNull("file_name"), it.textOrNull("note"),
                ),
                it.getBoolean("claimed"),
            )
        }
    }

    private fun Connection.insertRetrieval(retrieval: Retrieval, requestKey: String) {
        val belongs = query("SELECT 1 FROM distributions WHERE id = ? AND dataset_id = ?", retrieval.distributionId, retrieval.datasetId) {}
        require(belongs.isNotEmpty()) { "Retrieval '${retrieval.id}' names a distribution of another dataset" }
        val inserted = update(
            "INSERT INTO retrievals (id, dataset_id, distribution_id, retrieved_at, request_url, request_key, content_sha256, " +
                "content_type, byte_count, retained, http_status, header_names, header_values) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
            retrieval.id, retrieval.datasetId, retrieval.distributionId, retrieval.retrievedAt, retrieval.requestUrl, requestKey,
            retrieval.contentSha256, retrieval.contentType, retrieval.byteCount, retrieval.retained, retrieval.httpStatus,
            texts(retrieval.responseHeaders.keys), texts(retrieval.responseHeaders.values),
        )
        require(inserted == 1) { "Duplicate retrieval ID '${retrieval.id}'" }
    }

    override suspend fun unclaimed(requestKeys: Set<String>, since: Instant): Map<String, Retrieval> = read {
        query(
            "SELECT * FROM retrievals r WHERE request_key = ANY (?) AND retrieved_at >= ? " +
                "AND NOT EXISTS (SELECT 1 FROM retrieval_group_members m WHERE m.retrieval_id = r.id) ORDER BY retrieved_at",
            texts(requestKeys), since,
        ) { it.text("request_key") to retrieval(it) }.toMap()
    }

    override suspend fun close(group: RetrievalGroup): Unit = write {
        group.retrievalIds.forEach { exists("retrievals", "retrieval", it) }
        val inserted = update(
            "INSERT INTO retrieval_groups (id, dataset_id, distribution_id, service_id, series_ids, from_date, to_date, captured_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
            group.id, group.datasetId, group.distributionId, group.serviceId, texts(group.seriesIds), group.from, group.to, group.capturedAt,
        )
        require(inserted == 1) { "Duplicate group ID '${group.id}'" }
        insert(
            "retrieval_group_members", "group_id, position, retrieval_id",
            group.retrievalIds.mapIndexed { i, it -> listOf(group.id, i, it) },
        )
    }

    override suspend fun groups(datasetId: String) = read { findGroups("g.dataset_id = ?", datasetId) }

    override suspend fun uninterpretedGroups(datasetId: String) = read {
        findGroups("g.dataset_id = ? AND NOT EXISTS (SELECT 1 FROM commits c WHERE c.group_id = g.id)", datasetId)
    }

    private fun Connection.findGroups(condition: String, vararg parameters: Any?): List<RetrievalGroup> = query(
        "SELECT g.*, ARRAY(SELECT retrieval_id FROM retrieval_group_members m WHERE m.group_id = g.id ORDER BY m.position) " +
            "retrieval_ids FROM retrieval_groups g WHERE $condition ORDER BY g.captured_at, g.position",
        *parameters,
    ) {
        RetrievalGroup(
            it.text("id"), it.text("dataset_id"), it.text("distribution_id"), it.text("service_id"), it.items("series_ids"),
            it.date("from_date"), it.date("to_date"), it.instant("captured_at"), it.items("retrieval_ids"),
        )
    }

    override suspend fun record(attempt: Attempt): Unit = write {
        update(
            "INSERT INTO attempts (dataset_id, distribution_id, series_ids, from_date, to_date, attempted_at, outcome, " +
                "service_version, message, retry_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            attempt.datasetId, attempt.distributionId, texts(attempt.seriesIds), attempt.from, attempt.to, attempt.at,
            attempt.outcome, attempt.serviceVersion, attempt.message, attempt.retryAt,
        )
    }

    override suspend fun attempts(datasetId: String) = read {
        query("SELECT * FROM attempts WHERE dataset_id = ? ORDER BY position", datasetId) {
            Attempt(
                it.text("dataset_id"), it.text("distribution_id"), it.items("series_ids"), it.date("from_date"), it.date("to_date"),
                it.instant("attempted_at"), AttemptOutcome.valueOf(it.text("outcome")), it.text("service_version"),
                it.textOrNull("message"), it.instantOrNull("retry_at"),
            )
        }
    }

    override suspend fun checks(seriesId: String) =
        read { query("SELECT * FROM checks WHERE series_id = ? ORDER BY sequence, position", seriesId, read = ::check) }

    override suspend fun notices(seriesId: String) = read {
        query("SELECT * FROM notices WHERE series_id = ? ORDER BY sequence, position", seriesId) {
            PublicationNotice(
                it.text("series_id"), it.date("period_start"), ArtifactPointer(it.text("retrieval_id"), it.textOrNull("locator")),
                it.dateOrNull("published_on"), it.dateOrNull("modified_on"),
            )
        }
    }

    override suspend fun cursor(distributionId: String) = read {
        query("SELECT cursor FROM cursors WHERE distribution_id = ? ORDER BY sequence DESC LIMIT 1", distributionId) { it.text("cursor") }
            .singleOrNull()
    }

    // Reports and quality

    override suspend fun open(execution: Execution): Unit = write {
        val inserted = update(
            "INSERT INTO executions VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
            execution.id, execution.serviceId, execution.trigger, execution.startedAt, execution.finishedAt, execution.outcome,
            *details(execution),
        )
        require(inserted == 1) { "Duplicate execution ID '${execution.id}'" }
    }

    override suspend fun finish(execution: Execution): Unit = write {
        val updated = update(
            "UPDATE executions SET finished_at = ?, outcome = ?, requested = ?, count_names = ?, count_values = ?, missing = ?, " +
                "condition_series = ?, conditions = ? WHERE id = ? AND finished_at IS NULL",
            execution.finishedAt, execution.outcome, *details(execution), execution.id,
        )
        require(updated == 1) { "Execution '${execution.id}' is unknown or already finished" }
    }

    private fun details(it: Execution): Array<Any?> = arrayOf(
        texts(it.requested), texts(it.counts.keys), Items("int4", it.counts.values), texts(it.missing),
        texts(it.conditions.keys), texts(it.conditions.values),
    )

    override suspend fun executions(limit: Int) = read {
        query("SELECT * FROM executions ORDER BY started_at DESC LIMIT ?", limit) {
            Execution(
                it.text("id"), it.text("service_id"), it.text("trigger"), it.instant("started_at"), it.instantOrNull("finished_at"),
                it.textOrNull("outcome")?.let(ExecutionOutcome::valueOf), it.items("requested"),
                it.items<String>("count_names").zip(it.items<Int>("count_values")).toMap(), it.items("missing"),
                it.items<String>("condition_series").zip(it.items<String>("conditions")).toMap(),
            )
        }
    }

    override suspend fun findings(datasetId: String) = read { findFindings("f.dataset_id = ? ORDER BY sequence, position", datasetId) }

    private fun Connection.findFindings(conditionAndOrder: String, vararg parameters: Any?): List<Recorded<Finding>> =
        query("SELECT f.*, $COMMIT_COLUMNS FROM findings f JOIN commits c USING (sequence) WHERE $conditionAndOrder", *parameters) {
            Recorded(
                Finding(
                    it.text("rule_id"), QualityDimension.valueOf(it.text("dimension")), Severity.valueOf(it.text("severity")),
                    it.text("dataset_id"), it.text("message"), it.textOrNull("series_id"), it.dateOrNull("period_start"), pointers(it),
                ),
                commit(it),
            )
        }

    override suspend fun quarantine(datasetId: String) = read { findQuarantine("q.dataset_id = ? ORDER BY sequence, position", datasetId) }

    private fun Connection.findQuarantine(conditionAndOrder: String, vararg parameters: Any?): List<Recorded<QuarantinedRecord>> =
        query("SELECT q.*, $COMMIT_COLUMNS FROM quarantine q JOIN commits c USING (sequence) WHERE $conditionAndOrder", *parameters) {
            Recorded(
                QuarantinedRecord(
                    it.text("dataset_id"), it.textOrNull("series_id"), it.dateOrNull("period_start"), it.text("content"), it.items("reasons"),
                    pointers(it),
                ),
                commit(it),
            )
        }
}

private fun source(it: ResultSet) = Source(it.text("id"), it.text("code"), it.text("name"), it.textOrNull("url"))

private fun dataset(it: ResultSet) = Dataset(
    it.text("id"), it.text("code"), it.text("title"), it.text("publisher_id"), it.textOrNull("url"), it.textOrNull("license"),
)

/** What each register last said about each institution for each period. The condition goes between the two. */
private const val LATEST_STATEMENTS = "SELECT DISTINCT ON (s.register, s.institution_id, s.period_start) s.* FROM institution_statements s WHERE"
private const val LATEST_ORDER = "ORDER BY s.register, s.institution_id, s.period_start, s.sequence DESC, s.position DESC"

private fun institution(it: ResultSet) =
    Institution(InstitutionScheme.entries.single { scheme -> scheme.code == it.text("scheme") }, it.text("code"), it.textOrNull("legal_entity_id"))

private fun statement(it: ResultSet) = Noted(
    InstitutionStatement(
        it.text("institution_id"), it.text("register"), ReferencePeriod(it.date("period_start"), it.date("period_end")), it.textOrNull("name"),
        ArtifactPointer(it.text("retrieval_id"), it.textOrNull("locator")), it.items("group_ids"),
        it.items<String>("attribute_names").zip(it.items<String>("attribute_values")).toMap(),
    ),
    commit(it),
)

private fun retrieval(it: ResultSet) = Retrieval(
    it.text("id"), it.text("dataset_id"), it.text("distribution_id"), it.instant("retrieved_at"), it.text("request_url"),
    it.text("content_sha256"), it.textOrNull("content_type"), it.getLong("byte_count").takeUnless { _ -> it.wasNull() },
    it.getBoolean("retained"), it.getInt("http_status").takeUnless { _ -> it.wasNull() },
    it.items<String>("header_names").zip(it.items<String>("header_values")).toMap(),
)

private fun commit(it: ResultSet) = Commit(
    it.text("commit_id"), it.getLong("commit_sequence"), it.instant("recorded_at"),
    Interpreter(it.text("service_id"), it.text("parser_version")), it.textOrNull("execution_id"),
)

private fun evidence(it: ResultSet) = Evidence(
    it.text("retrieval_id"), EvidenceClaim.valueOf(it.text("claim")), it.textOrNull("locator"), it.dateOrNull("claim_date"),
    it.textOrNull("refers_to"),
)

private fun check(it: ResultSet) = Check(
    it.text("series_id"), it.text("distribution_id"), it.date("from_date"), it.date("to_date"), it.instant("checked_at"),
    it.items("retrieval_ids"), it.items<Date>("except_dates").mapTo(mutableSetOf(), Date::toLocalDate),
)

private fun pointers(pointers: List<ArtifactPointer>) = listOf(texts(pointers.map { it.retrievalId }), texts(pointers.map { it.locator }))

private fun pointers(it: ResultSet) =
    it.items<String>("evidence_retrievals").zip(it.items<String?>("evidence_locators")) { id, locator -> ArtifactPointer(id, locator) }
