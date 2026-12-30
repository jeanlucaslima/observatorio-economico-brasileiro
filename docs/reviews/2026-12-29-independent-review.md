> Written by a Claude Fable agent on 2026-12-29, before step 4 was implemented, and kept word for word. It describes
> the code of that day: most of its critical issues are fixed since. For what was decided and what is still open, see
> [the outcome of the review](2026-12-29-review-outcome.md).

# Independent review: Observatório Econômico do Brasil

## Verdict

The foundations are careful and mostly correct, but the project is over-invested in temporal theory and under-invested in contact with real data. After 13 commits, all dated the same day, nothing can fetch a byte, nothing outside tests opens PostgreSQL, and Viaduct has only ever served a 700-row in-memory sample.

The step 4 plan continues that pattern: it hardens a classifier against synthetic sources before any real response has been through the pipeline. I would reorder so that a thin real slice runs first.

The points that matter most:

1. **Four of the nine step 4 issues (1, 2, 4, 5) share one root cause.** A `Check` is an implicit statement ("still served what it last served") whose meaning depends on the log state when it was written, and `except` is overloaded. Patch it for now, but treat `Check` as the weakest abstraction in the model.
2. **Real sources already contradict the generic contracts.** Five small GETs found:
   - BCB returns HTTP 404 for a legitimately empty window, which the failure table treats as "not recoverable".
   - BCB returns 406 for daily windows over 10 years.
   - BCB returns rows out of order for some series.
   - SIDRA uses one `yyyyMM`-shaped period code for months, moving quarters and calendar quarters.
   - `Retrieval` and `Artifact` carry no HTTP status.
3. **A poison group plus strict capture order blocks a distribution forever.** Issue 9 and the fix for issue 1 interact; the plan does not connect them.
4. **`assess()` will never ask for a business-daily series without a holiday list** (verified by experiment). The first run should be driven by explicit windows, with `assess()` used only in the report.
5. **One night cannot validate revision handling.** Nothing revises overnight. Plan it as the first night of a nightly habit that spans an IPCA release, a credit note and the Q4 GDP release.

**How I checked.** I cloned the repo to the scratchpad, ran `./gradlew fullTest` (133 tests pass on arm64, macOS 27.2, Temurin 21.0.13, Gradle 9.1.0), added three throwaway experiments, and made about 20 small GETs to BCB, IBGE and the Tesouro CKAN. The clone is removed, no test schemas are left, and the working tree is untouched.

**Not checked.**
- `~/.pgpass`, `pg_hba.conf` and the server's roles.
- Viaduct behind HTTP.
- Any Mac mini.
- Official SGS series titles: the API serves no metadata, so the codes below are from memory, with plausible values confirmed.
- Per-series revision habits, which are domain knowledge.
- Tesouro's new `apiapex` API.
- Whether `FileChannel.force` is a full flush on APFS.

---

## 1. Architectural assessment

**Viaduct as compositional runtime.** Used legitimately but thinly.
- VERIFIED: Economy reads Catalog through an in-process GraphQL query (`EconomyResolvers.kt`, `ObservationsQuery`) with no Gradle dependency between tenants, and passes `recordedBy` from the first read to the second for a consistent snapshot. That is the right pattern.
- VERIFIED: the root depends only on `memory-store` (`build.gradle.kts:11`), and `Main.kt:10` always uses the sample. The claim "a composable semantic layer for agents" has no evidence yet: there is one derived metric, no HTTP or MCP surface, no cost limits, and no cross-series batching.
- THEORETICAL: the pin to 3.0.0, the Kotlin 2.2/2.3 constraint and the KSP memory workaround are a real carrying cost for one developer.
- Keep Viaduct, since it is the thing under validation, but it needs real data behind it before any further modelling.

**Separation of concerns.** Good, and the most reusable part.
- Pure source services (`SourceService.kt`), one store contract run against both stores, and "sync state is derived" are sound.
- Gap: nothing defines where catalog entries for a real connector come from. `SeriesDescriptor` holds only a `seriesId`, while Economy hardcodes IDs such as `bcb-sgs-11` (`EconomyResolvers.kt:24-28`).

