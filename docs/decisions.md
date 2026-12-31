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
| Two time parameters, `asOf` and `recordedBy` | Late evidence improves history without breaking reproducibility |
| Conflicting evidence is kept, and an unsettled order is reported as ambiguous | A contradiction may reflect a late or stale distribution. Neither evidence nor certainty may be invented or lost |
| `AMBIGUOUS` appears as a kind in the graph, never in storage | Consumers that accept only `OBSERVED` values stay safe without changes |
| The earliest proven date sets availability | More evidence must never make a version known later. This replaced a fixed order of precedence |
| PostgreSQL through plain JDBC and a small migration runner | No framework is needed for one schema and few queries |
| A dedicated `observatorio` role | Least privilege. A bug cannot reach the server's other databases |
| A restricted runtime role, granted by `migrate` | The application cannot alter the log or remove its triggers. A new table without a rule stops the migration |
| Deployment is shell scripts, `launchd` and Homebrew's PostgreSQL | One machine, one user. Nothing else is needed yet. Postgres.app needs a login and asks about each program |
| Each machine fetches its own data | Evidence says when *this* installation saw a value. Backups move between machines, live databases do not |
| `asOf` rules run in Kotlin, not SQL | One implementation for every store. SQL can narrow the rows later if it gets slow |
| An expected publication is an interval with a basis, or explicitly unknown | A single date would hide uncertainty and invite treating a plan as a fact |
| `DELAYED` needs a look after the expected window closed | We cannot call a source late without having looked |
| PostgreSQL tests run in `fullTest`, not `build` | Everyday builds need no database |
| Strict availability | Missing history is safer than false history |
| Revisions cite evidence, not one retrieval | A value and its dates can come from different artifacts |
| Kind and stage are separate fields | A value can be both estimated and provisional |
| Columns for bulk observations | In an early rough test, 100,000 points took about 0.1 s as columns and 0.6 s as objects |
| IBGE table 1737 is the primary IPCA source | IBGE produces it. BCB's copy (SGS 433) is reserved for cross-validation |
| Real rate uses effective Selic, not the target | It measures what was earned over the same 12 months as inflation |
| Ingestion is a separate command in this codebase | A failed backfill cannot affect queries |
| Values are compared with what the same distribution last served | The version in force is an interpretation, and can be ambiguous |
| One writer at a time, by a PostgreSQL advisory lock | Simpler than reconciling concurrent runs. The lock dies with the process |
| Windows to ingest are explicit. `assess()` only reports | Learn how real sources behave before letting it decide |
| Commit times are whole milliseconds | The graph shows no more, so a finer `recordedBy` could not be given back. Found with real data |
| Bank holidays are computed from the law, and trusted from 2017 | They match every day the Selic was published from 2017 to 2026 |
| HTTP comes from the JDK's own server, on 127.0.0.1 only | One local user, and no new dependency |
| What an operation may cost is judged from its text, before it runs | Viaduct offers no such limit. Time and size limits stop what the estimate misses |
| Search folds accents with `translate` in SQL, by the same table as in Kotlin | The role may not create extensions or indexes, and a scan takes about 150 ms |
| A revision's origin is told from the bytes and the parser version | It separates our new readings from the publisher's changes, and says when neither is shown |
| The chart has one point for every calendar day | The library spaces points evenly, whatever time lies between them |
| Display calculations happen in the browser and are never stored | They are views, not observations |
| Derived observations are allowed, and always distinguishable from stated ones (owner, 2026-12-30) | Sums over institutions or airlines are useful, but only with their recipe, inputs, scope and completeness. [Proposed rules](proposals/derived-observations.md), not built |
| Bulletins and register reconstructions of the Mapa de Empresas are separate series (owner, 2026-12-30) | One is what was published, the other is today's register sorted by date |
| Nothing read from the CAGED or Mapa files is published outside (owner, 2026-12-30) | Their terms are not settled. Keeping the files and reading facts from them is allowed |
| The 32 MiB limit in memory stays. Larger files need streaming and a limit per source (owner, 2026-12-30) | A higher limit for all would let any source exhaust memory. [Proposal](proposals/large-artifacts.md), not built |
| Focus: the period is the survey date, the target year is a dimension (built 2026-12-31, for the owner to confirm) | A median is a fact about the day of the survey, so what was expected at any date can be read back |
| The report on the economy stays out of the repository (2026-12-31) | It quotes sources whose terms are not confirmed, and the repository is public |
| Deferred: MCP, agents, `Place` | Not needed yet |

## Known limitations

- **No history of what was known.** Values go back to 1979, but all are known only from the day we first
  fetched them, 2026-12-29 at the earliest, so earlier `asOf` queries return nothing. Revision behaviour is tested with synthetic dates.
- **Raw sample responses are not in the repository.** Retrievals record their hashes, but the
  artifacts that locators point into were not kept. The sample CSVs are derived from them. Treat the
  sample as a fixture: its evidence cannot be independently verified.
- **Short gaps in daily Selic go unnoticed.** Without a business-day calendar, only gaps of more than
  5 days between rates are detected.
- **No methodologies in the sample.** The model supports them, but none were verified.
- **Plain catalog lists do not report truncation.** They return at most `limit` entries. `search` and the other
  pages say how many there are in all.
- **Observations are not batched across series.** Each `Series.observations` field makes one store call.
- **Query cost is limited only over HTTP.** The `query` command has just the per-field `limit` arguments.
- **Resolver injection is minimal.** `ConstructorInjector` binds the readers by type.

## Open questions

- **What proves `VERSION_AVAILABILITY`?** The acceptable artifacts are not defined for any source.
- **What does IBGE's `modificacao` mean?** Until documented, table 1737 stays `UNVERIFIED`.
- **How are holiday lists and release calendars kept current?** `BankHolidays` ends in 2027 and must be edited
  if the law changes. There is no release calendar: publication delays are our estimates.
- **Should locators have a declared syntax?** They are plain strings today.
