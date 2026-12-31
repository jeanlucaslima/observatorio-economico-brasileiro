package observatorio.ingestion

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import observatorio.knowledge.ArtifactAcquisition
import observatorio.knowledge.ArtifactPointer
import observatorio.knowledge.Check
import observatorio.knowledge.CurrentBasis
import observatorio.knowledge.Dataset
import observatorio.knowledge.Derivation
import observatorio.knowledge.DerivationInput
import observatorio.knowledge.Dimension
import observatorio.knowledge.DimensionFacet
import observatorio.knowledge.DimensionFilter
import observatorio.knowledge.DimensionValue
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.Institution
import observatorio.knowledge.InstitutionFilter
import observatorio.knowledge.InstitutionKind
import observatorio.knowledge.InstitutionScheme
import observatorio.knowledge.InstitutionStatement
import observatorio.knowledge.Interpreter
import observatorio.knowledge.MeasuredThrough
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.Methodology
import observatorio.knowledge.MissingReason
import observatorio.knowledge.ModificationDateMeaning
import observatorio.knowledge.NamedInstitution
import observatorio.knowledge.Noted
import observatorio.knowledge.ObservationQuery
import observatorio.knowledge.Page
import observatorio.knowledge.PublicationNotice
import observatorio.knowledge.QualityDimension
import observatorio.knowledge.QuarantinedRecord
import observatorio.knowledge.RecordedRevision
import observatorio.knowledge.RecordingSpan
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Retrieval
import observatorio.knowledge.Series
import observatorio.knowledge.SeriesCoverage
import observatorio.knowledge.SeriesFilter
import observatorio.knowledge.SeriesOrigin
import observatorio.knowledge.Severity
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.knowledge.coverageOf

/** What every [IngestionStore] must do. Each implementation runs all of it. */
abstract class IngestionStoreContract {
    /** An empty store. */
    protected abstract fun newStore(): IngestionStore

    protected val store: IngestionStore by lazy { newStore().also { runBlocking { it.prepare() } } }

    protected suspend fun IngestionStore.prepare() {
        register(catalog)
        (1..9).forEach { record(retrieval("r$it", "2026-03-0${it}T12:00:00Z"), "key$it") }
        record(retrieval("press", "2026-03-20T12:00:00Z").copy(datasetId = "other", distributionId = "other-api"), "press")
    }

    protected fun retrieval(id: String, at: String) =
        Retrieval(id, "d", "api", Instant.parse(at), "https://example.org/$id", "hash-$id", "text/csv", 12, true, 404, mapOf("etag" to "x$id", "date" to "today"))

    protected fun revision(day: Int, value: String?, retrieval: String = "r1", vararg more: Evidence) = RecordedRevision(
        "s", ReferencePeriod.day(january(day)), value?.let(::BigDecimal), if (value == null) ValueKind.MISSING else ValueKind.OBSERVED,
        listOf(Evidence(retrieval, EvidenceClaim.OBSERVATION_VALUE, "/$day")) + more,
    )

    protected fun batch(id: String, vararg revisions: RecordedRevision) = PublicationBatch(
        id, "d", Interpreter("svc", "1"), revisions = revisions.mapIndexed { i, it -> NewRevision("$id-$i", it) },
    )

    protected fun january(day: Int): LocalDate = LocalDate.of(2026, 1, day)

    protected suspend fun IngestionStore.publish(batch: PublicationBatch, now: Instant = NOW) =
        assertIs<CommitResult.Committed>(commit(batch, head(batch.datasetId), now)).commit

    protected suspend fun IngestionStore.values(asOf: LocalDate? = null, recordedBy: Instant? = null, limit: Int = 100) =
        observations(ObservationQuery("s", asOf = asOf, recordedBy = recordedBy, limit = limit)).observations
            .map { it.current?.recorded?.value?.toPlainString() }

    @Test
    fun `returns the catalog as registered`() = runBlocking {
        assertEquals(catalog.sources, store.sources())
        assertEquals(catalog.datasets, store.datasets())
        assertEquals(listOf("d"), store.datasets("src").map { it.id })
        assertEquals(catalog.indicators, store.indicators(limit = 10))
        assertEquals(1, store.indicators("PRICES", 10).size)
        assertEquals(0, store.indicators("%", 10).size, "wildcards are ordinary text")
        assertEquals(catalog.series, store.series(limit = 10))
        assertEquals(1, store.series(limit = 1).size)
        assertEquals(listOf("s"), store.series(SeriesFilter(dimensions = listOf(DimensionFilter("geography", "BR"))), 10).map { it.id })
        assertEquals(0, store.series(SeriesFilter(frequency = Frequency.HOURLY), 10).size)
        assertEquals(catalog.distributions.toSet(), store.distributionsById(setOf("api", "other-api", "nope")).values.toSet())
        assertEquals(catalog.methodologies.single(), store.methodologiesById(setOf("m"))["m"])
        assertEquals(retrieval("r1", "2026-03-01T12:00:00Z"), store.retrievalsById(setOf("r1"))["r1"])
    }

    @Test
    fun `descriptions can change but identities cannot`() = runBlocking<Unit> {
        store.register(catalog)
        val series = catalog.series.single { it.id == "s" }
        store.register(CatalogEntries(series = listOf(series.copy(title = "Renamed"))))
        assertEquals("Renamed", store.seriesById(setOf("s")).getValue("s").title)

        val dataset = catalog.datasets.first()
        listOf(
            CatalogEntries(series = listOf(series.copy(unit = MeasurementUnit("index", "Index", "")))),
            CatalogEntries(series = listOf(series.copy(id = "new", indicatorId = "nope"))),
            CatalogEntries(datasets = listOf(dataset.copy(publisherId = "src2"))),
            CatalogEntries(sources = listOf(Source("src3", "S3", "Third")), datasets = listOf(dataset.copy(id = "x", publisherId = "nope"))),
        ).forEach { assertFailsWith<IllegalArgumentException> { store.register(it) } }
        assertNull(store.sourcesById(setOf("src3"))["src3"], "a rejected registration adds nothing")
    }

