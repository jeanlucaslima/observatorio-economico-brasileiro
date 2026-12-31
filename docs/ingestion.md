# Ingestion architecture

**Status: approved on 2026-12-29. Steps 1 to 4 of section 14 are implemented, and parts of 5 and 6.**
Section 15 says how the engine differs from this proposal, and wins where they disagree. For the rest, the code,
[temporal and evidence semantics](temporal-and-evidence.md) and
[source services and policies](sources-and-policies.md) are authoritative. Other Kotlin blocks are sketches.

> The system reasons about what data it is missing, not which jobs it failed to execute.

Five ideas carry the design:

1. **Source services do no I/O.** They describe requests and interpret bytes. The engine does the rest.
2. **Synchronization state is derived.** We store facts (values, checks, attempts) and compute what is
   missing from them. No stored status can disagree with the data.
3. **One atomic commit is the publication boundary.** Values, findings and progress land together.
4. **History is an append-only log with two time axes:** when a version was public, and when we
   recorded it.
5. **Reprocessing corrects our reading. It never creates source revisions.**

## 1. Modules

```
future connectors ──▶ source-api ──▶ knowledge ◀── tenants/catalog ◀─GraphQL─ tenants/economy
                          ▲              ▲
                      ingestion ─────────┤
                          ▲              │
                      memory-store ──────┘        root wires everything
```

| Module | Owns | Never depends on |
|---|---|---|
| `knowledge` (extended) | Current model, plus distributions, commits, findings, coverage and freshness types | Anything |
| `source-api` (new) | `SourceService`, requests, candidates, policies, validation rule contract | `ingestion`, Viaduct, stores |
| `ingestion` (new) | Engine, reconciler, generic rules, storage interfaces for writing | Viaduct, any concrete source or store |
| `memory-store` (extended) | In-memory implementation of the write interfaces, for tests | Viaduct |

`source-api` is separate from `ingestion` so that Gradle prevents a connector from reaching storage or
retries. Synthetic sources live in test code. The future ingestion command gets no module yet.

| Term | In the model |
|---|---|
| Publisher | Existing `Source` |
| Dataset | Existing `Dataset`, no longer tied to one access method |
| Distribution | New: `Distribution(id, datasetId, title, url)` |
| Source service | Code serving one or more distributions. Not catalog data |

## 2. Source service contract

Implemented. See [source services and policies](sources-and-policies.md).

## 3. Normalized candidates

`ObservationCandidate` has the fields of `RecordedRevision`. It is a separate type for one reason: `RecordedRevision` cannot be constructed with contradictory facts, and quarantine has to
hold exactly those. A valid candidate becomes a `RecordedRevision`, and existing rules decide validity.

Its evidence says whether the value is served now (`OBSERVATION_VALUE`) or belongs to an old edition
(`PAST_EDITION_VALUE`). An old edition needs proof of when it was public. Without it, dating by retrieval
would make an old value current.

### Classification

Compare each candidate with the version in force **on the day the candidate is proven public**, or was
retrieved if there is no proof, not with the latest version. Content means value (compared numerically, so 1.0 equals 1.00), kind, stage
and methodology.

| Situation | Result |
|---|---|
| Same period twice in one group, same content | Duplicate. Evidence is merged |
| Same period twice in one group, different content | Invalid. Both quarantined |
| No version for the period | New observation |
| Same content as the version in force | Unchanged. The check records it, not a row per value |
| Same content as a version this distribution has not moved past | Added evidence for that version |
| Different content | Revision, including a return to an older value |
| Same artifact, different content, new parser version | Correction (section 7) |
| Same artifact, different content, same parser version | Invalid. The parser is not deterministic |
| Methodology newly known, all else equal | Added evidence, not a revision |

## 4. Artifacts and provenance

`Retrieval` stays the artifact's identity. Adding a parallel `RawArtifact` would duplicate it.

| Change to `Retrieval` | Why |
|---|---|
| Add `distributionId`, `contentType`, `byteCount` | Required metadata |
| Add `retained: Boolean` | False for the sample data, whose bytes were never kept |
| `requestUrl` becomes the sanitized request | Same guarantee for bodies and headers |
| Remove `parserVersion` | One artifact can be read by many parser versions |

- Bytes are stored by SHA-256, so the hash is the storage reference. Two identical responses are two
  retrievals sharing one blob.
- Order: write bytes, verify the hash, record the retrieval, then parse. A crash leaves at worst an
  unreferenced blob.
- Only allowlisted response headers are kept, such as `ETag` and `Last-Modified`.
- **Parser version moves to the commit.** Every revision and evidence item belongs to one
  `Commit(id, sequence, recordedAt, executionId, serviceId, parserVersion)`.

