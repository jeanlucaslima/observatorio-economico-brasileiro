# Architecture and domain model

> Source-oriented ingestion, domain-oriented composition, unified execution.

Each command is one JVM process. `ingest` fetches from the sources into PostgreSQL, `query` answers one question
from it, and `serve` goes on answering over HTTP on the loopback address, for [the browser client](research-client.md). The in-memory sample remains for
tests and for trying the graph without a database.

```
command line / tests / HttpService ◀── browser (web)
        │ GraphQL, in-process
KnowledgeRuntime (Viaduct 3.0.0)
  ├── tenants/economy ──GraphQL──▶ tenants/catalog
  └── tenants/catalog ──▶ CatalogReader, ObservationReader   (knowledge)
                                   ▲
              PostgresKnowledgeStore or InMemoryKnowledgeStore
                                   ▲
Observatory ──▶ Ingestion ─────────┘      (ingestion: capture, classify, commit)
                  ├──▶ SgsService, SidraService               (connectors)
                  ├──▶ BoundedFetcher ──▶ HttpFetcher
                  └──▶ FileArtifactStore                      (artifact-store)
```

## Projects

| Project | Owns | Depends on |
|---|---|---|
| `knowledge` | Model, `asOf` and evidence rules, storage interfaces. Plain Kotlin. | Nothing |
| `source-api` | Source service contract, publication policies, and the assessment of what is missing | `knowledge` |
| `connectors` | `SgsService`, `SidraService`, and `Portfolio`: the series we ingest, one file per publisher (`BcbSgs.kt`, `IbgeSidra.kt`, `Archives.kt`). No I/O | `source-api`, Jackson |
| `ingestion` | The engine, the HTTP fetcher, storage interfaces for writing, the rules every store applies, and their contract tests | `source-api` |
| `memory-store` | `InMemoryKnowledgeStore`, `SampleKnowledge` | `ingestion` |
| `artifact-store` | `FileArtifactStore`: raw bytes by SHA-256 | `ingestion` |
| `postgres-store` | `PostgresKnowledgeStore` and its migrations | `ingestion` |
| `tenants/catalog` | The shared graph vocabulary, and the only access to storage | `knowledge`, Viaduct |
| `tenants/economy` | Economic concepts and derived values | Viaduct only |
| root | `Observatory`, `KnowledgeRuntime`, `SeriesFreshness`, `HttpService` with its limits, and `Main`; GraphQL, HTTP and killed-process tests | All of the above |
| `web` | The browser client, in TypeScript. Not a Gradle project | The GraphQL schema |

Tenants never depend on each other in Gradle. Viaduct merges their schemas, and Economy reads series
by running a GraphQL query (`ObservationsQuery`). It names its canonical series by internal ID in
`CanonicalSeries`.

## Storage

- **One contract.** `IngestionStoreContract` runs against every `IngestionStore`. Stores only select log
  entries. `PublicationBatch.validate` and the `knowledge` rules decide what they mean.
- **Commits.** A batch is one transaction. Writers lock the `log_head` row, so commit order is also
  visibility order. A repeated batch ID returns the first result, and an outdated `basedOn` is refused.
- **Append-only.** Triggers reject changes to log tables. This guards against mistakes, not against the
  owner of the tables.
- **Snapshots.** Each read is one repeatable-read transaction. Each opens a connection: no pool yet.
- **Migrations.** `postgres-store/src/main/resources/migrations`, run in order by the
  `migrate` command. Opening a store only verifies them, by checksum. Never edit one that has run. Add another and list it in `Migrations`.

## Domain model

| Concept | Meaning | Sample |
|---|---|---|
| Source | Organization that produces or publishes data | IBGE, BCB |
| Dataset | Collection published by one source, with its own release process and one or more distributions | SIDRA 1737, SGS |
| Indicator | What is measured, whoever republishes it | IPCA |
| Series | One indicator from one dataset, with fixed unit, frequency, transformation and dimensions | `ibge-sidra-1737-63` |
| Observation | A series' value for one reference period | November 2026 |
| Revision | One immutable version of an observation | 0.36, known from 2026-12-29 |
| Distribution | One way to access a dataset | SIDRA API |
| Retrieval | One fetched artifact, identified by content hash | One API response |
| Commit | One atomic addition to the log, with its time and parser version | The sample's single commit |
| Evidence | What one retrieval establishes about one revision | See [temporal and evidence semantics](temporal-and-evidence.md) |

- `Indicator.producer` and `Dataset.publisher` are separate because sources republish each other.
- A different unit, frequency, transformation or dimension makes a new series. A different value,
  kind or stage for the same period makes a new revision.
- Datasets, indicators, series, units and dimensions are data, so adding them needs no schema change.
- Geography uses ISO 3166-1 alpha-2, IBGE state or IBGE municipality codes. `Dimension` enforces this.
- Observations, revisions and evidence have no global ID. They are reached through their series.

## Bulk observations

`Series.observations` returns columns, with these guarantees:

- **Alignment:** every column has `count` entries, and entry *i* of each describes the same period.
- **Ordering:** periods are distinct and ascending.
- **Truncation:** `truncated` is true exactly when matches were left out. The rows returned are the earliest
  matches, or the latest if `last` was given.

`ObservationPage` enforces the ordering, and `SeriesObservationsResolver` builds every column from the
same rows.

## Ex post real interest rate

`economy.exPostRealInterestRate` compounds the effective daily Selic over the 12 months ending with
the given month and divides by 12-month IPCA. It returns a reason instead of a number when an input is
unavailable, incomplete or not observed. `knownFrom` is the latest `knownFrom` among its inputs.
