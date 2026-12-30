# Handoff

State as of 2026-12-29. The knowledge runtime phase is complete: Catalog and Economy run in Viaduct
against a fixed in-memory store. The ingestion architecture is **approved**. None of it is
implemented yet.

## Read first

1. [Architecture and domain model](docs/architecture.md)
2. [Temporal and evidence semantics](docs/temporal-and-evidence.md)
3. [Decisions, limitations and open questions](docs/decisions.md)
4. [Ingestion architecture](docs/ingestion.md)

## Next session

Implement [the ingestion architecture](docs/ingestion.md) in the order of its section 14, starting with
the temporal log. Section 5 explains how conflicting evidence must be handled. `LateEvidenceExperiment.kt`
still models the rejected guard: replace it with real tests.

Not allowed yet: real connectors, continuous scheduling, HTTP serving, MCP, frontends, pushing.

### PostgreSQL

Approved for persistence. Inspected read-only on 2026-12-29. Nothing has been created.

- Postgres.app 18.4 on `localhost:5432`. Tools are in `/Applications/Postgres.app/Contents/Versions/18/bin`.
- Local connections use the operating system user and need no password.
- Planned databases: `observatorio_dev` and `observatorio_test`. Neither name was taken.
- The server hosts many unrelated databases. Do not touch them, any role, or the server configuration.
- Postgres.app may ask the user to allow a new client such as Java the first time it connects.

## What the sources returned on 2026-12-29

| Endpoint | Behaviour |
|---|---|
| `api.bcb.gov.br/dados/serie/bcdata.sgs.{code}/dados` | `dd/MM/yyyy` dates and string values. No publication or modification date, and no unit |
| Same, series 432 (Selic target) | Every calendar day, including future days up to 2027-01-27 |
| Same, series 11 (effective Selic) | Business days only, in percent per day |
| `apisidra.ibge.gov.br/values/t/1737/...` | First array element is a header row. Months are `yyyyMM` |
| `servicodados.ibge.gov.br/api/v3/agregados/1737/periodos` | A `modificacao` date per month. December 1979 shows 2008 |

## Working here

- `mise install` provides Java 21. `./gradlew build` runs all tests. The README shows how to query.
- Do not upgrade Kotlin past 2.3: Viaduct 3.0.0 accepts only 2.2 or 2.3.
- Use the Viaduct docs from the `v3.0.0` tag of `airbnb/viaduct`.
- Keep the memory settings in `gradle.properties`. Repeated builds fail without them.
- Viaduct checks at startup that every `@resolver` has an implementation. Keep it that way.
- Make one small commit per finished task, with the build passing. Do not push unless asked.
