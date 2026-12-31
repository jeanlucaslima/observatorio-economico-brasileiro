# Observatório Econômico do Brasil

An experimental, executable knowledge graph of Brazilian economic data, built on
[Viaduct](https://github.com/airbnb/viaduct). It runs locally. It ingests series from Brazilian public sources into
PostgreSQL, keeping every raw answer, and serves them to a browser workspace on the same machine.

## Run

Needs Java 21, which `mise install` provides.

Without a database, on a small built-in sample:

```shell
./gradlew installDist
alias observatorio=build/install/observatorio-economico-brasil/bin/observatorio-economico-brasil
observatorio sample '{ economy { exPostRealInterestRate(month: "2026-11-01") { realPercent } } }'
```

On real data, for development. A persistent installation uses the scripts in [deployment](docs/deployment.md) instead:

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

To explore the data in a browser, at http://127.0.0.1:8787, see [the research client](docs/research-client.md):

```shell
(cd web && npm ci && npm run build)
ops/serve.sh start                     # also: status, restart, stop
```

## Test

```shell
./gradlew build                            # everything that needs no database
./gradlew integrationTest                  # only the tests that need PostgreSQL
./gradlew --parallel fullTest              # both; run this before committing
```

The PostgreSQL tests need a database `observatorio_test`, as set up in [deployment](docs/deployment.md). Those of the
restricted role are skipped unless `OBSERVATORIO_TEST_RUNTIME_DATABASE_URL` names it.

## Documentation

- [Architecture and domain model](docs/architecture.md)
- [Temporal and evidence semantics](docs/temporal-and-evidence.md)
- [Decisions, limitations and open questions](docs/decisions.md)
- [Source services and publication policies](docs/sources-and-policies.md)
- [Ingestion architecture](docs/ingestion.md)
- [Research client](docs/research-client.md): the HTTP server and the browser workspace
- [Deployment on a dedicated Mac](docs/deployment.md): install, run, back up, restore
- [PostgreSQL on the development machine](docs/postgresql.md)
- [Source inventory and ingestion queue](docs/sources/README.md), and [the campaign](docs/sources/campaign.md)
- [Independent review](docs/reviews/2026-12-29-independent-review.md) and [its outcome](docs/reviews/2026-12-29-review-outcome.md)
- [Handoff for the next session](HANDOFF.md)