**Temporal semantics.** Coherent, but ahead of the data.
- `asOf` and `recordedBy`, stable revision IDs, earliest-proof availability and ambiguity instead of invented order are well reasoned and tested.
- INFERRED: of eight evidence claims, the candidate sources can feed about three (`OBSERVATION_VALUE`, `MODIFICATION_TIMING`, perhaps `PUBLICATION_TIMING`). `SUPERSEDES`, `VERSION_AVAILABILITY`, `PAST_EDITION_VALUE`, `METHODOLOGY` and `POLICY_DECISION` have no real producer.
- VERIFIED by design (`docs/decisions.md`, known limitations): everything backfilled gets `knownFrom` = the night it was fetched, so `asOf` for any earlier date returns nothing. The bitemporal machinery pays off only going forward.
- One real lead: of the 564 `modificacao` dates on SIDRA 1737, 342 are `10/07/2008` (a load date), while recent months carry what look like release dates (Nov 2026 → `11/12/2026`). `ModificationDateMeaning` is dataset-wide (`Log.kt:74`), so it cannot say "meaningful only after 2008". That is a model gap found in five minutes of real data.

**Quality and completeness.** `assess()` is thoughtful (expectation intervals, `DELAYED` requires a look), but it is untested against reality and has no feed for holidays or release calendars.

**Offline-first and idempotency.** The store side is solid.
- VERIFIED by existing tests: atomic commit under a `log_head` lock, idempotent batch IDs, stale-writer refusal, append-only triggers.
- The engine side does not exist.

**Sizing.** Storage and model are sized for a system; the working product is sized for a demo.
- VERIFIED: performance is not a concern at MVP scale. On PostgreSQL, a 10,000-revision commit took 0.7 s and a 10,000-row read 0.12 s, rising to 0.28 s with 1,500 checks. `assess()` over 13,000 daily periods with 1,500 checks took 0.24 s.
- Both grow linearly with check count, which is unbounded. That needs watching, not fixing.

**Extension to UrbanMesh.**
- What transfers: pure source services, content-addressed artifacts, the retrieval → group → commit log, evidence with locators, derived sync state, `recordedBy`.
- What does not: `Observation = (series, period, BigDecimal)` (`Observations.kt:127`), date-window `Check`s, calendars and publication policies, and one series per dimension combination. A municipal table is 5,570 series per variable.
- Geography is three code schemes with no geometry or entity (`Catalog.kt:66`). A facility registry, road network or zoning layer has no home here.
- The temporal log is proven for scalar time series only. That is fine, but do not call the semantic layer validated for UrbanMesh.

## 2. Preserve, change, simplify, remove

| | Items |
|---|---|
| **Preserve** | Pure `SourceService`; artifact store and capture-before-parse; atomic idempotent commit; `recordedBy`; shared store contract; strict availability; kind/stage/missing-reason; columnar observations |
| **Change** | Classify against what the distribution last served (a fact), not "the version in force" (an interpretation that can be ambiguous). Let services interpret non-200 answers. Record HTTP status and allowlisted headers on `Retrieval`, which `ingestion.md` section 4 promises but the model omits. Make the modification-date meaning scoped by period |
| **Simplify** | First-run needs come from explicit config, not `assess()`. Use one process-level lock instead of reclassification on `Stale`. Hardcode three checks instead of a validation framework |
| **Remove or freeze** | Past-edition classification, `SUPERSEDES`, the ambiguity special case, cursors, `DiscoversDatasets`: keep the types, build nothing more on them until a real source needs them. `Artifact.requestKey` |

## 3. Critical issues before real ingestion