## 5. Evidence over time

Two questions, two parameters:

| Question | `asOf` | `recordedBy` |
|---|---|---|
| What was public on day D, given all we know now? | D | omitted |
| What did our system know at instant T? | omitted | T |
| Repeat an analysis run at T about day D | D | T |

`asOf` keeps its exact meaning. `recordedBy` is new. It first removes everything recorded after T,
then existing rules run unchanged on the rest. Recording time is the **commit**, not the retrieval:
an artifact fetched in January but parsed in February was not knowledge in January.

The log holds four kinds of entry, never updated or deleted:

| Entry | Effect |
|---|---|
| Revision, with a stable ID | A version of an observation |
| Added evidence | More proof for an existing revision |
| Retraction, with a reason | Our recording was wrong. Hidden from default reads, still visible to an earlier `recordedBy` |
| Dataset interpretation | What a dataset's modification date means |

The last one is easy to miss. Changing `modificationDateMeaning` today silently re-dates every past
revision of the dataset, so it has to be a dated entry too.

**Conflicting evidence is kept, never refused.** The original proposal had a guard that refused proof
contradicting our inferred order. It was rejected: such proof can reflect a delayed release, a stale
distribution or incomplete history. Four things stay distinct:

| Fact or interpretation | Comes from |
|---|---|
| This version was public on day D | `VERSION_AVAILABILITY` evidence |
| This distribution served this version at instant T | `OBSERVATION_VALUE` evidence, and later checks |
| The source says this version replaced that one | A new authoritative ordering claim |
| Which version was current | Derived on read, never stored |

Derivation, implemented in `Chronology.kt`:

- An authoritative ordering outranks every inferred one.
- Order is inferred when one distribution served A and later B, or when all dated evidence for A
  precedes all of it for B. Only evidence dated up to `asOf` counts for the second.
- Inferences that disagree, or are absent, make the answer **ambiguous**. All candidates are returned
  and no value is presented as current. Derived values must treat that as unavailable.
- A value stated by an old edition needs its own claim, so it does not count as served at retrieval.
- `knownFrom` becomes the earliest day shown by any basis, so new evidence never moves it later.

**Dates move onto evidence.** Today one `publishedOn` serves both a release date and proof of a
version, which cannot hold two proofs with different days. Proposed: `Evidence` gains `date`, and
`publishedOn` and `sourceModifiedOn` are derived from it. GraphQL fields keep their meaning.

**Consequences**

- `Revision.number` is a position in one answer. Late proof or an old edition can shift it. Cite the
  revision ID instead.
- A default `asOf` answer can improve over time. A reproducible one also passes `recordedBy`, so
  derived values such as the real rate must accept and return it.
- Commit times never go backwards, even if the laptop clock does. `sequence` is the real order.

## 6. Policies, coverage and freshness

Implemented. See [source services and policies](sources-and-policies.md).

When a value we hold is missing from an answer that covers its period, it stays and a finding is
recorded, unless the dataset's descriptor says that absence means withdrawal. This belongs to step 4.

## 7. Execution

### Stored facts

| Fact | Written |
|---|---|
| Retrieval and its bytes | Before parsing |
| `Attempt(need, at, outcome, retryAfter)` | After each fetch |
| `Check(series, window, retrievals, at)`: "we looked, and this is what the source had" | In the commit |
| Source cursor, for APIs that only offer one | In the commit |

Checks are the checkpoints. They also bound revision uncertainty: a version may have come and gone
unseen between two checks, and that window is reported, never called complete.

### Reconciliation

Startup, a manual command or a future scheduler all do the same thing:

```
reconcile(now):
  interpret captured artifacts that never reached a commit        (no network)
  needs = periods due and unchecked, gaps, overdue revision checks
  drop needs whose retry or recheck time has not come
  merge adjacent windows, then service.plan(need)
  per group: fetch → capture → interpret → validate → classify → commit
```

| Mode | Is just |
|---|---|
| Initial ingestion | Everything expected is missing |
| Incremental | The latest period is missing |
| Backfill | Coverage start was moved earlier |
| Revision sync | A revision check is overdue |
| Retry | The need still exists |
| Catch-up after weeks offline | The same function, with a later `now` |

A three-week absence therefore gives one plan for the missing window, not 21 replayed jobs.

**Reprocessing** is the one explicit command. It replays all retained artifacts of a series in
retrieval order through the new parser, compares the result with the recorded history, and commits
retractions and replacements together. Replacements cite the original artifact, so they keep its date.
Replaying only one artifact would not work, because later checks also confirmed the misread value.
Revisions without retained artifacts are left alone.

