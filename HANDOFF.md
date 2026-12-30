# Handoff

State as of 2026-12-29. The project is leaving the development machine for a dedicated Mac mini. This file and what
it links to are all there is to know: nothing depends on earlier conversations.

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
| Connectors | SGS, daily series only. SIDRA, monthly national tables without classifications only |
| Series ingested | Two: SGS 11 (daily Selic) and SIDRA 1737/2265 (12-month IPCA) |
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
3. **SGS monthly periods**, and future days of series 432 as `SCHEDULED`. Do not configure a monthly SGS series before
   this: each value would be stored as a single day, and the log cannot be edited.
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