| # | Issue | Status |
|---|---|---|
| C1 | **No executable path.** No fetcher, engine, connector, command, config, or PostgreSQL wiring to Viaduct | VERIFIED (`Main.kt`, `build.gradle.kts:11`) |
| C2 | **404 means "empty" at BCB.** `…sgs.11/dados?dataInicial=25/12/2026&dataFinal=25/12/2026` returns 404 `Value(s) not found`. The failure table (`ingestion.md` section 7) would mark it not recoverable. Services must declare which statuses are answers, and `Artifact` must expose the status | VERIFIED by GET |
| C3 | **Poison group.** `validate` throws on the first bad entry (`StoreRules.kt:38`), the group stays uninterpreted, and with in-order processing it blocks its distribution for good. Needs pre-validation into quarantine plus a "concluded with findings, nothing published" commit | VERIFIED (contract test "a batch with one bad entry adds nothing"); blocking is INFERRED |
| C4 | **Late artifact reverses history.** Reproduced: value 1, check on 5 March, then a 3 March artifact with value 2 gives current = 2 with `INFERRED_ORDER`, and later checks keep confirming 2 (`Log.kt:119-126`) | VERIFIED by experiment |
| C5 | **Daily series are never requested.** With business days and no holiday list, every period is `UNKNOWN`, there are no gaps, and freshness is `FRESHNESS_UNKNOWN`; `NEEDS_LOOK` excludes `UNKNOWN` (`Assessment.kt:70,126`) | VERIFIED by experiment |
| C6 | **Period model gaps.** SIDRA 6381 `202611` means "set-out-nov" and 5932 `202603` means Q3. `EveryMonths` cannot express a three-month period that advances monthly (`ObservationCalendar.kt:39`) | VERIFIED by GET and code |
| C7 | **`OBSERVED` before period end is rejected** (`Temporal.kt:124`). Any source showing a partial current period trips it, so it must land in quarantine, not kill the batch (see C3) | VERIFIED rule; trigger is THEORETICAL |
| C8 | **Logs are discarded** (`slf4j-nop`, `build.gradle.kts:21`), and nothing writes an end-of-run report | VERIFIED |
| C9 | **No resource bounds.** No per-host pacing, response size cap, request budget or wall-clock limit | VERIFIED by absence |

Not critical, despite `HANDOFF.md`: the role split. It guards against the application dropping its own triggers, which no code does. Do it when bootstrapping the Mac mini, where it is free; backups protect more.

## 4. First overnight experiment

**Smallest vertical slice (build this first).** SGS 11 plus SIDRA 1737 variable 2265: exactly the two inputs of `exPostRealInterestRate`. It exercises:
- two institutions and two formats, daily and monthly;
- the 10-year windowing (Selic history needs several groups);
- explicit missing values (2265 returns `"V": "..."` for 1979-12 to 1980-11, verified);
- PostgreSQL, artifacts and checks;
- an existing Economy query answered from ingested data through Viaduct.

**Night 1 set (two connectors, about 16 series).**

| Source | Series | Why it earns a place |
|---|---|---|
| BCB SGS | 11 Selic effective, 1 USD/BRL PTAX | Daily, long history, 10-year window limit, holidays, effectively never revised |
| BCB SGS | 432 Selic target | Every calendar day, plus future days to the next Copom: `SCHEDULED` → `OBSERVED` transitions each night |
| BCB SGS | 433 IPCA (BCB copy) | The one declared-equivalent pair, against 1737/63. Cross-source check with zero extra code paths |
| BCB SGS | 21082 delinquency, 29037 household debt, 29034 debt service | Monthly, differing lags (29037 was at Oct while 21082 was at Nov), revised for recent months |
| BCB SGS | 4513 net debt/GDP, 13762 gross debt/GDP, 5793 primary result/GDP | Revised across history when GDP is revised: the mass-revision case. `ultimos/2` returned these out of order (verified) |
| IBGE SIDRA | 1737 variables 63, 2265, 2266 | Matches the sample IDs; `modificacao` index from `servicodados…/agregados/1737/periodos` as an optional group member |
| IBGE SIDRA | 6381 variable 4099 (unemployment) | Moving-quarter periods: forces the calendar fix |
| IBGE SIDRA | 5932 variable 6564, c11255/90707 (GDP q/q) | Quarterly, revised every release: the real revision test, at the March release |
| Stretch | 4099 by state (`n3/all`, 27 rows) | Cheapest probe of the series-per-geography assumption that UrbanMesh depends on |

**Exclude RTN from night 1.**
- VERIFIED: it is a single 4.3 MB XLSX whose URL changes monthly (`…/seriehistoricaout26.xlsx`), found through CKAN `package_show`.
- It needs two-step discovery, XLSX parsing (a new dependency or hand-rolled zip and XML) and sheet layout knowledge.
- Its fiscal content largely overlaps the SGS fiscal series.
- It is the right third connector, because it is the only candidate that exercises `followUps`, binary artifacts and whole-file editions, which is how most UrbanMesh data will arrive.

**Observed access facts (all verified by GET).**
- SGS: `Cache-Control: max-age=900`, a weak ETag, dates as `dd/MM/yyyy`, string values, no metadata. An unknown series timed out at 25 s.
- SIDRA: gzip, no ETag or Last-Modified, a header row first. A future period returns 200 with only the header, the opposite of BCB.

