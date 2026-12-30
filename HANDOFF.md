# Handoff

State as of 2026-12-29. Catalog and Economy run in Viaduct against the in-memory sample. Of the approved
[ingestion architecture](docs/ingestion.md), section 14, steps 1 (temporal log) and 2 (PostgreSQL) are
done. Steps 3 to 7 are not started.

## Read first

1. [Architecture and domain model](docs/architecture.md)
2. [Temporal and evidence semantics](docs/temporal-and-evidence.md)
3. [Decisions, limitations and open questions](docs/decisions.md)
4. [Ingestion architecture](docs/ingestion.md)

## Next session

Continue with step 3 of [section 14](docs/ingestion.md): source service contracts and publication policies.

Not allowed yet: real connectors, continuous scheduling, HTTP serving, MCP, frontends, pushing.

### PostgreSQL

- Postgres.app 18.4 on `localhost:5432`, databases `observatorio_dev` (empty) and `observatorio_test`.
- Connect as the role `observatorio`. It owns both databases and can reach no others. Its password is
  only in `~/.pgpass`, which JDBC and `psql` read on their own.
- Its access rules are at the top of the server's `pg_hba.conf`. The previous file is beside it, as
  `pg_hba.conf.before-observatorio-20261229`.
- Do not connect from Java as the operating system user. Postgres.app then shows a permission dialog
  for every connection.
- Do not touch the server's other databases, roles or configuration.
- Tests create a throwaway schema each. `OBSERVATORIO_TEST_DATABASE_URL` points them elsewhere.
- Before real data or deployment, split the role in two: one that migrates, one that only reads and adds.

## What the sources returned on 2026-12-29

| Endpoint | Behaviour |
|---|---|
| `api.bcb.gov.br/dados/serie/bcdata.sgs.{code}/dados` | `dd/MM/yyyy` dates and string values. No publication or modification date, and no unit |
| Same, series 432 (Selic target) | Every calendar day, including future days up to 2027-01-27 |
| Same, series 11 (effective Selic) | Business days only, in percent per day |
| `apisidra.ibge.gov.br/values/t/1737/...` | First array element is a header row. Months are `yyyyMM` |
| `servicodados.ibge.gov.br/api/v3/agregados/1737/periodos` | A `modificacao` date per month. December 1979 shows 2008 |

## Working here

- `mise install` provides Java 21. `./gradlew build` runs all tests, and needs PostgreSQL. The README shows how to query.
- Do not upgrade Kotlin past 2.3: Viaduct 3.0.0 accepts only 2.2 or 2.3.
- Use the Viaduct docs from the `v3.0.0` tag of `airbnb/viaduct`.
- Keep the memory settings in `gradle.properties`. Repeated builds fail without them.
- Viaduct checks at startup that every `@resolver` has an implementation. Keep it that way.
- Make one small commit per finished task, with the build passing. Do not push unless asked.
