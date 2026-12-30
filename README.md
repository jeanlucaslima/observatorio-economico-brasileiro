# Observatório Econômico do Brasil

An experimental, executable knowledge graph of Brazilian economic data, built on
[Viaduct](https://github.com/airbnb/viaduct). It runs locally and in-process: no server or live
connectors yet. The data is a small sample of Selic and IPCA captured on 2026-12-29.

## Run

Needs Java 21, which `mise install` provides.

```shell
./gradlew build
./gradlew -q run --args="'{ economy { exPostRealInterestRate(month: \"2026-11-01\") { realPercent } } }'"
```

## Test

```shell
./gradlew build                            # everything that needs no database
./gradlew :postgres-store:integrationTest  # only the PostgreSQL tests
./gradlew fullTest                         # both; run this before committing
```

The PostgreSQL tests need the [local setup](docs/postgresql.md).

## Documentation

- [Architecture and domain model](docs/architecture.md)
- [Temporal and evidence semantics](docs/temporal-and-evidence.md)
- [Decisions, limitations and open questions](docs/decisions.md)
- [Source services and publication policies](docs/sources-and-policies.md)
- [Ingestion architecture](docs/ingestion.md)
- [Local PostgreSQL setup and rollback](docs/postgresql.md)
- [Handoff for the next session](HANDOFF.md)
