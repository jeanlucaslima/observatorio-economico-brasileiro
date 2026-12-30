# Handoff

State as of 2026-12-29. The knowledge runtime phase is complete: Catalog and Economy run in Viaduct
against a fixed in-memory store. The ingestion architecture is **proposed and awaiting review**. None
of it is implemented.

## Read first

1. [Architecture and domain model](docs/architecture.md)
2. [Temporal and evidence semantics](docs/temporal-and-evidence.md)
3. [Decisions, limitations and open questions](docs/decisions.md)
4. [Ingestion architecture (proposal)](docs/ingestion.md)

## Next session

1. Get answers to decisions 1 to 4 in [section 13 of the proposal](docs/ingestion.md#13-decisions-needed).
   They change established contracts, so do not implement them before approval.
2. Then follow the order of work in section 14, starting with the temporal log.

`LateEvidenceExperiment.kt` shows why the current rules cannot simply accept late evidence. It is an
experiment: replace it with real tests once the temporal log exists.

Not allowed in this phase without separate approval: real connectors, concrete persistence, schedulers.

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
