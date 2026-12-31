# Observatório research client

A browser workspace for the series in the catalog: search, compare on one time axis, calculate, and
inspect where each value came from. `/playground` is a GraphQL playground with example operations.

## Commands

Run in this directory, with the npm cache kept inside the repository:

```sh
export npm_config_cache=$PWD/../data/npm-cache
npm ci
npm run dev        # http://127.0.0.1:5173, passes /graphql on to the server at 127.0.0.1:8787
npm test           # unit tests; also checks every operation against ../tenants/*/…/*.graphqls
npm run typecheck
npm run build      # writes dist/, which the Observatório server serves
```

## Code

- `src/domain`: calendar, decimals, units, calculations, gaps, pane layout, saved workspace. Pure
  functions, no React and no chart.
- `src/api`: the GraphQL operations and the reading of their answers.
- `src/chart`: the time axis, the drawing, and `HistoryChart`, which owns Lightweight Charts.
- `src/app`: loading, saved state, and series with their calculation applied.
- `src/ui`: the components. `src/workflows`: the example workspaces. `src/playground`: GraphiQL.

## How time is drawn

Lightweight Charts gives every known time the same width, whatever lies between two of them. The chart
therefore holds one empty point for every calendar day from the first period to the last, so equal time
always takes equal width, whatever frequencies are mixed.

A value is drawn at the first day of its period. The crosshair is on a day; each series shows the value of
the period containing that day, with the name of that period, and underlines its whole length. "Steps" draws
every value across its whole period. Tooltips, tables and calculations never use a neighbouring period.

## How gaps are drawn

- The line breaks where the source reports a period without a value and where a period is absent. Marks at
  the foot of the pane tell the reasons apart. Nothing is filled or interpolated.
- Business-day series break after more than seven days without a value. We hold no holiday calendar, so
  shorter silences cannot be told from holidays.
- Irregular series are points without a line.
- "Connect across gaps" adds dotted lines, and says so above the chart.

## Values

Answers carry decimals as JSON numbers. `src/api/json.ts` keeps the digits as sent for the tables, the
inspector and the CSV file. Floating point is used only for drawing and for calculations, whose results are always
labelled as calculated. A result takes the kind and stage of its least certain input.

Third-party notices are in `NOTICE.txt`.
