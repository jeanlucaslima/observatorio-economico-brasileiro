# Decisions, limitations and open questions

## Decisions

| Decision | Why |
|---|---|
| Viaduct is the execution runtime, not a gateway | Domain logic composes through one graph |
| Viaduct pinned to 3.0.0 | Latest release when chosen. 3.0 had many breaking changes, and the online docs may describe the unreleased 4.0 |
| Storage only behind `CatalogReader` and `ObservationReader` | Keeps resolvers independent of PostgreSQL or any other store |
| Economy reads through the graph, not storage | Keeps domains separate from sources and storage |
| Sources and tenants need not match one to one | Economy combines BCB and IBGE |
| Generic series, typed domain concepts | New datasets need no schema change, while stable concepts stay readable |
| Strict availability | Missing history is safer than false history |
| Revisions cite evidence, not one retrieval | A value and its dates can come from different artifacts |
| Kind and stage are separate fields | A value can be both estimated and provisional |
| Columns for bulk observations | In an early rough test, 100,000 points took about 0.1 s as columns and 0.6 s as objects |
| IBGE table 1737 is the primary IPCA source | IBGE produces it. BCB's copy (SGS 433) is reserved for cross-validation |
| Real rate uses effective Selic, not the target | It measures what was earned over the same 12 months as inflation |
| Ingestion will be a separate command in this codebase | A failed backfill cannot affect queries |
| Deferred: HTTP, scheduling, MCP, agents, frontend, `Place` | Not needed to validate the runtime |

## Known limitations

- **No real history.** Every sample value is known only from 2026-12-29, so earlier `asOf` queries
  return nothing. Revision behaviour is tested with synthetic dates.
- **Raw sample responses are not in the repository.** Retrievals record their hashes, but the
  artifacts that locators point into were not kept. The sample CSVs are derived from them. Treat the
  sample as a fixture: its evidence cannot be independently verified.
- **Short gaps in daily Selic go unnoticed.** Without a business-day calendar, only gaps of more than
  5 days between rates are detected.
- **No methodologies in the sample.** The model supports them, but none were verified.
- **Catalog lists do not report truncation.** They return at most `limit` entries.
- **Observations are not batched across series.** Each `Series.observations` field makes one store call.
- **No query cost limits** beyond per-field `limit` arguments.
- **Resolver injection is minimal.** `ConstructorInjector` binds the two readers by type.
- **Late evidence is not supported.** Appending it to the current model can make a stale value current.
  An old edition without a proven date does the same. `LateEvidenceExperiment.kt` demonstrates both.

## Open questions

The approved [ingestion architecture](ingestion.md) answers the first and fourth. They stay listed until
it is implemented.

- **Can evidence be added to an existing revision?** Revisions are immutable, but better evidence found
  later would change `knownFrom`, and so past `asOf` answers. Nothing records when evidence was added.
- **What proves `VERSION_AVAILABILITY`?** The acceptable artifacts are not defined for any source.
- **What does IBGE's `modificacao` mean?** Until documented, table 1737 stays `UNVERIFIED`.
- **How are withdrawals detected?** A withdrawal is a new `MISSING` revision, but nothing yet decides
  whether a value absent from a response was withdrawn or simply not returned.
- **Should locators have a declared syntax?** They are plain strings today.
