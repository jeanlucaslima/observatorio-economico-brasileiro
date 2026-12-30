# Handoff

State as of 2026-12-29, after the first supervised experiment. Two real series, BCB SGS 11 (daily Selic) and
IBGE SIDRA 1737/2265 (12-month IPCA), are ingested into PostgreSQL and answered through Viaduct.
Of [section 14](docs/ingestion.md), steps 1 to 4 are done. Section 15 describes the engine as built.

## Results of the experiment

| Check | Result |
|---|---|
| Backfill | 10,734 values, 1979 to 2026, 6 requests, 12 s. No findings, nothing quarantined |
| Repeated twice | Identical bytes. No revision or evidence added, only checks |
| Values against raw artifacts | All 10,734 match, checked by a separate script |
| `kill -9` four times during a real backfill | The history ended identical to the uninterrupted one |
| Offline | Failed in about 12 s, touched nothing, recovered on the next run |
| Viaduct on PostgreSQL | Real rate for November 2026 is 8.9006%, as with the sample. Evidence leads to the stored artifact |

Not shown: a real revision (nothing was revised), a run longer than seconds, or a run without supervision.
The 12 commits before the millisecond fix have finer times, which the graph shows cut short.

## Read first

1. [Architecture and domain model](docs/architecture.md)
2. [Temporal and evidence semantics](docs/temporal-and-evidence.md)
3. [Decisions, limitations and open questions](docs/decisions.md)
4. [Ingestion architecture](docs/ingestion.md)
5. [Source services and publication policies](docs/sources-and-policies.md)

## Before the first unattended run

1. **Deployment.** On the target machine: PostgreSQL that starts without a login, a `launchd` job for `ingest`,
   and the two environment settings. Nothing starts `ingest` by itself today.
2. **Separate roles**, mandatory for the persistent deployment. See below.
3. **Backup and a tested restore** of the database and `data/artifacts` together: database first.
4. **Someone has to look.** `report` and the exit status say what went wrong, but nothing sends them anywhere.

Then, as the expanded queue demands: monthly and `SCHEDULED` SGS series, SIDRA periods and classifications
(see [sources](docs/sources-and-policies.md)), cross-source checks, and needs derived from `assess()`.
`FetchLimits` allows 500 requests and 2 hours per run: review it for a longer queue. One failed source does
not stop the others, but trouble with the database or disk stops the run.

Not allowed yet: further connectors, continuous scheduling, HTTP serving, MCP, frontends, pushing.

### PostgreSQL

Read [the local setup](docs/postgresql.md) first. In short:

- Connect as `observatorio`, never as the operating system user. Its password is only in `~/.pgpass`.
- Do not change the server's configuration, roles or other databases without approval.
- **Before the persistent deployment:** split the role into a migration owner and a restricted application
  role, as planned in that document. The database side needs approval.
- Add no connection pool, infrastructure or optimization without a demonstrated need.

## What the sources returned on 2026-12-29

| Endpoint | Behaviour |
|---|---|
| `api.bcb.gov.br/dados/serie/bcdata.sgs.{code}/dados` | `dd/MM/yyyy` dates and string values. No publication or modification date, and no unit |
| Same, series 432 (Selic target) | Every calendar day, including future days up to 2027-01-27 |
| Same, series 11 (effective Selic) | Business days only, in percent per day |
| `apisidra.ibge.gov.br/values/t/1737/...` | First array element is a header row. Months are `yyyyMM` |
| `servicodados.ibge.gov.br/api/v3/agregados/1737/periodos` | A `modificacao` date per month. December 1979 shows 2008 |

## Working here

- `mise install` provides Java 21. `./gradlew --parallel fullTest` runs everything and needs PostgreSQL.
  `./gradlew build` leaves out the PostgreSQL tests. The README shows how to query.
- Do not upgrade Kotlin past 2.3: Viaduct 3.0.0 accepts only 2.2 or 2.3.
- Use the Viaduct docs from the `v3.0.0` tag of `airbnb/viaduct`.
- Keep the memory settings in `gradle.properties`. Repeated builds fail without them.
- Viaduct checks at startup that every `@resolver` has an implementation. Keep it that way.
- Make one small commit per finished task, with `fullTest` passing. Do not push unless asked.