    @Test
    fun `publishes a whole batch and reads it back`() = runBlocking {
        val commit = store.publish(
            batch("b1", revision(1, "1.50"), revision(2, null).copy(missingReason = MissingReason.SUPPRESSED))
                .copy(executionId = "e1"),
        )
        assertEquals(1, commit.sequence)
        val page = store.observations(ObservationQuery("s", limit = 10))
        assertEquals(listOf("1.50", null), page.observations.map { it.current!!.recorded.value?.toPlainString() }, "scale is kept")
        assertEquals(MissingReason.SUPPRESSED, page.observations[1].current!!.recorded.missingReason)
        assertEquals(commit, page.observations[0].current!!.recordedIn)
        assertEquals("b1-0", page.observations[0].current!!.id)
        assertEquals(commit.recordedAt, page.recordedBy)
        assertEquals(revision(1, "1.50"), store.logs("s").values.first().revisions.single().revision)
    }

    private val scope = Dimension(Dimension.CONSOLIDATION, "scopes", "1", "Groups")
    private fun bank(code: String, consolidation: Dimension? = scope) = catalog.series.single { it.id == "s" }.copy(
        id = "bank-$code-${consolidation?.code}", externalCode = "bank-$code-${consolidation?.code}",
        dimensions = listOfNotNull(Dimension(Dimension.INSTITUTION, "bcb-prudential-conglomerate", code, code), consolidation),
    )
    private val sum = catalog.series.single { it.id == "s" }.copy(id = "sum", externalCode = "sum", origin = SeriesOrigin.DERIVED)
    private val groups = listOf("C0000001", "C0000002").map { Institution(InstitutionScheme.BCB_PRUDENTIAL_CONGLOMERATE, it) }

    private fun derived(value: String?, inputs: List<DerivationInput>, missing: List<String> = emptyList(), day: Int = 1) = RecordedRevision(
        "sum", ReferencePeriod.day(january(day)), value?.let(::BigDecimal), if (value == null) ValueKind.MISSING else ValueKind.OBSERVED,
        listOf(Evidence("r3", EvidenceClaim.DERIVED_VALUE, "/0"), Evidence("r3", EvidenceClaim.METHODOLOGY, refersTo = "m")),
        missingReason = if (value == null) MissingReason.INCOMPLETE_INPUTS else null,
        derivation = Derivation(inputs, inputs.size + missing.size, missing),
    )

    @Test
    fun `keeps what a derived value was calculated from`() = runBlocking {
        val a = bank("C0000001")
        val b = bank("C0000002")
        store.register(CatalogEntries(series = listOf(a, b, sum)))
        assertEquals(SeriesOrigin.DERIVED, store.seriesById(setOf("sum")).getValue("sum").origin)
        assertFailsWith<IllegalArgumentException>("origin is part of what a series is") { store.register(CatalogEntries(series = listOf(sum.copy(origin = SeriesOrigin.STATED)))) }
        store.publish(batch("in", revision(1, "1").copy(seriesId = a.id), revision(1, "2").copy(seriesId = b.id)).copy(institutions = groups))
        val inputs = listOf(DerivationInput("in-0", a.id), DerivationInput("in-1", b.id))
        store.publish(batch("out", derived("3", inputs)))
        val gap = derived(null, inputs.take(1), listOf(groups[1].id))
        store.publish(batch("again", gap.copy(evidence = gap.evidence.map { it.copy(retrievalId = "r4") })))
        val versions = store.observation("sum", january(1))!!.revisions
        assertEquals(listOf(derived("3", inputs).derivation, gap.derivation), versions.map { it.recorded.derivation })
        assertEquals(MissingReason.INCOMPLETE_INPUTS, versions.last().recorded.missingReason)
        assertNull(store.observation(a.id, january(1))!!.current!!.recorded.derivation)
    }

    @Test
    fun `refuses calculations that do not hold together`() = runBlocking<Unit> {
        val a = bank("C0000001")
        val other = bank("C0000001", scope.copy(code = "2"))
        val twice = a.copy(id = "twice", externalCode = "twice")
        val loose = bank("C0000002", null)
        store.register(CatalogEntries(series = listOf(a, other, twice, loose, sum)))
        store.publish(
            batch(
                "in", revision(1, "1").copy(seriesId = a.id), revision(1, "2").copy(seriesId = other.id), revision(1, "3").copy(seriesId = twice.id),
                revision(1, "4").copy(seriesId = loose.id), revision(2, "5").copy(seriesId = a.id), revision(3, null).copy(seriesId = a.id),
            ),
        )
        val first = DerivationInput("in-0", a.id)
        mapOf(
            "two consolidation scopes" to derived("3", listOf(first, DerivationInput("in-1", other.id))),
            "one institution twice" to derived("4", listOf(first, DerivationInput("in-2", twice.id))),
            "no consolidation scope" to derived("4", listOf(DerivationInput("in-3", loose.id))),
            "another period" to derived("5", listOf(DerivationInput("in-4", a.id))),
            "an input without a value" to derived("5", listOf(DerivationInput("in-5", a.id)), day = 3),
            "an unknown input" to derived("5", listOf(DerivationInput("nope", a.id))),
            "an input of another series" to derived("5", listOf(DerivationInput("in-0", other.id))),
            "an unknown institution" to derived(null, listOf(first), listOf("nope")),
            "a derived value in a stated series" to derived("1", listOf(first)).copy(seriesId = "s"),
            "a stated value in a derived series" to revision(1, "1").copy(seriesId = "sum"),
        ).forEach { (what, bad) -> assertFailsWith<IllegalArgumentException>(what) { store.publish(batch("bad", bad)) } }
        assertNull(store.observation("sum", january(1)))
    }

