# Observatório Econômico do Brasil

An experimental, executable knowledge graph of Brazilian economic data, built on
[Viaduct](https://github.com/airbnb/viaduct). It runs locally and in-process, without a server. It ingests
the daily Selic from Banco Central and 12-month IPCA from IBGE into PostgreSQL, keeping every raw answer.

## Run

Needs Java 21, which `mise install` provides.

Without a database, on a small built-in sample:

```shell
./gradlew installDist
alias observatorio=build/install/observatorio-economico-brasil/bin/observatorio-economico-brasil
observatorio sample '{ economy { exPostRealInterestRate(month: "2026-11-01") { realPercent } } }'
```

On real data, after the [PostgreSQL setup](docs/postgresql.md):

```shell
export OBSERVATORIO_DATABASE_URL='jdbc:postgresql://localhost:5432/observatorio_dev?user=observatorio'
export OBSERVATORIO_HOME="$PWD/data"   # artifacts and logs
observatorio migrate
observatorio ingest                    # everything up to today, or: ingest bcb-sgs-11 --from 2026-12-01
observatorio report
observatorio verify                    # hashes every stored artifact again
observatorio query '{ economy { exPostRealInterestRate(month: "2003-05-01") { realPercent } } }'
```

It is safe to stop `ingest` at any moment and to run it again.

## Test

```shell
./gradlew build                            # everything that needs no database
./gradlew integrationTest                  # only the tests that need PostgreSQL
./gradlew --parallel fullTest              # both; run this before committing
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
