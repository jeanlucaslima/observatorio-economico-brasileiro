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
npm run build      # writes dist/, which the Observatório server serves, and build/notices.txt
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

A line between two values looks like the less certain of the two. When values are too close together to mark
each one, every stretch of provisional, estimated, forecast or scheduled values still gets a mark of its own.

A saved range is clipped to the data for the chart, the date fields and the table alike. A range that misses
the data entirely shows everything, with a notice.

## What shares a scale

Series share a scale only if their units are equal, and the unit includes what a change is measured against:
"Percent, change over 12 months" and "Percent, change on the previous period (monthly)" are two scales, as are
changes since two different dates. Changes and rebased series share a scale if they were given the same
reference date, even if one has months and the other days; the list names the period each one uses. Where a unit
leaves open whether two indicators are comparable, the axis says so.

Series are numbered in the list, the legends, the tooltip and at the ends of their lines, because colours repeat
beyond eight series.

The library scrolls no further than its last point with data. The hidden series that spans the calendar therefore
has one value, on the last day, so that periods without a value at the end can be reached.

The range buttons count back from today, or from the last recorded period if that is earlier, and keep forecast
and scheduled periods in view to the right.

## How gaps are drawn

- The line breaks where the source reports a period without a value and where a period is absent. Marks at
  the foot of the pane tell the reasons apart. Nothing is filled or interpolated.
- Business-day series break after more than seven days without a value. We hold no holiday calendar, so
  shorter silences cannot be told from holidays.
- Business-day series compare a day with the last recorded day on or before the same date a year earlier, at most
  7 days back. A day without such a base breaks the line.
- A stretch with no record at all is shaded and named, and counted in the inspector.
- Irregular series are points without a line.
- "Connect across gaps" adds dotted lines, and says so above the chart.

## Adjustments

Before its calculation a series can be put at the prices of the last month we hold the IPCA index for
(`src/domain/adjust.ts`), then summed over 12 months or 4 quarters, so "adjusted, summed, % change on a year earlier"
is the real growth of the yearly total. The index is `ibge-sidra-1737-2266`, loaded under the same dates as the series;
quarters and years use the mean of their months. A period that lacks any value or index month gets no value. The
adjustment is refused for amounts whose names say they are already real, and nothing we hold tells flows from stocks,
so the label says that sums are for flows. Adjusted and summed values never share a scale with others, nor do
changes calculated from them.

## Values

Answers carry decimals as JSON numbers. `src/api/json.ts` keeps the digits as sent for the tables, the
inspector and the CSV file. Floating point is used only for drawing and for calculations, whose results are always
labelled as calculated. A result takes the kind and stage of its least certain input. The tooltip, the series list
and the search shorten long decimals.

The CSV file has the recorded values, the calculation with its formula and reference, and the dates the values were
asked for (`as_of` is empty for the latest). `known_from_usually_our_retrieval_date` is not a publication date
unless the inspector says so for that value.

`scripts/notices.mjs` collects the licences of all packages from `node_modules` and puts `NOTICE.txt` before them.