### Commit

```kotlin
interface KnowledgeWriter {
    /** All or nothing. Repeating a batch ID returns the first result. Fails if [basedOn] is stale. */
    suspend fun commit(batch: PublicationBatch, basedOn: Long): CommitResult
}
```

A batch holds revisions, added evidence, retractions, findings, quarantined records, checks and the
cursor. Its ID is derived from the retrieval IDs and parser version.

| Failure | What remains | Next run |
|---|---|---|
| Offline, timeout, 5xx, 429 | Attempt with `retryAfter` | Retries when due, honouring `Retry-After` |
| 401, 403, 404 | Attempt marked not recoverable | Reported, and retried only on request or after a code change |
| Truncated or malformed response | Artifact, finding, attempt with `retryAfter` | Fetches again when due |
| One request of a group fails | The other artifacts | Fetches the rest if the group is still fresh, otherwise all |
| Crash after capture | Artifacts | Interprets them without downloading |
| Crash during commit | Previous state | Commits the same batch again |
| Commit succeeded, acknowledgement lost | New state | Same batch ID, no effect |
| Two runs at once | The first commit | The second sees a stale `basedOn` and reconciles again |

Retries within a run are few and short. Longer waits are the stored `retryAfter`. Previously valid
data is never touched by a failure, because only a commit changes it.

## 8. Validation

```kotlin
interface ValidationRule<S : Subject> {
    val id: String
    fun check(subject: S): List<Finding>
}

data class Finding(val ruleId: String, val dimension: QualityDimension, val severity: Severity,
                   val datasetId: String, val seriesId: String?, val period: ReferencePeriod?,
                   val message: String, val evidence: List<ArtifactPointer>)
```

| Stage | Subject | Examples | An ERROR blocks |
|---|---|---|---|
| 1. Integrity | Artifact | Length, content type, hash | The group |
| 2. Structure | Interpretation | Unreadable record, unknown column | The record, or the group if the layout is wrong |
| 3. Observation | Candidate | Unknown series, wrong period length, `dateRevision` rejection | The observation |
| 4. Dataset | All candidates plus recorded history | Gaps, 12-month change against monthly changes | Whatever the finding names |
| 5. Classification | Candidates against history | Conflicting duplicates, ambiguous order | The observation |
| 6. Cross-source | Declared equivalent pairs | IBGE IPCA against BCB's copy | Never blocks |
| 7. Commit | | | |

- Generic rules come with the engine. Source, dataset and domain rules are registered beside their
  owner. The contract is the same.
- A rule that throws produces an ERROR for its subject. It does not count as passing.
- Statistical oddities are at most WARNING. So is an unusually large share of revised history, which
  usually means a parser or unit problem.
- Cross-source rules run only on pairs declared equivalent, with a tolerance and a reason. Related but
  different indicators cannot be compared by accident. Agreement is recorded as INFO, not as proof.
- Quarantine keeps the candidate, its findings and artifact pointers. A period in quarantine is not
  fetched on every run. It is retried with the revision policy or a new parser version.

## 9. Reporting

`ExecutionReport` holds the identity, trigger, times, requested coverage, counts for each result in
section 3, missing periods, findings, quarantine, outcome and resulting conditions. It is saved in
steps: opened at start, closed at the end. A report never closed shows an interrupted run. Reports are
for people. The reconciler never reads them.

Later, a `QualityReader` in `knowledge` lets Catalog expose freshness, completeness, checks and
findings on `Series`. There is no overall score.

## 10. Storage interfaces

| Interface | Module | Must guarantee |
|---|---|---|
| `ArtifactStore` | `ingestion` | Write once, verified by hash |
| `RetrievalLog`, `AttemptLog`, `ExecutionLog` | `ingestion` | Durable append, except closing an execution |
| `KnowledgeWriter` | `ingestion` | Atomic, idempotent, detects stale writers |
| `SyncStateReader` | `ingestion` | Checks, attempts, cursor, uncommitted artifacts |
| `CatalogReader`, `ObservationReader` | `knowledge` | As today, plus `recordedBy` |

Every implementation must pass one shared contract test suite. The in-memory store stays. PostgreSQL is
the first durable one, in its own module that only the composition root and tests depend on, with
versioned migrations. Raw bytes go to a content-addressed local directory. Integration tests must show
real transactions, restarts and interrupted ingestion.

## 11. Tests

Synthetic sources, a scripted fetcher, a controllable clock, and a store that can fail before or after
any write. The last one lets a single test interrupt a run at every write and require the same final
history as an uninterrupted run.

