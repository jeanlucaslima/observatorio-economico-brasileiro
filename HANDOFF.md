# Handoff

State as of 2026-12-29. Catalog and Economy run in Viaduct against the in-memory sample. Of the approved
[ingestion architecture](docs/ingestion.md), section 14, these steps are done: 1 (temporal log),
2 (PostgreSQL) and 3 (source contracts and policies). Steps 4 to 7 are not started, so nothing can be
ingested yet.

## Read first

1. [Architecture and domain model](docs/architecture.md)
2. [Temporal and evidence semantics](docs/temporal-and-evidence.md)
3. [Decisions, limitations and open questions](docs/decisions.md)
4. [Ingestion architecture](docs/ingestion.md)
5. [Source services and publication policies](docs/sources-and-policies.md)

## Next session

Continue with step 4 of [section 14](docs/ingestion.md): artifact capture, ingestion, classification and
atomic publication. Useful to know:

- `ingestion` does not depend on `source-api` yet. The engine will need it.
- `SyntheticUpstream`, its two services and `TestClock` are in the test fixtures of `source-api`.
- `SourceServiceContract.fetch` shows how `followUps` is meant to be used.
- Round retrieval times to microseconds. PostgreSQL keeps no more.
- Section 3 of the architecture has the classification table. Section 7 has the failure table.

Not allowed yet: real connectors, continuous scheduling, HTTP serving, MCP, frontends, pushing.

### PostgreSQL

Read [the local setup](docs/postgresql.md) first. In short:

- Connect as `observatorio`, never as the operating system user. Its password is only in `~/.pgpass`.
- Do not change the server's configuration, roles or other databases without approval.
- **Before any real source:** split the role into a migration owner and a restricted application role, as
  planned in that document. The database side needs approval.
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

- `mise install` provides Java 21. `./gradlew fullTest` runs everything and needs PostgreSQL.
  `./gradlew build` leaves out the PostgreSQL tests. The README shows how to query.
- Do not upgrade Kotlin past 2.3: Viaduct 3.0.0 accepts only 2.2 or 2.3.
- Use the Viaduct docs from the `v3.0.0` tag of `airbnb/viaduct`.
- Keep the memory settings in `gradle.properties`. Repeated builds fail without them.
- Viaduct checks at startup that every `@resolver` has an implementation. Keep it that way.
- Make one small commit per finished task, with `fullTest` passing. Do not push unless asked.
