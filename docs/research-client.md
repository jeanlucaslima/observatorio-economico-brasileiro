# Research client

A browser workspace over the graph: search, chart, compare, calculate, and see where each value came from. It
runs on this machine only, and it only reads.

```
browser ──▶ http://127.0.0.1:8787 ──▶ HttpService ──▶ KnowledgeRuntime (Viaduct) ──▶ PostgreSQL, read-only sessions
              /            the client, from web/dist
              /playground  GraphQL playground, with example operations
              /graphql     POST { query, variables?, operationName? }
              /health
```

## Run

Needs Java 21 (`JAVA_HOME`) and Node, and the database that [deployment](deployment.md) sets up.

```shell
./gradlew installDist
(cd web && npm_config_cache=$PWD/../data/npm-cache npm ci && npm run build)

ops/serve.sh start      # also: status, restart, stop
```

The script keeps its process number, log and temporary files in `data/server/`, and tells the JVM to write nowhere
else. `PORT`, `HEAP`, `WEB` and `OBSERVATORIO_DATABASE_URL` change its defaults. Nothing starts it again after
a reboot or a crash. Stop the server before running `installDist`, which replaces the files it runs from.

To work on the client, with the server running:

```shell
cd web
npm run dev             # http://127.0.0.1:5173, passing /graphql on to port 8787
npm test
npm run build           # the running server serves the new files at once
```

Amounts in reais can be adjusted for inflation (IPCA), and monthly or quarterly flows summed over a year, before any
other calculation. Both happen in the browser and are always labelled as calculated: the server stores none of it.

[web/README.md](../web/README.md) says how the client is laid out, and how it draws time, gaps and uncertain values.

## What the server refuses

| Limit | Value | Answer |
|---|---|---|
| Listening address | 127.0.0.1, not configurable | |
| `Host` and `Origin` | Loopback names only, so a web page elsewhere cannot use it | 403 |
| Request body | 256 KiB, sent within 10 s | 413 |
| Estimated cost, nesting, fields, aliases | See `QueryLimits` | `QUERY_TOO_COMPLEX` |
| Answer | 32 MiB of JSON | `QUERY_TOO_COMPLEX` |
| Execution | 15 s, and 10 s for one SQL statement | `TIMEOUT` |
| At once | 8 operations, within a common cost budget; 16 more wait up to 5 s | 503 |

Twelve complete daily histories of 10,000 periods fit in one operation. Errors never show classes, SQL or paths.
Unexpected ones carry an ID that is also in the server's log.

The sessions are read-only by a setting, not by a privilege: the role itself may write, because ingestion uses it.

## Limits

- **No vintages before 2026-12-30.** That is when the first commit was made, so an earlier `asOf` finds nothing. The client says
  so instead of showing an empty chart. Retrieval dates are never shown as publication dates.
- **Search is a scan.** It folds case and accents on every request, in about 150 ms for 14,000 series. An index
  would need an extension or a migration. Synonyms, and the series to put first
  for words like "juros", are short fixed lists in `Search.kt`.
- **Freshness is only as good as the calendars.** It uses the rules of `report`, and answers `UNKNOWN`, with the reason, where
  they cannot tell.
- **Cost is estimated from the text of an operation.** The time and answer limits stop what the estimate misses.
- **No connection pool.** Each read opens a connection. At most 16 run at once.
- **Daily periods at the shortest.** The client refuses sub-daily series. The catalog has none.
