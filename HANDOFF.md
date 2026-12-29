# Handoff

State as of 2026-12-29. The knowledge runtime phase is complete: Catalog and Economy run in Viaduct
against a fixed in-memory store.

## Read first

1. [Architecture and domain model](docs/architecture.md)
2. [Temporal and evidence semantics](docs/temporal-and-evidence.md)
3. [Decisions, limitations and open questions](docs/decisions.md)

## Next session

Source service contracts, ingestion infrastructure, data quality and offline-first synchronization.
None of it has been designed or started. What already constrains it:

- Source services own external contracts, retrieval, source-specific transformations and provenance.
- Their output has to become the `knowledge` types: `Retrieval` and `RecordedRevision` with `Evidence`.
- `dateRevision` rejects contradictory revisions. Use it rather than reimplementing the rules.
- There are only read interfaces. No write interface exists.
- The open questions in `docs/decisions.md` mostly concern ingestion.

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
