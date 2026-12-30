# Observatório Econômico do Brasil

An experimental, executable knowledge graph of Brazilian economic data, built on
[Viaduct](https://github.com/airbnb/viaduct). It runs locally and in-process: no server or live
connectors yet. The data is a small sample of Selic and IPCA captured on 2026-12-29.

## Run

Needs Java 21, which `mise install` provides. The tests also need PostgreSQL: see the
[handoff](HANDOFF.md#postgresql).

```shell
./gradlew build
./gradlew -q run --args="'{ economy { exPostRealInterestRate(month: \"2026-11-01\") { realPercent } } }'"
```

## Documentation

- [Architecture and domain model](docs/architecture.md)
- [Temporal and evidence semantics](docs/temporal-and-evidence.md)
- [Decisions, limitations and open questions](docs/decisions.md)
- [Ingestion architecture](docs/ingestion.md)
- [Handoff for the next session](HANDOFF.md)