    @Test
    fun `keeps what registers said about institutions, by period`() = runBlocking {
        val company = Institution(InstitutionScheme.CNPJ_ROOT, "00000001")
        val bank = Institution(InstitutionScheme.BCB_INSTITUTION, "00000001", company.id)
        val group = groups[0]
        fun quarter(month: Int) = LocalDate.of(2025, month, 1).let { ReferencePeriod(it, it.plusMonths(3).minusDays(1)) }
        fun said(month: Int, name: String?, vararg of: Institution, about: Institution = bank, segment: String? = "S3") = InstitutionStatement(
            about.id, "reg", quarter(month), name, ArtifactPointer("r1", "/0"), of.map { it.id }, segment?.let { mapOf(InstitutionStatement.SEGMENT to it) }.orEmpty(),
        )
        val first = batch("b1").copy(institutions = listOf(company, bank, group), statements = listOf(said(1, "Banco São João"), said(1, "Grupo", about = group)))
        store.publish(first)
        store.publish(batch("b2").copy(statements = listOf(said(4, "Banco Novo", group, segment = "S2"))))
        store.publish(batch("b3").copy(statements = listOf(said(1, "Banco São João S.A."), said(1, null, about = group, segment = null))))

        assertEquals(listOf(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 4, 1)), store.registerPeriods("reg"))
        assertEquals(listOf(said(1, "Banco São João S.A.")), store.register("reg", LocalDate.of(2025, 1, 1)).map { it.item }, "corrected, and without the one no longer listed")
        assertEquals(listOf(said(4, "Banco Novo", group, segment = "S2")), store.register("reg", LocalDate.of(2025, 4, 1)).map { it.item })
        assertEquals(listOf("Banco Novo", "Banco São João S.A.", "Banco São João"), store.statementsAbout(bank.id, 10).map { it.item.name })
        assertEquals(listOf("b2"), store.statementsAbout(bank.id, 1).map { it.commit.id })
        assertEquals(NamedInstitution(bank, "Banco Novo"), store.institutionsById(setOf(bank.id, "nope")).values.single())
        assertEquals(NamedInstitution(company, null), store.institutionsById(setOf(company.id)).values.single())
        assertEquals(listOf(bank.id), store.institutions("sao JOAO", limit = 10).items.map { it.institution.id }, "by an earlier name")
        assertEquals(Page(3, listOf(NamedInstitution(group, "Grupo"))), store.institutions(limit = 1, offset = 1))
        assertEquals(listOf(company.id), store.institutions(filter = InstitutionFilter(InstitutionKind.LEGAL_ENTITY), limit = 10).items.map { it.institution.id })
        suspend fun members(month: Int) = store.institutions(filter = InstitutionFilter(memberOf = group.id, periodStart = LocalDate.of(2025, month, 1)), limit = 10).items.map { it.institution.id }
        assertEquals(emptyList<String>() to listOf(bank.id), members(1) to members(4), "membership is of a period")

