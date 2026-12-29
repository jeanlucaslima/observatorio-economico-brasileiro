# Observatório Econômico do Brasil

An experimental, executable knowledge graph of Brazilian economic data, built on
[Viaduct](https://github.com/airbnb/viaduct). It runs locally and in-process: no server, database or
live connectors yet. The data is a small sample of Selic and IPCA captured on 2026-12-29.

## Run

Needs Java 21, which `mise install` provides.

```shell
./gradlew build
./gradlew -q run --args="'{ economy { exPostRealInterestRate(month: \"2026-11-01\") { realPercent } } }'"
```

## Structure

> Source-oriented ingestion, domain-oriented composition, unified execution.

| Project | Owns | May depend on |
|---|---|---|
| `knowledge` | Core model, `asOf` rules, storage interfaces | Nothing |
| `memory-store` | In-memory implementation and sample data | `knowledge` |
| `tenants/catalog` | Sources, datasets, indicators, series, observations, revisions | `knowledge` |
| `tenants/economy` | Economic concepts and derived values | Only the graph |
| root | Wiring and the command line | All of the above |

Future source services will own external contracts, retrieval, source-specific transformations and
provenance. Sources and tenants need not match one to one: Economy already combines BCB and IBGE.

## Rules

- **`asOf` means the close of that day in Brazil.** A revision counts from its publication date only
  with evidence that this exact version was public then. A source's modification date counts only if
  the dataset is documented to give it that meaning. Otherwise the revision counts from the day we
  first retrieved its value.
- **Every fact cites evidence**: which retrieved artifact establishes it, and where to look in it.
- **Revisions are immutable.** Record a new one when the value, kind or stage changes, including when
  a scheduled value is confirmed or a value is withdrawn.
- **Kind and stage are separate.** Kind is observed, scheduled, forecast, estimated or missing. Stage
  is provisional or final.
- **Geography uses public codes** (ISO 3166-1 or IBGE), never names.