| Area | Scenarios |
|---|---|
| Normal | Initial, identical repeat, incremental, revision, revert to an old value |
| Time | Not due, delayed, non-applicable day, unknown calendar, weeks offline, clock moved back |
| Failure | Truncated, malformed, partial group, crash at each write, concurrent runs, failure after good data |
| Evidence | Several artifacts, late proof, conflicting proof, old edition, public against recorded history |
| Reprocessing | Same result, corrected result, missing artifacts |
| Security | A credential never appears in any stored record |

## 12. Trade-offs

| Choice | Alternative | Why |
|---|---|---|
| Services do no I/O | Services fetch for themselves | Capture and retries cannot be skipped. Multi-step protocols need `followUps` |
| Derived conditions | A stored status | No drift. Costs a computation per reconciliation |
| Revisions plus added evidence | Derive revisions from a log of every sighting | The alternative handles any order without a guard, but revision identity would shift and the model would be replaced |
| Keep conflicting evidence, report ambiguity | Refuse it, or pick an order | Neither loses evidence nor invents certainty |
| Checks per window | Evidence per unchanged value | Avoids a row per value per run. Detail can be rebuilt from artifacts |
| Day precision for `asOf` | Instants | Sources give days. Two versions in a day are ordered by retrieval |

## 13. Decisions

Approved changes to established contracts:

1. **`recordedBy`, stable revision IDs and the append-only log** (section 5).
2. **Dates on `Evidence`**, with `publishedOn` and `sourceModifiedOn` derived (section 5).
3. **`parserVersion` moves from `Retrieval` to the commit.** This changes a GraphQL field (section 4).
4. **`missingReason` on `MISSING` revisions** (section 6).

Can wait:

5. ~~Concrete persistence.~~ Approved: PostgreSQL, plus the local filesystem for raw artifacts.
6. How long to keep raw artifacts. Assumed forever.
7. How a person releases or rejects a quarantined record. For now it can only be inspected.
8. What proves `VERSION_AVAILABILITY` for each real source. Decided with each connector.

## 14. Order of work

1. Temporal log and evidence semantics. The experiment becomes real tests.
2. PostgreSQL persistence and storage contract tests.
3. Source service contracts and publication policies.
4. Artifact capture, ingestion, classification and atomic publication.
5. Reconciliation, offline recovery and retries.
6. Validation, quality findings and quarantine.
7. Reprocessing and interpretation corrections.

## 15. As implemented

`Ingestion.run` takes tasks, each a service and an explicit window. Under a single-writer lock it first
concludes groups that earlier runs captured, without the network, then plans, captures and concludes the rest.

| Subject | Rule |
|---|---|
| Comparison | With what the **same distribution last served**, not with the version in force. That is a fact, and never ambiguous |
| First time a distribution serves a known version | Added evidence. A check alone would confirm nothing |
| Same period twice in one answer | Same content is merged. Different content is quarantined, both |
| Conclusion | Every group ends in exactly one commit, even if it only says why nothing was published. No group blocks the next |
| Late group | Set aside whole with `ingestion.late` if a newer overlapping capture of its distribution is already concluded |
| Damaged answer | An ERROR and no stated coverage: nothing is published, even what looks readable |
| Unreadable record | If its period is known, that period is excepted from the check. Otherwise the group makes no check and concludes no absence |
| Value no longer served | Stays, with `ingestion.absent`. `AbsenceMeaning.WITHDRAWN` is not acted on yet |
| Trouble outside the data (disk, connection) | The run stops and the group waits. After failing in 3 runs it is set aside with `ingestion.gave-up` |
| HTTP status | Each request lists the statuses that are answers. BCB says "nothing in this window" with 404 |
| Retries | 3 per request, with backoff, for connection errors, 408, 425, 429 and 5xx. A longer `Retry-After` is stored and honoured by later runs |
| Bounds per run | 1 s between requests to a host, 500 requests, 2 hours, 32 MB and 60 s per answer unless its distribution has an allowance (see "Large files"). A host is left alone after 3 failed requests in a row |
| Clock | Nothing is captured if this clock is behind the last capture, or over an hour from the server's `Date`, from that date plus an age a cache states in `Age` or `X-Varnish-Age`, and from that date plus both (caches state the present in any of these ways). An age over 400 days vouches for nothing |
| Stale copy | An answer a cache made before an earlier capture of the same address, and whose bytes differ from it, is not kept: another machine of the cache is serving an older edition. The group fails and the next run asks again. Known limits: a page that differs on every rendering, or a good file served after a night's error page, is refused until the cache renews it |
| Interrupted capture | Artifacts up to an hour old join the next group instead of being fetched again |