**Success criteria.**
- The run finishes inside its budget.
- A second run straight after produces zero revisions and only checks.
- `kill -9` at three points converges to the same history.
- The real-rate query answers from PostgreSQL.
- 433 versus 1737/63 is reported.
- Every stored hash re-verifies.

## 5. Mac mini deployment

**Works today.** VERIFIED: the build passes on Apple Silicon from a fresh clone with only `mise install`. The wrapper is checksum-pinned. The test database URL is overridable (`OBSERVATORIO_TEST_DATABASE_URL`).

**Does not exist.**
- Runtime configuration: nothing reads a database URL or artifact root outside tests.
- A scripted database bootstrap: `docs/postgresql.md` is hand steps on a shared Postgres.app.
- A service definition, backups, and dependency locking.

**Simplest reproducible approach, with no new infrastructure.**
- **PostgreSQL:** Homebrew `postgresql@18` rather than Postgres.app. Postgres.app is a GUI app that needs a logged-in session and, per `docs/postgresql.md`, raises a dialog for passwordless clients, which is a hang on a headless machine. On a dedicated machine the six `pg_hba.conf` rules reduce to "scram everywhere".
- **Bootstrap:** one `ops/bootstrap.sql` creating the owner and application roles and the database, and a `migrate` command run as the owner. This is the cheap moment for the planned role split: `open()` then only verifies migrations (`PostgresKnowledgeStore.kt:86` currently migrates on every open).
- **Config:** two environment values, the JDBC URL without a password and the artifact root. Secrets stay in `~/.pgpass` (0600). Night-1 sources need no credentials.
- **Running:** `./gradlew installDist`, then a `launchd` plist checked in under `ops/` with `StartCalendarInterval`, output paths, and `caffeinate -i` around the command. Do not run through `gradlew run`: it brings the daemon and a 2 GB heap.
- **Machine settings:** enable "start up after power failure". Decide on FileVault knowingly, since it blocks unattended reboot.
- **Storage:** an artifact directory on the internal APFS volume, outside the repo. Night 1 is a few MB; the Gradle caches (about 0.9 GB here) dominate. 8 GB of RAM is ample.
- **Backup:** `pg_dump -Fc` first, then `rsync` the artifact directory. That order keeps the pair consistent, because blobs are immutable and a superset is harmless.
- **Restore drill:** restore into a scratch database and re-hash every referenced blob. Run it once before trusting the backup.
- **Operation:** SSH plus `tail` on the JSONL log and one `report` command. Nothing else.

## 6. Roadmap to the first unattended run

1. **Contract fixes:** remove `Artifact.requestKey`; add status to `Artifact` and accepted statuses to `SourceRequest`; `ingestion` depends on `source-api`.
2. **Composition root:** `migrate`, `ingest`, `report` and `query` commands against PostgreSQL; a catalog seed for the chosen series using the IDs Economy expects; Viaduct reading PostgreSQL.
3. **HTTP fetcher** on the JDK client: timeouts, per-host minimum interval, size cap, at most three in-run retries with backoff, a request budget and a wall-clock limit. It writes bytes, then records the retrieval.
4. **SGS and SIDRA connectors** on `SourceServiceContract` with recorded answers, including the 404-empty, 406, out-of-order and `...` cases.
5. **Minimal engine:**
   - a single-writer advisory lock;
   - conclude uninterpreted groups in capture order before fetching;
   - classify per distribution: new, unchanged, revision, or evidence;
   - pre-validate into quarantine;
   - set aside any group older than an existing check, with a finding;
   - always conclude a group.
6. **Run driver:** explicit windows from config; `Execution` open and finish; a JSONL log; a report with counts, quarantine, findings, `assess()` output and the 433/1737 comparison.
7. **Three kill tests on PostgreSQL** (after capture, before commit, after commit) and a repeat-run test.
8. **Mac mini** bootstrap, launchd, backup and restore drill, then night 1.
9. **Afterwards, in the order the nightly reports demand:** `assess()`-driven needs with holiday data, stored `retryAt`, the validation framework, reprocessing, the RTN connector, past editions.

## 7. What the experiment teaches for UrbanMesh