        val stranger = Institution(InstitutionScheme.BCB_PRUDENTIAL_CONGLOMERATE, "C0000009")
        listOf(
            batch("x").copy(statements = listOf(said(1, "x", stranger))),
            batch("x").copy(statements = listOf(said(1, "x", about = stranger))),
            batch("x").copy(statements = listOf(said(1, "x", company))),
            batch("x").copy(statements = listOf(said(1, "x"), said(1, "y"))),
            batch("x").copy(institutions = listOf(Institution(InstitutionScheme.BCB_INSTITUTION, "00000009", "cnpj-root-00000009"))),
            batch("x").copy(institutions = listOf(Institution(InstitutionScheme.BCB_INSTITUTION, "00000001", "cnpj-root-00000002"))),
        ).forEach { assertFailsWith<IllegalArgumentException> { store.publish(it) } }
    }

    @Test
    fun `keeps the day a series is measured through`() = runBlocking {
        val series = catalog.series.single { it.id == "s" }.copy(id = "early", externalCode = "early", measuredThrough = MeasuredThrough(15))
        store.register(CatalogEntries(series = listOf(series)))
        assertEquals(series, store.seriesById(setOf("early")).getValue("early"))
    }

    @Test
    fun `sub-daily periods on one day stay apart`() = runBlocking {
        fun hour(h: Int) = Instant.parse("2026-01-01T%02d:00:00Z".format(h))
        fun at(h: Int, value: String) =
            revision(1, value).copy(period = ReferencePeriod(january(1), january(1), hour(h), hour(h + 1)))
        store.publish(batch("b1", at(11, "11"), at(10, "10")))
        assertEquals(listOf("10", "11"), store.values())
        assertEquals("11", store.observation("s", january(1), hour(11))!!.current!!.recorded.value!!.toPlainString())
        assertNull(store.observation("s", january(1)))
    }

    @Test
    fun `limits keep the earliest known periods`() = runBlocking {
        val proof = Evidence("r1", EvidenceClaim.VERSION_AVAILABILITY, date = january(20))
        store.publish(batch("b1", revision(1, "1"), revision(2, "2", "r1", proof), revision(3, "3"), revision(4, "4", "r1", proof)))
        assertEquals(listOf("1", "2"), store.values(limit = 2))
        assertEquals(listOf("2"), store.values(asOf = january(20), limit = 1))
        assertEquals(listOf("2", "4"), store.values(asOf = january(20), limit = 2), "unknown periods do not use up the limit")
        val page = store.observations(ObservationQuery("s", january(2), january(3), limit = 2))
        assertEquals(listOf(january(2), january(3)) to false, page.observations.map { it.period.start } to page.truncated)
        assertTrue(store.observations(ObservationQuery("s", january(1), january(3), limit = 2)).truncated)
    }

    @Test
    fun `a limit can keep the latest known periods`() = runBlocking {
        val proof = Evidence("r1", EvidenceClaim.VERSION_AVAILABILITY, date = january(20))
        store.publish(batch("b1", revision(1, "1", "r1", proof), revision(2, "2"), revision(3, "3", "r1", proof), revision(4, "4"), revision(5, "5")))
        suspend fun last(limit: Int, asOf: LocalDate? = null, to: LocalDate? = null) =
            store.observations(ObservationQuery("s", to = to, asOf = asOf, limit = limit, latest = true))
                .let { page -> page.observations.map { it.period.start.dayOfMonth } to page.truncated }
        assertEquals(listOf(4, 5) to true, last(2))
        assertEquals(listOf(1, 2, 3, 4, 5) to false, last(5))
        assertEquals(listOf(2, 3) to true, last(2, to = january(3)))
        assertEquals(listOf(1, 3) to false, last(2, asOf = january(20)), "unknown periods do not use up the limit")
        assertEquals(listOf(3) to true, last(1, asOf = january(20)))
    }

    @Test
    fun `the latest value skips missing, unknown and retracted ones`() = runBlocking {
        val proof = Evidence("r1", EvidenceClaim.VERSION_AVAILABILITY, date = january(20))
        val first = store.publish(batch("b1", revision(1, "1", "r1", proof), revision(2, "2"), revision(3, null)))
        store.publish(batch("b2", revision(4, "4")))
        store.publish(batch("b3").copy(retractions = listOf(Retraction("b2-0", "misread"))))
        suspend fun latest(asOf: LocalDate? = null, recordedBy: Instant? = null) =
            store.latest(setOf("s", "t", "nope"), asOf, recordedBy).mapValues { it.value.period.start }
        assertEquals(mapOf("s" to january(2)), latest())
        assertEquals(mapOf("s" to january(1)), latest(asOf = january(20)))
        assertEquals(emptyMap(), latest(asOf = january(19)))
        assertEquals(mapOf("s" to january(2)), latest(recordedBy = first.recordedAt))
        assertEquals(emptyMap(), latest(recordedBy = first.recordedAt.minusSeconds(1)))
    }

    @Test
    fun `coverage sums up what is known now`() = runBlocking {
        assertEquals(mapOf("s" to SeriesCoverage()), store.coverage(setOf("s", "nope")))
        val check = Check("s", "api", january(1), january(9), Instant.parse("2026-03-06T12:00:00Z"), listOf("r6"))
        store.publish(batch("b1", revision(1, null), revision(2, "2"), revision(3, "3"), revision(4, "4"), revision(5, "5")))
        val second = store.publish(batch("b2", revision(1, "1", "r5"), revision(4, null, "r5")).copy(retractions = listOf(Retraction("b1-4", "misread"))))
        store.publish(batch("b3").copy(checks = listOf(check)))
        val coverage = store.coverage(setOf("s")).getValue("s")
        assertEquals(
            SeriesCoverage(january(1), ReferencePeriod.day(january(4)), january(3), 4, 1, second.recordedAt, check.checkedAt), coverage,
        )
        assertEquals(coverageOf(store.observations(ObservationQuery("s", limit = 100)).observations, store.checks("s")), coverage)
    }

    @Test
    fun `coverage of versions served at the same moment follows the shared rules`() = runBlocking {
        // One artifact read twice does not say which reading is current.
        store.publish(batch("b1", revision(1, "1"), revision(2, "2")))
        store.publish(batch("b2", revision(2, null)))
        val coverage = store.coverage(setOf("s")).getValue("s")
        assertEquals(CurrentBasis.AMBIGUOUS, store.observation("s", january(2))!!.currentBasis)
        assertEquals(january(2) to 0, coverage.lastValuePeriodStart to coverage.missingCount, "it may have a value")
        assertEquals(january(2), store.latest(setOf("s")).getValue("s").period.start)
    }

    /** Sub-daily periods of one day: [hour] is when they start. */
    private fun hourly(day: Int, hour: Int, value: String?, retrieval: String = "r1") = revision(day, value, retrieval).let {
        val start = Instant.parse("2026-01-%02dT%02d:00:00Z".format(day, hour))
        it.copy(period = ReferencePeriod(january(day), january(day), start, start.plusSeconds(3600)))
    }

    @Test
    fun `coverage leaves retracted versions and periods out`() = runBlocking {
        store.publish(batch("b1", hourly(1, 10, "1"), hourly(1, 11, "2"), hourly(1, 12, "3"), hourly(1, 13, "4")))
        // 10h: a value, then missing. 11h: only the missing version is left. 12h and 13h: 13h is gone altogether.
        store.publish(batch("b2", hourly(1, 10, null, "r5"), hourly(1, 11, null, "r5")))
        store.publish(batch("b3").copy(retractions = listOf(Retraction("b1-1", "misread"), Retraction("b1-3", "misread"))))
        val coverage = store.coverage(setOf("s")).getValue("s")
        assertEquals(coverageOf(store.observations(ObservationQuery("s", limit = 100)).observations, emptyList()), coverage)
        assertEquals(3 to 2, coverage.periodCount to coverage.missingCount)
        assertEquals(hourly(1, 12, "3").period, coverage.lastPeriod)
    }

    @Test
    fun `a limit that cuts a day short loses nothing if the day is asked for again`() = runBlocking {
        store.publish(batch("b1", *(1..3).flatMap { day -> listOf(10, 11, 12).map { hourly(day, it, "$day$it") } }.toTypedArray()))
        val all = store.values()
        suspend fun page(from: LocalDate?) = store.observations(ObservationQuery("s", from = from, limit = 4))
        val first = page(null)
        assertEquals(listOf("110", "111", "112", "210") to true, first.observations.map { it.current!!.recorded.value!!.toPlainString() } to first.truncated)
        val found = mutableListOf(*first.observations.toTypedArray())
        var truncated = first.truncated
        while (truncated) {
            val next = page(found.last().period.start)
            found += next.observations.filter { it.period > found.last().period }
            truncated = next.truncated
        }
        assertEquals(all, found.map { it.current!!.recorded.value!!.toPlainString() })
    }

    @Test
    fun `few known periods among many are all found, from either end`() = runBlocking {
        val proof = Evidence("r1", EvidenceClaim.VERSION_AVAILABILITY, date = january(31))
        val known = setOf(3, 17, 29)
        store.publish(batch("b1", *(1..30).map { if (it in known) revision(it, "$it", "r1", proof) else revision(it, "$it") }.toTypedArray()))
        store.publish(batch("b2").copy(retractions = (4..16).map { Retraction("b1-${it - 1}", "misread") }))
        suspend fun days(limit: Int, latest: Boolean, asOf: LocalDate? = null) =
            store.observations(ObservationQuery("s", asOf = asOf, limit = limit, latest = latest)).let { page -> page.observations.map { it.period.start.dayOfMonth } to page.truncated }
        assertEquals(listOf(3, 17) to true, days(2, false, january(31)))
        assertEquals(listOf(17, 29) to true, days(2, true, january(31)))
        assertEquals(listOf(3, 17, 29) to false, days(3, true, january(31)))
        assertEquals(emptyList<Int>() to false, days(1, false, january(30)))
        assertEquals(listOf(1, 2, 3, 17) to true, days(4, false), "retracted ones do not use up the limit")
        assertEquals((17..30).toList() to true, days(14, true))
    }

    @Test
    fun `rejects times and text that not every store can hold`() = runBlocking<Unit> {
        val late = LocalDate.MAX
        val lateInstant = Instant.parse("+300000-12-31T00:00:00Z")
        assertFailsWith<IllegalArgumentException> { ObservationQuery("s", from = late, limit = 1) }
        assertFailsWith<IllegalArgumentException> { ObservationQuery("s", limit = 1, recordedBy = lateInstant) }
        assertFailsWith<IllegalArgumentException> { store.latest(setOf("s"), asOf = late) }
        assertFailsWith<IllegalArgumentException> { store.latest(setOf("s"), recordedBy = Instant.MIN) }
        assertFailsWith<IllegalArgumentException> { store.observation("s", late) }
        assertFailsWith<IllegalArgumentException> { store.observation("s", january(1), startAt = lateInstant) }
        assertFailsWith<IllegalArgumentException> { store.findingsAbout("s", late, 1) }
        assertFailsWith<IllegalArgumentException> { store.quarantinedOf("s", late, 1) }
        assertFailsWith<IllegalArgumentException> { store.searchSeries("a\u0000b", limit = 1) }
        assertFailsWith<IllegalArgumentException> { store.indicators("a\u0000b", 1) }
        assertFailsWith<IllegalArgumentException> { store.dimensionValues("a\u0000b", limit = 1) }
        assertFailsWith<IllegalArgumentException> { DimensionFilter("geography", "\u0000") }
        assertFailsWith<IllegalArgumentException> { SeriesFilter(dimensions = List(11) { DimensionFilter("geography", "$it") }) }
        assertEquals(emptyMap(), store.latest(setOf("s"), asOf = LocalDate.of(9999, 12, 31), recordedBy = Instant.parse("9999-12-31T23:59:59Z")))
    }

    @Test
    fun `searches, ranks and pages series`() = runBlocking {
        suspend fun find(text: String, filter: SeriesFilter = SeriesFilter(), limit: Int = 10, offset: Int = 0) = store.searchSeries(text, filter, limit, offset)
        val saoPaulo = Dimension.geography(GeographyScheme.STATE, "35", "São Paulo")
        fun series(id: String, title: String, vararg dimensions: Dimension) = catalog.series.first()
            .copy(id = id, externalCode = "X_$id", title = title, dimensions = dimensions.toList())
        store.register(CatalogEntries(series = listOf(series("u", "Crédito, São Paulo", saoPaulo), series("v", "Taxa de crédito"), series("w", "Crédito 100%"))))

        assertEquals(Page(3, listOf("w", "v", "u")), find("CREDITO"))
        assertEquals(Page(3, listOf("v")), find("credito", limit = 1, offset = 1))
        assertEquals(Page(3, emptyList()), find("credito", offset = 3), "the total does not depend on the page")
        assertEquals(listOf("u"), find("prices sao paulo credito").items, "each word in another place")
        assertEquals(listOf("w"), find("100%").items, "wildcards are ordinary text")
        assertEquals(listOf("w"), find("x_w").items)
        assertEquals(0, find("credito nothing").total)
        assertEquals(Page(6, listOf("o", "s")), find(" ", limit = 2), "no words list by ID")
        assertEquals(listOf("s"), find("series", SeriesFilter(dimensions = listOf(DimensionFilter("geography", "BR")))).items)

        assertEquals(Page(1, listOf("i")), store.searchIndicators("second PRICES", 10))
        assertEquals(Page(1, listOf("i")), store.searchIndicators(null, 10))
        assertEquals(0, store.searchIndicators("%", 10).total)
        assertEquals(listOf("s"), store.series(limit = 1, offset = 1).map { it.id })
        assertEquals(emptyList(), store.indicators(limit = 1, offset = 1))

        assertEquals(
            listOf(DimensionFacet("geography", "ibge-uf", 1, 1), DimensionFacet("geography", "iso-3166-1-alpha-2", 1, 1)), store.dimensions(),
        )
        val brazil = DimensionValue("geography", "iso-3166-1-alpha-2", "BR", "Brasil", 1)
        val state = DimensionValue("geography", "ibge-uf", "35", "São Paulo", 1)
        assertEquals(Page(2, listOf(state, brazil)), store.dimensionValues("geography", limit = 10))
        assertEquals(Page(2, listOf(brazil)), store.dimensionValues("geography", limit = 10, offset = 1))
        assertEquals(Page(1, listOf(state)), store.dimensionValues("geography", search = "sao", limit = 10))
        assertEquals(Page(1, listOf(brazil)), store.dimensionValues("geography", "iso-3166-1-alpha-2", limit = 10))
        assertEquals(Page(0, emptyList()), store.dimensionValues("geography", filter = SeriesFilter(datasetId = "nope"), limit = 10))
    }

    @Test
    fun `searches find synonyms in titles and names`() = runBlocking {
        fun series(id: String, title: String, vararg dimensions: Dimension) =
            catalog.series.first().copy(id = id, externalCode = id, title = title, dimensions = dimensions.toList())
        suspend fun find(text: String) = store.searchSeries(text, limit = 10)
        val saoPaulo = Dimension.geography(GeographyScheme.STATE, "35", "São Paulo")
        val more = listOf(
            series("p1", "Unemployment"), series("p2", "Unemployment, São Paulo", saoPaulo), series("p3", "Seguro desemprego", Dimension("kind", "k", "1", "One")),
            series("p4", "Something", Dimension("kind", "k", "2", "Unemployment")),
        )
        store.register(CatalogEntries(series = more))
        assertEquals(Page(3, listOf("p3", "p1", "p2")), find("desemprego"), "synonyms count in titles only, after the word itself")
        assertEquals(listOf("p2"), find("desemprego sao paulo").items)
        assertEquals(listOf("p1", "p2", "p3", "p4"), find("unemployment").items.sorted())
        store.register(CatalogEntries(indicators = listOf(Indicator("j", "J", "IPCA", "src"), Indicator("k", "K", "Inflação", "src"))))
        assertEquals(Page(2, listOf("k", "j")), store.searchIndicators("inflacao", 10))
        assertEquals(Page(1, listOf("j")), store.searchIndicators("ipca", 10))
    }

    @Test
    fun `an everyday word finds its best known series first`() = runBlocking {
        fun series(id: String, title: String) = catalog.series.first().copy(id = id, externalCode = "x$id", title = title)
        store.register(CatalogEntries(series = listOf(series("bcb-sgs-11", "Effective Selic"), series("bcb-sgs-432", "Selic target"), series("p1", "Juros"))))
        suspend fun find(text: String, filter: SeriesFilter = SeriesFilter()) = store.searchSeries(text, filter, limit = 10)
        assertEquals(Page(3, listOf("bcb-sgs-432", "bcb-sgs-11", "p1")), find("Juros"))
        assertEquals(0, find("juros selic").total, "only for the word alone")
        assertEquals(0, find("juros", SeriesFilter(datasetId = "none")).total, "filters still count")
    }

    @Test
    fun `repeating a batch has no effect`() = runBlocking {
        val first = store.publish(batch("b1", revision(1, "1")))
        assertEquals(CommitResult.AlreadyCommitted(first), store.commit(batch("b1", revision(1, "1")), 0, NOW.plusSeconds(60)))
        assertEquals(1, store.logs("s").values.single().revisions.size)
        assertEquals(1, store.head("d"))
    }

    @Test
    fun `a stale writer adds nothing`() = runBlocking {
        store.publish(batch("b1", revision(1, "1")))
        assertEquals(CommitResult.Stale(1), store.commit(batch("b2", revision(2, "2")), 0, NOW))
        assertEquals(listOf("1"), store.values())
        assertEquals(0, store.head("other"), "other datasets are not affected")
    }

    @Test
    fun `a batch with one bad entry adds nothing`() = runBlocking {
        store.publish(batch("b1", revision(1, "1")))
        val good = revision(2, "2")
        val bad = mapOf(
            "unknown retrieval" to batch("x", good, revision(3, "3", "nope")),
            "value from another dataset" to batch("x", good, revision(3, "3", "press")),
            "unknown series" to batch("x", good, revision(3, "3").copy(seriesId = "nope")),
            "series of another dataset" to batch("x", good, revision(3, "3").copy(seriesId = "o")),
            "observed before the period ended" to batch("x", good, revision(3, "3").copy(period = ReferencePeriod.day(NOW_DAY.plusYears(1)))),
            "another period with the same start" to batch("x", good, revision(1, "3").copy(period = ReferencePeriod(january(1), january(5)))),
            "revision ID already used" to batch("x", good).copy(revisions = listOf(NewRevision("b1-0", good))),
            "unknown methodology" to batch("x", good, revision(3, "3", "r1", Evidence("r1", EvidenceClaim.METHODOLOGY, refersTo = "nope"))),
            "evidence for an unknown revision" to batch("x", good).copy(evidence = listOf(NewEvidence("nope", good.evidence[0]))),
            "retraction of an unknown revision" to batch("x", good).copy(retractions = listOf(Retraction("nope", "why"))),
            "superseding another period" to
                batch("x", good, revision(3, "3", "r1", Evidence("r1", EvidenceClaim.SUPERSEDES, refersTo = "b1-0"))),
            "a planned publication presented as a notice" to batch("x", good).copy(
                notices = listOf(PublicationNotice("s", january(9), ArtifactPointer("r1"), publishedOn = NOW_DAY)),
            ),
            "unknown group" to batch("x", good).copy(groupId = "nope"),
        )
        bad.forEach { (why, batch) -> assertFailsWith<IllegalArgumentException>(why) { store.commit(batch, 1, NOW) } }
        assertEquals(listOf("1"), store.values())
        assertEquals(1, store.head("d"))
        assertEquals(2, store.publish(batch("b2", good)).sequence)
    }

    @Test
    fun `commit times increase even if the clock goes back`() = runBlocking {
        val first = store.publish(batch("b1", revision(1, "1")), NOW)
        val second = store.publish(batch("b2", revision(2, "2")), NOW.minusSeconds(3600))
        assertTrue(second.recordedAt > first.recordedAt)
        assertEquals(listOf("1"), store.values(recordedBy = first.recordedAt))
        assertEquals(listOf("1", "2"), store.values(recordedBy = second.recordedAt))
    }

    @Test
    fun `commit times are no finer than the graph can show`() = runBlocking {
        val times = (1..3).map { store.publish(batch("b$it", revision(it, "$it")), NOW.plusNanos(1_987_654)).recordedAt }
        assertEquals(listOf(1L, 2L, 3L).map { NOW.plusMillis(it) }, times)
    }

    @Test
    fun `late evidence, contradiction and correction follow the shared rules`() = runBlocking {
        val first = store.publish(batch("b1", revision(1, "1", "r1")))
        val second = store.publish(batch("b2", revision(1, "2", "r5")))
        val proof = Evidence("press", EvidenceClaim.VERSION_AVAILABILITY, "page=2", LocalDate.parse("2026-02-20"))
        store.publish(batch("b3").copy(evidence = listOf(NewEvidence("b2-0", proof))))

        val contested = store.observation("s", january(1), asOf = LocalDate.parse("2026-03-02"))!!
        assertEquals(CurrentBasis.AMBIGUOUS, contested.currentBasis)
        assertEquals(setOf("b1-0", "b2-0"), contested.candidates.map { it.id }.toSet())
        val before = store.observation("s", january(1), asOf = LocalDate.parse("2026-03-02"), recordedBy = second.recordedAt)!!
        assertEquals("b1-0", before.current!!.id)
        assertEquals(proof, store.observation("s", january(1))!!.current!!.evidence.last().evidence)

        store.publish(
            batch("b4", revision(1, "20", "r5")).copy(retractions = listOf(Retraction("b2-0", "misread"))),
        )
        assertEquals(listOf("20"), store.values())
        assertEquals(listOf("2"), store.values(recordedBy = second.recordedAt))
        assertEquals(listOf("1"), store.values(recordedBy = first.recordedAt))
        assertFailsWith<IllegalArgumentException> { store.publish(batch("b5").copy(retractions = listOf(Retraction("b2-0", "again")))) }
        Unit
    }

    @Test
    fun `interpretations of a dataset are dated`() = runBlocking {
        val modified = Evidence("r1", EvidenceClaim.MODIFICATION_TIMING, date = january(5))
        val first = store.publish(batch("b1", revision(1, "1", "r1", modified)))
        store.publish(batch("b2").copy(modificationDateMeaning = ModificationDateMeaning.REVISION_AVAILABILITY))
        assertEquals(listOf("1"), store.values(asOf = january(6)))
        assertEquals(emptyList(), store.values(asOf = january(6), recordedBy = first.recordedAt))
    }

    @Test
    fun `keeps checks, notices, cursors, findings and quarantine with their commit`() = runBlocking {
        val check = Check("s", "api", january(1), january(9), Instant.parse("2026-03-02T12:00:00Z"), listOf("r2"), setOf(january(4)))
        val pointers = listOf(ArtifactPointer("r2", "/4"), ArtifactPointer("r2"))
        val finding = Finding("rule", QualityDimension.VALIDITY, Severity.ERROR, "d", "Bad", "s", january(4), pointers)
        val quarantined = QuarantinedRecord("d", "s", january(4), "value=abc", listOf("rule"), pointers)
        val notice = PublicationNotice("s", january(9), pointers[0], modifiedOn = january(10))
        val commit = store.publish(
            batch("b1", revision(1, "1")).copy(
                checks = listOf(check), notices = listOf(notice), findings = listOf(finding, finding.copy(seriesId = "unknown")),
                quarantine = listOf(quarantined), cursors = mapOf("api" to "page-2"),
            ),
        )
        assertEquals(listOf(check), store.checks("s"))
        assertEquals(listOf(notice), store.notices("s"))
        assertEquals("page-2", store.cursor("api"))
        assertNull(store.cursor("other-api"))
        assertEquals(Recorded(finding, commit), store.findings("d").first())
        assertEquals(2, store.findings("d").size)
        assertEquals(listOf(Recorded(quarantined, commit)), store.quarantine("d"))
        assertEquals(listOf(check), store.logs("s").values.single().checks.map { it.check })

        val later = store.publish(batch("b2").copy(findings = listOf(finding.copy(periodStart = january(5)))))
        assertEquals(listOf(Noted(finding.copy(periodStart = january(5)), later), Noted(finding, commit)), store.findingsAbout("s", limit = 10))
        assertEquals(listOf(Noted(finding, commit)), store.findingsAbout("s", january(4), 10))
        assertEquals(1, store.findingsAbout("s", limit = 1).size)
        assertEquals(listOf(Noted(quarantined, commit)), store.quarantinedOf("s", january(4), 10))
        assertEquals(emptyList(), store.quarantinedOf("s", january(5), 10))
        assertEquals(RecordingSpan(commit.recordedAt, later.recordedAt), store.recordingSpan())
    }

    @Test
    fun `tracks which artifacts still need interpreting`() = runBlocking {
        val since = Instant.parse("2026-03-02T00:00:00Z")
        assertEquals(setOf("key2", "key3"), store.unclaimed(setOf("key1", "key2", "key3"), since).keys)
        val group = RetrievalGroup("g1", "d", "api", "svc", listOf("s"), january(1), january(9), NOW, listOf("r3", "r2"))
        store.close(group)
        assertEquals(emptySet(), store.unclaimed(setOf("key2", "key3"), since).keys)
        assertEquals(listOf(group), store.uninterpretedGroups("d"))
        store.publish(batch("b1", revision(1, "1")).copy(groupId = "g1"))
        assertEquals(emptyList(), store.uninterpretedGroups("d"))
        assertEquals(listOf(group), store.groups("d"))
        assertEquals(emptyList(), store.groups("other"))
    }

    @Test
    fun `keeps how an artifact was acquired, and whether anything has read it`() = runBlocking {
        val kept = retrieval("file1", "2026-03-10T12:00:00Z").copy(requestUrl = "file:///inbox/report.xlsx", httpStatus = null, responseHeaders = emptyMap())
        val how = Acquisition(
            "file1", "agent:test", Instant.parse("2026-03-10T11:00:00Z"), "https://example.org/page", "https://example.org/report.xlsx",
            "report.xlsx", "linked as the March edition",
        )
        store.record(kept, "file-key", how)
        assertEquals(listOf(Acquired(kept, how, claimed = false)), store.acquired("d"))
        assertEquals(emptyList(), store.acquired("other"))
        assertEquals(kept, store.retrievalsById(setOf("file1"))["file1"])
        assertEquals(
            mapOf("file1" to ArtifactAcquisition(how.actor, how.acquiredAt, how.sourcePage, how.originUrl, how.fileName, how.note)),
            store.acquisitionsOf(setOf("file1", "r1")),
        )

        store.close(RetrievalGroup("g-file", "d", "api", "svc", listOf("s"), january(1), january(9), NOW, listOf("file1")))
        assertEquals(listOf(true), store.acquired("d").map { it.claimed })

        // Together or not at all, and never dated after this system held the bytes.
        val late = retrieval("file2", "2026-03-11T12:00:00Z")
        assertFailsWith<IllegalArgumentException> { store.record(late, "k", how.copy(retrievalId = "file2", acquiredAt = Instant.parse("2026-03-12T00:00:00Z"))) }
        assertFailsWith<IllegalArgumentException> { store.record(late, "k", how) }
        assertEquals(emptyMap(), store.retrievalsById(setOf("file2")))
    }

    @Test
    fun `only one writer at a time`() = runBlocking {
        store.exclusively {
            assertFailsWith<AnotherWriter> { store.exclusively { } }
            store.publish(batch("b1", revision(1, "1")))
        }
        assertFailsWith<IllegalStateException> { store.exclusively { error("a failed run") } }
        assertEquals("free again", store.exclusively { "free again" })
    }

    @Test
    fun `keeps attempts and executions`() = runBlocking {
        val attempt = Attempt(
            "d", "api", listOf("s", "t"), january(1), january(9), NOW, AttemptOutcome.FAILED, "1", "offline", NOW.plusSeconds(60),
        )
        store.record(attempt)
        store.record(attempt.copy(outcome = AttemptOutcome.SUCCEEDED, message = null, retryAt = null))
        assertEquals(listOf(AttemptOutcome.FAILED, AttemptOutcome.SUCCEEDED), store.attempts("d").map { it.outcome })
        assertEquals(attempt, store.attempts("d").first())

        val running = Execution("e1", "svc", "manual", NOW)
        store.open(running)
        assertEquals(listOf(running), store.executions())
        val finished = running.copy(
            finishedAt = NOW.plusSeconds(5), outcome = ExecutionOutcome.PARTIAL, requested = listOf("s"),
            counts = mapOf("new" to 2), missing = listOf("s 2026-01-04"), conditions = mapOf("s" to "UP_TO_DATE"),
        )
        store.finish(finished)
        assertEquals(listOf(finished), store.executions())
        assertFailsWith<IllegalArgumentException> { store.finish(finished) }
        Unit
    }

    protected companion object {
        val NOW: Instant = Instant.parse("2026-04-01T12:00:00Z")
        val NOW_DAY: LocalDate = LocalDate.parse("2026-04-01")
        private val percent = MeasurementUnit("percent", "Percent", "%")

        val catalog = CatalogEntries(
            sources = listOf(Source("src", "SRC", "Source", "https://example.org"), Source("src2", "SRC2", "Second")),
            datasets = listOf(Dataset("d", "D", "Dataset", "src", license = "CC-BY"), Dataset("other", "O", "Other", "src2")),
            distributions = listOf(Distribution("api", "d", "API"), Distribution("other-api", "other", "Other API")),
            indicators = listOf(Indicator("i", "I", "Consumer prices", "src2", "About prices", listOf("m"))),
            methodologies = listOf(Methodology("m", "Method", effectiveFrom = LocalDate.parse("2020-01-01"))),
            series = listOf("o" to "other", "s" to "d", "t" to "d").sortedBy { it.first }.map { (id, dataset) ->
                Series(
                    id, id, "Series $id", "i", dataset, Frequency.DAILY, Transformation.NONE, percent,
                    if (id == "s") listOf(Dimension.geography(GeographyScheme.COUNTRY, "BR", "Brasil")) else emptyList(),
                )
            },
        )
    }
}