A group set aside keeps its artifacts. Reading them again needs reprocessing (step 7).

### Raw capture (added 2026-12-30)

`capture DISTRIBUTION --actor WHO [--page URL] [--note TEXT] [--origin URL] [--acquired-at INSTANT] ADDRESS...` keeps
files as they are, read by nobody (`Capture.kt`). It is for files a publisher overwrites before a parser exists, and
for what a person or an agent downloaded.

| Subject | Rule |
|---|---|
| Address | An `https` download, through the same bounded fetcher as ingestion, or a file under `$OBSERVATORIO_HOME/inbox`, recorded as a `file:` request. Nothing outside the inbox can be read |
| What is stored | The bytes by SHA-256, a `Retrieval`, and an `Acquisition` (migration V003): actor, time acquired, source page, origin address, file name, note |
| Time | `retrievedAt` is when this system first held the bytes. `acquiredAt` is the actor's claim, and may not be later |
| Meaning | Nothing kept this way is an observation. It belongs to no retrieval group until a service interprets it, and `report` lists it as "kept as files, not interpreted" |
| Same bytes again | Recorded again, as another sighting of that edition |
| Checks | `verify` hashes these artifacts too. A capture takes the writer lock, so it never runs beside an ingestion, except to download a large file |
| Expected hash | `--sha256 HASH`, for one address: a file that hashes to anything else is not kept |

`inspect SHA256` describes a kept file for whoever will write its parser: the entries of an archive, the sheets, first row and
likely header of a workbook, the first line and number of lines of a text. It reads everything and records nothing.

### Large files (added 2026-12-31)

An answer is held in memory and may take 32 MiB. A distribution may have an **allowance** above that, listed in
`PortfolioPart.allowances` (`Archives.kt`), up to a ceiling of 512 MiB in code. Each one is the owner's decision. Two have one:

| Distribution | Each file | All files kept |
|---|---|---|
| `mte-novo-caged-tables` | 512 MiB | 1 GiB |
| `bcb-scr-data-files` | 512 MiB | 3 GiB |

| Subject | Rule |
|---|---|
| Path of the bytes | Into `$OBSERVATORIO_HOME/incoming/KEY.part` as they arrive, one batch of buffers at a time. Flushed, read back and hashed whole, moved into the store in one step, and only then recorded |
| Limits | The declared length is judged before the first byte, and every batch after that. A declared length must be the received one. One run takes at most 1 GiB of large files |
| Disk | 20 GB must stay free, counting what is still to come. Looked at before, and every 8 MiB. Nothing is deleted to make room |
| Time | 60 s without a byte, or under 128 KiB/s on average after the first minute, ends the try |
| Interruption | Every 8 MiB is flushed and noted in `KEY.meta`. The next try of the same address goes on from there with `Range` and `If-Range`, if the source gave a strong `ETag` or a `Last-Modified` at least a minute old. A part of another file, or of the wrong place, is discarded and the download starts over |
| Lock | The download runs beside an ingestion. The writer lock is taken to record the file. If it is busy then, the file stays, and capturing it again asks for one byte |
| Leftovers | `report` lists them. A capture removes a download nobody went on with for 7 days, and whatever a dead process had unpacked. A lock of the operating system tells what is still in use |
| Backup | `incoming` is beside `artifacts`, not in it, so no backup copies it. Both must be on one filesystem |
| Reading | `Artifact.bytes` refuses for a large file. `Artifact.content` gives streams, and `Artifact.scratch` a place for an archive inside an archive |

A crash after the move and before the row leaves a blob nothing refers to, as with small files, and the next capture downloads it again.

**Archives** (`Archive.kt`) are read from their own index. Entries, bytes of each and of all, and the ratio are counted while unpacking.
Size and checksum must match. Refused: encrypted entries, links, unsafe or repeated names, entries that overlap, packing other
than deflate, and an archive inside an archive unless the reader expects one level. `Xlsx.stream` gives a workbook's rows
one at a time and keeps only its shared texts. `boundedLines` does the same for a text file, with a limit on each line.

On 2026-12-31 `Xlsx.stream` gave the same 66 million cells as `Xlsx.read` for every workbook kept until then, 4,279 of them in 234 files.

A distribution without a service is an archive (`Archives.kt`). Not built yet: the command that hands kept artifacts
to a service once one can read them.

Certificate failures are now lasting failures (`isCertificateFailure`), not retried. Verification is never turned off.

Not implemented: past editions (counted in a finding, kept in the artifact), explicit replacements,
withdrawals, needs derived from `assess()`, validation rules beyond the above, credentials, cross-source checks.