- Whether pure, I/O-free source services survive institutional quirks (status codes as data, window limits, unordered rows). This is the abstraction most worth carrying forward.
- Whether derived sync state is usable when publication metadata is absent, or whether it collapses to `UNKNOWN` and polling. C5 suggests the latter is common.
- How much bitemporal machinery real sources can feed, and whether per-period provenance such as `modificacao` is worth trusting.
- With the state-level stretch: the cost of one series per geography, which decides whether UrbanMesh needs a dimensional or entity model instead.
- With RTN next: whether whole-file editions fit the group and check model. That is the nearest proxy for shapefiles, registries and bulk dumps.

---

## Part B: critique of the step 4 plan

**Checked claims.** 133 tests pass: VERIFIED. "No migration needed": true for the plan as written, but not if HTTP status is recorded on retrievals, which I recommend.

| # | Problem real? | Fix right? | Needed before first ingestion? |
|---|---|---|---|
| 1 Late artifacts | **Yes**, reproduced. The root cause is that a check does not say what it confirmed | Capture order is right. Per-value quarantine is more than needed and discards a true transient value. A full repair would record the late value and re-record the later confirmation as a new revision of the same content (I verified that A-B-A as added evidence yields `AMBIGUOUS`, and as a new revision yields the correct answer) | The ordering invariant, yes. Per-value classification, no: set the whole late group aside with a finding |
| 2 `except` overload | **Yes**, reproduced: the same period is due for revisit on every run | Acceptable as a patch in `assess()`. Cleaner is to split "looked, not confirmed" from "not looked" | Not for night 1 (explicit windows), but it is cheap. Required before `assess()` drives fetching |
| 3 Duplicates versus editions | **Yes**: the doc contradicts `SyntheticFileService` | Right | Only the narrow half: two served-now values for one period that differ → quarantine both. The edition half waits |
| 4 "Unchanged" without a check | **Yes**, a doc precedence defect | Right | No: night 1 has one distribution per dataset. It falls out of per-distribution classification anyway |
| 5 Absence across distributions | **Yes** | Right | No, same reason |
| 6 Damaged answer looks like absence | **Yes**, but low stakes: the default `AbsenceMeaning.UNKNOWN` only records a finding | Mostly. Simpler: any problem → no check and no absence conclusions for the group; publish readable values. JSON sources fail to parse when truncated, so the partial-read branch matters only for line formats | The simple rule, yes |
| 7 `requestKey` cannot be rebuilt | **Yes** (`Stores.kt:128-139`); no service reads it | Right | Yes, trivial |
| 8 Clock rollback at retrieval | **Yes**, THEORETICAL on an NTP-synced machine | Right but one-sided. Also compare against the response `Date` header, which catches a clock that is ahead; that is the case that poisons ordering permanently | Cheap; include |
| 9 `validate` rejects the whole batch | **Yes** | Right but incomplete: also needs a guaranteed conclusion for a group that still cannot commit (C3) | **Yes, the most important of the nine** |
| Ambiguous version in force | Real only when dated evidence conflicts | Unnecessary if classification compares with what the distribution last served. Adding evidence to a contender the distribution has already moved past would entrench the ambiguity | No |

**What the plan misses.**
- C2 (status semantics), C3's blocking interaction with issue 1's fix, C5, C6, and the catalog seed for real series.
- Any real HTTP. A scripted fetcher cannot reveal what five GETs did.
- Resource bounds, logging and the report, all deferred yet all required for "unattended".
- Per-check `checkedAt` should be no earlier than every retrieval in its group; this is unspecified.
- Nothing stores a POST body, so an interpreter cannot tell such requests apart. THEORETICAL for these sources.

**What to cut from step 4.**
- Past-edition classification and the ambiguity special case.
- Per-value late quarantine.
- Bounded reclassification on `Stale`: take a lock, and treat `Stale` as a bug to report.
- The interrupt-at-every-write suite across both stores. It is a good idea and should come later; three kill points on PostgreSQL cover night 1.

**Open decisions.**
- **Quarantine late values:** agree on never letting them silently reorder history. Implement it now as "set the late group aside, publish nothing, record a finding". Revisit when reprocessing (step 7) needs the same machinery.
- **Past editions now or later:** **defer.** No night-1 source serves editions. The fixture and types already exist, so deferring costs nothing, and RTN will supply real requirements.

**Ordering.** The author's instinct to put a small real connector right after step 4 is right but too late. Pull the HTTP fetcher and both connectors in front of the classifier. Shrink step 4 to the minimal engine in roadmap item 5, and take only the driver, bounds and report from step 5. Leave the rest of steps 5 to 7 until nightly reports show which of them real data actually demands.
