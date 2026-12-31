# Research

- [What the project set out to do, and what it can do](goals-and-capabilities.md)
- [What the research could not answer](data-gaps.md)
- The report on the economy of December 2026 is **not** in the repository. It is at `data/reports/2026-12-brazil.md` on the machine that made it,
  because it quotes sources whose reuse terms are not confirmed and this repository is public.

## Repeating the report's tables

`research/brazil.py` calculates every table from the GraphQL server, with nothing but Python's standard library:

```shell
OBSERVATORIO_GRAPHQL=http://127.0.0.1:8787/graphql python3 research/brazil.py > data/reports/tables.md
```

Its first line prints a `recordedBy`. Give it back as an argument to get the same tables later, whatever has been ingested since. It needs the
Focus, hiring and disposable income series, which are read on request.

[`research/graph.py`](../../research/graph.py) is the toolkit under it: `fetch` reads series, and a `Line` can be summed over 12 months, deflated,
compared with a year earlier, or divided by another. A missing month gives no result, never a guess. What it calculates is ours and is never
written to the database.

## Rules the report follows

- A figure of a publisher and a calculation of ours are told apart.
- A correlation is reported with the number of pairs and never called a cause.
- Before a movement is read as economics, look for a change in the rules, the coverage or the calendar.
- No single score.

The same comparisons can be opened in the browser as workspaces, from "Income, debt service and spending" to "External accounts".
