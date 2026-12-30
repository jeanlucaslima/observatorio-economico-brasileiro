# Handoff

State as of 2026-12-29. The project is leaving the development machine for a dedicated Mac mini. This file and what
it links to are all there is to know: nothing depends on earlier conversations.

> **See [the 2026-12-30 session update](#session-update-2026-12-30--data-coverage-expanded) first.** It records
> the deployment onto this machine and the first real expansion of data coverage, and supersedes the rows below
> where they disagree.

## Session update, 2026-12-30 — data coverage expanded

An autonomous session deployed the project on this machine (mise, not Homebrew) and expanded coverage from two
series to twelve, all read by the existing SGS and SIDRA services. No pushes. No sudo. No data deleted.

### Current state
- **Commit:** `725a621` (`Add credit and government-debt monthly series`). Working tree clean. Not pushed.
- **Three new commits** on `main` after `b899224`: `b9b025d` (FX + IPCA monthly/YTD), `19aa4c2` (monthly-SGS
  engine support + household debt), `725a621` (credit + government debt).
- **Database `observatorio`:** 12 series, 21,740 observations and revisions, 168 artifacts (all intact, 0 lost),
  0 quarantined. Revision fingerprint `21740 | bc1eacb0011014a577c7d5e6533e3524`.
- **Tests:** `fullTest` green, including the 20 restricted-role tests. **Idempotency:** a re-run reports only
  `unchanged`, 0 findings. **Provenance:** `verify` reports every artifact intact.

### Implemented series and historical coverage (all BCB SGS daily/monthly and IBGE SIDRA monthly, national)
| Series | What | Period kind | Coverage | Values |
|---|---|---|---|---|
| `bcb-sgs-11` | Effective Selic | business-daily | 1986-06-04 → 2026-12-29 | 10,170 (+314 UNKNOWN pre-2017) |
| `bcb-sgs-1` | BRL/USD selling rate | business-daily | 1994-07-01 → 2026-12-29 | 8,155 |
| `bcb-sgs-29037` | Household debt / income | monthly | 2005-01 → 2026-10 | 262 |
| `bcb-sgs-29034` | Household debt service ratio | monthly | 2005-03 → 2026-10 | 260 |
| `bcb-sgs-20539` | Credit balance (R$ mn) | monthly | 2007-03 → 2026-11 | 237 |
| `bcb-sgs-20622` | Credit / GDP (%) | monthly | 2007-03 → 2026-11 | 237 |
| `bcb-sgs-20714` | Non-earmarked credit rate (% a.a.) | monthly | 2011-03 → 2026-11 | 189 |
| `bcb-sgs-13762` | General govt gross debt / GDP (%) | monthly | 2006-12 → 2026-10 | 239 |
| `bcb-sgs-4513` | Public-sector net debt / GDP (%) | monthly | 2001-12 → 2026-10 | 299 |
| `ibge-sidra-1737-2265` | IPCA, 12-month (%) | monthly | 1980-12 → 2026-11 | 552 |
| `ibge-sidra-1737-63` | IPCA, monthly (%) | monthly | 1980-01 → 2026-11 | 563 |
| `ibge-sidra-1737-69` | IPCA, year-to-date (%) | monthly | 1980-01 → 2026-11 | 563 |

Every endpoint was verified live on 2026-12-30 and values spot-checked against the source. Covers P0 interest
rates, exchange rate, inflation, household debt, credit, and government debt. Revenue and expenditure remain open.

### Architectural change this session
- **SgsService now reads monthly series** (first-of-month dated) as whole months, not single days; a value dated
  any other day is refused (`bcb-sgs.monthly`). This removed the landmine that blocked every monthly SGS series.
  A series is marked monthly via the new `monthly` set on `SgsService`; the Portfolio uses one `monthlySgs()`
  descriptor helper. See `connectors/.../SgsService.kt` and `Portfolio.kt`.
- **`KilledProcessTest` decoupled from the live catalog:** it now pins the two canonical series, so adding series
  no longer changes its request/group counts. Do this for any future engine test that drives the real Portfolio.

### Investigated but NOT implemented (with blockers)
- **SGS 13982 — international reserves (daily, US$ mn):** verified, but 404 before its (≈2000s) start; deferred
  only to pin the start date. Trivial to add (daily, existing service).
- **SGS 432 — Selic target (daily):** publishes *future* calendar days (to 2027-01-27). Needs a `SCHEDULED`
  release stage first, or future days would be stored as `RECORDED`. Do not add before that.
- **Government revenue & expenditure (P0):** central-government primary revenue/expenditure are published in the
  Treasury RTN as **XLSX**; needs the spreadsheet reader (JDK ZIP+XML, no new library). Check whether any usable
  aggregates exist in SGS monthly first.
- **BCB SGS transient HTML-200 under burst load:** rapid back-to-back requests occasionally get a 200 with an
  HTML error page; the engine correctly sets the group aside and the next run repairs it (observed and recovered
  this session). Not a bug. Pace requests (the campaign's 1 req/s, one host at a time).

### Deployment and scheduled ingestion on this machine
- **PostgreSQL 18.7 via mise** (not Homebrew). Running cluster, data dir `~/.local/share/postgres/18`, listens on
  `localhost` only. pg_hba already requires scram over TCP — **not changed**.
- **Config:** `~/.config/observatorio/config.env` (no secrets). `PG_BIN=~/.local/share/mise/installs/postgres/18/.mise-bins`,
  `JAVA_HOME=~/.local/share/mise/installs/java/temurin-21`. Passwords in `~/.pgpass` (0600).
- **Roles/DBs:** owner `observatorio`, runtime `observatorio_app`; databases `observatorio`, `observatorio_test`.
  Drill DBs `observatorio_drill`, `observatorio_recovery_drill` and one backup under `~/observatorio/backups/` are
  kept on purpose.
- **Scheduled ingestion:** user **LaunchAgent** `~/Library/LaunchAgents/org.observatorio.ingest.plist`, nightly
  **22:30**, loaded in `gui/$(id -u)` (no sudo, no system daemon). **It only fires while the user is logged in and
  the Mac is awake (caffeinate).** The `render-launchd.sh`/`brew services`/`/Library/LaunchDaemons` path in
  `docs/deployment.md` does NOT apply here. To pause: `launchctl bootout gui/$(id -u)/org.observatorio.ingest`.
- A running progress log and morning report for this session are in `~/observatorio/overnight/` (outside the repo).

### Exact commands
```shell
# Ingest (bounded; writes a run log, report and verify; appends runs/history.tsv)
ops/ingest.sh                       # or: ops/ingest.sh --detach   (survives logout)
ops/observatorio.sh ingest          # the raw command (no wrapper)

# Tests (the env var runs the 20 restricted-role tests too; without it they are skipped)
OBSERVATORIO_TEST_RUNTIME_DATABASE_URL='jdbc:postgresql://localhost:5432/observatorio_test?user=observatorio_app' \
    ./gradlew --parallel fullTest

# Verification and reports
ops/observatorio.sh verify          # artifact integrity
ops/observatorio.sh report          # per-series state and coverage
column -t ~/observatorio/runs/history.tsv

# After changing connector code: rebuild the release and re-point current
ops/install.sh && ops/observatorio.sh migrate && ops/doctor.sh

# One-off query against the graph
ops/observatorio.sh query '{ economy { exPostRealInterestRate(month: "2026-11-01") { realPercent } } }'
```

### Remaining P0 / P1, by relevance and feasibility
1. **Money & more credit (trivial now, monthly SGS):** M1/M2/M4 (27791/27810/27815), corporate credit
   (20540/20632/20718/21083/21086/20787), whole-market spreads (20783/20786). Config-only; backfill + verify.
2. **Reserves 13982** (pin start) and **Selic target 432** (after a `SCHEDULED` stage). External sector + policy.
3. **Government revenue & expenditure (P0):** build the spreadsheet reader, then Treasury RTN. Also unlocks SINAPI
   and EPE later.
4. **Raw-capture command** (store a file as an artifact without a parser): unblocks wave 0's overwrite-prone files
   (Mapa de Empresas, May–Oct 2026 only) and any AI-acquired `file:` request.
5. **SIDRA classifications** → GDP by sector, IPCA groups, retail/industry; then states/municipalities, then
   quarterly/yearly. These open most of wave 1–2.

### Decisions
- **Approved this session:** use mise for PostgreSQL; a user LaunchAgent (no sudo); keep the drill DBs and backup;
  expand P0 coverage now; an agent may *acquire* hard sources (as `file:` bytes) but must never *author*
  observations. See [[ai-assisted-acquisition]] in the agent's memory.
- **Still needed from the owner:** the five in [the owner's open decisions](#the-owners-open-decisions) below
  (DataJud terms, the private publishers, FRED key, the Focus convention, the campaign limits); and whether to
  raise the per-run limits (500 req / 2 h) for a longer backfill.

### Recommended next steps for a multi-hour autonomous session
Work in small commits, each with `fullTest` passing; pace requests to BCB. Order: (1) money + corporate/market
credit monthly series — fast, high value; (2) reserves 13982 and the `SCHEDULED` stage then Selic target 432;
(3) the spreadsheet reader → Treasury RTN for revenue/expenditure; (4) the raw-capture command for wave-0
overwrite-prone files; (5) SIDRA classifications. Backfill and verify (provenance, idempotency, value spot-checks)
after each. For browser-only / discovery sources, acquire as `file:` artifacts — never transcribe numbers.

## What this is

An executable knowledge graph of the Brazilian economy: Kotlin, Viaduct 3.0.0, PostgreSQL, and raw artifacts kept by
hash. It should let people and agents examine claims about the economy (recession, boom, fiscal pressure) through
many independent signals, each traceable to the bytes a source served and to when we saw them. There is
deliberately no single crisis score.

**UrbanMesh** is a possible later system for urban and economic intelligence. This project is independent of it. It
tests patterns that UrbanMesh might reuse: source services without I/O, evidence and provenance, append-only time,
offline recovery, and domains composed in one graph. What is proven here holds for scalar time series only, not for
places, networks or registries.

**The Mac mini** is to be a persistent data node that need not always be on. Two principles follow. Offline
first: being off for weeks loses nothing that sources still serve. Self-healing: every run derives what
is missing from the data itself, so the next run repairs what the last one left.

## Where things stand

| Part | State |
|---|---|
| Model, time and evidence rules, PostgreSQL and artifact stores | Done |
| Source contract, publication policies, assessment | Done. `assess()` only reports, it does not decide what to fetch |
| Engine: capture, classify, quarantine, commit, resume | Done |
| Connectors | SGS daily **and monthly** series (monthly added 2026-12-30). SIDRA monthly national tables without classifications |
| Series ingested | **Twelve** as of 2026-12-30 (was two). See the [session update](#session-update-2026-12-30--data-coverage-expanded) |
| Commands | `migrate`, `ingest`, `report`, `verify`, `query`, `sample` |
| Restricted runtime role, deployment scripts, backup and restore | Done and rehearsed, not yet used on the Mac mini |
| Source inventory of 50 packages | Done. No package beyond the two series has been started |
| Scheduling, alerts, HTTP, MCP, frontend | Not started |

### The supervised experiment, 2026-12-29

| Check | Result |
|---|---|
| Backfill | 10,734 values, 1979 to 2026, 6 requests, 12 s. No findings, nothing quarantined |
| Repeated twice | Identical bytes. No revision or evidence added, only checks |
| Values against raw artifacts | All 10,734 match, checked by a separate script |
| `kill -9` four times during a real backfill | The history ended identical to the uninterrupted one |
| Offline | Failed in about 12 s, touched nothing, recovered on the next run |
| Viaduct on PostgreSQL | Real rate for November 2026 is 8.9006%, as with the sample. Evidence leads to the stored artifact |

The deployment rehearsal repeated it the same evening on an empty database, as the restricted role, and got the same
10,734 values. Two more `kill -9` during that backfill, and a restored backup, gave the same history too.

**Not shown by any of this:** a real revision, a run longer than seconds, or a run without supervision.

## Read

| Document | For |
|---|---|
| [Architecture](docs/architecture.md) | Modules, storage, domain model |
| [Temporal and evidence semantics](docs/temporal-and-evidence.md) | The rules everything rests on |
| [Decisions, limitations, open questions](docs/decisions.md) | Why things are as they are |
| [Ingestion](docs/ingestion.md) | The engine. Section 15 is what was built, and wins over the rest |
| [Source services and policies](docs/sources-and-policies.md) | Before writing a connector |
| [Deployment](docs/deployment.md) | Install, run, back up, restore, credentials, approvals |
| [Source inventory](docs/sources/README.md), [`queue.json`](docs/sources/queue.json) | The 50 packages in order, with access, terms and checks |
| [Campaign](docs/sources/campaign.md) | How to run the overnight ingestion, and its acceptance criteria |
| [Independent review](docs/reviews/2026-12-29-independent-review.md), [outcome](docs/reviews/2026-12-29-review-outcome.md) | Claude Fable's critique, what was decided, what stays open |
| [PostgreSQL on the development machine](docs/postgresql.md) | Only for that machine |

## Sequence on the Mac mini

Follow [deployment](docs/deployment.md). Commit nothing machine-specific. Stop at the first step that does not give the
expected result.

1. Clone or unpack the repository. Compare the commit with the departure report.
2. Install the dependencies. *(approval)*
3. Bootstrap PostgreSQL: require passwords *(approval)*, then create the roles and databases.
4. Install the release and apply the migrations.
5. Configure storage outside the repository. `ops/doctor.sh` must be all `ok`.
6. Run the complete test suite, including the tests of the restricted role.
7. Repeat the two-series experiment, supervised.
8. Verify provenance, idempotency, the Viaduct queries and recovery.
9. Back up, restore into a new database, compare.
10. Report to the owner. With a yes, install the `launchd` jobs *(approval)* and let the two series run for some nights.
11. Then work through the queue, starting with the priorities below.

## Priorities after that

1. **Certificate errors are retried as if temporary.** They should be permanent failures. Small, in `HttpFetcher`.
2. **Raw capture of files that publishers overwrite** (wave 0). Mapa de Empresas links only May to October 2026,
   and each month of delay may lose history for good. There is no command yet that captures without a parser.
3. ~~**SGS monthly periods**~~ — **done 2026-12-30** (monthly series are stored as whole months; off-first-day
   values are refused). Still open: **future days of series 432 as `SCHEDULED`**. Do not add series 432 before
   that, or its future target-rate days would be stored as `RECORDED`.
4. **SIDRA classifications, then states and municipalities, then quarters and years.** With the item above, these four
   open the 8 packages of wave 1.
5. **Alerts, and scheduled backups to another disk.**
6. Longer limits for a campaign: today 500 requests and 2 hours, one request at a time.
7. A spreadsheet reader. Nine packages need it, and the JDK's ZIP and XML parsers are enough.
8. Rolling quarters, cross-source checks, needs derived from `assess()`, reprocessing.

## Known defects and limits

- Certificate errors, as above.
- SIDRA rolling quarters are refused, because their codes look like months.
- Daily Selic before 2017 shows 314 weekdays without a value as `UNKNOWN`. Holidays are only trusted from 2017.
- `BankHolidays` ends in 2027 and is code.
- Holding only what we fetched: earlier `asOf` dates than a machine's first run return nothing.
- One failed source does not stop the others, but trouble with the database or disk stops the run.
- Library logs are discarded (`slf4j-nop`). Our own events are in `home/logs`.
- No credentials, FTP or 7z, and answers are held in memory up to 32 MB.
- Checks grow with each run, and reading a series slows with them. Not a problem yet.
- On the development machine, the 12 commits before the millisecond fix have finer times than the graph shows.

## Licences and access

Details for each package are in the inventory. **Most licences were not checked**, so check before redistributing.

| Finding | Sources |
|---|---|
| Open licence seen | BCB open data, Treasury RTN and debt, ANEEL (ODbL), ONS (CC BY) |
| Terms forbid commercial use and redistribution, and using it means accepting them | CNJ DataJud. Never called |
| No permission found to store or redistribute | Serasa, FGV, FipeZAP |
| Needs the owner's API key and a review of its terms | FRED/ALFRED |
| Refuses scripts. Do not work around it | São Paulo ITBI |
| Not reachable as tried | ANTT, ANA HidroWeb |

Corporate insolvency has no usable source yet.

## The owner's open decisions

1. May UrbanMesh become commercial? If so, leave DataJud out.
2. May FipeZAP, FGV and Serasa data be stored privately, without a permission we found?
3. Is FRED/ALFRED wanted?
4. For Focus: is the period the survey date, and the target year a dimension? Recommended, as the model stays as it is.
5. The campaign's proposed limits, in [the campaign](docs/sources/campaign.md).

## Rules for working here

- One small commit per finished task, with `./gradlew --parallel fullTest` passing. **Never push without being asked.**
- Not allowed without approval: installing software, changing PostgreSQL's configuration, macOS settings, network exposure,
  or `launchd` jobs. Nor starting the campaign, HTTP serving, MCP or frontends.
- Never delete evidence: databases, artifacts, backups. Never edit a migration that has run.
- Passwords stay in `~/.pgpass`. Never print them, or put them in a URL, a file here or a log.
- The runtime connects as `observatorio_app`, never as the owner. Only `migrate`, backups and restores use the owner.
- Add no dependency, pool or infrastructure without a demonstrated need.
- `mise install` provides Java 21. Do not upgrade Kotlin past 2.3: Viaduct 3.0.0 accepts only 2.2 or 2.3.
- Use the Viaduct docs from the `v3.0.0` tag of `airbnb/viaduct`. Later docs describe another version.
- Keep the memory settings in `gradle.properties`. Repeated builds fail without them.
- Viaduct checks at startup that every `@resolver` has an implementation. Keep it that way.

## What the two sources returned on 2026-12-29

| Endpoint | Behaviour |
|---|---|
| `api.bcb.gov.br/dados/serie/bcdata.sgs.{code}/dados` | `dd/MM/yyyy` dates and string values. No publication date and no unit. 404 means nothing in this window, 406 a daily window over 10 years |
| Same, series 432 (Selic target) | Every calendar day, including future days up to 2027-01-27 |
| Same, series 11 (effective Selic) | Business days only, in percent per day |
| Same, `ultimos/N` | Not always in date order |
| `apisidra.ibge.gov.br/values/t/1737/...` | First array element is a header row. Months are `yyyyMM`. A future period gives only the header |
| `servicodados.ibge.gov.br/api/v3/agregados/1737/periodos` | A `modificacao` date per month. Many old months show a load date in 2008 |
