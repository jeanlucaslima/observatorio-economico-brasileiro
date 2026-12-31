# What the project set out to do, and what it can do

As of 31 December 2026, checked against the database and the graph rather than earlier reports. The goals are those of
[HANDOFF.md](../../HANDOFF.md): examine claims about the economy through many independent signals, each traceable to the bytes a source served
and to when we saw them, without a single score.

"Research copy" is the isolated copy described in the handoff. What is only there is not in the operational database yet.

| Goal | Today | What is missing |
|---|---|---|
| Trace every value to its source | Works for every series: value, artifact, hash, time | Nothing essential |
| Repeat an answer exactly | Works with `recordedBy`. The report's tables depend on it | |
| Know what was known at the time (vintages) | Only from 29 December 2026 on | Past editions. 86 Treasury bulletins are kept, unread. No real-time analysis of revisions is possible yet |
| Is the economy growing, and where? | Answered nationally: accounts, IBC-Br, industry, trade, services, by quarter or month | States: activity indices for 13 states, yearly accounts end in 2023 |
| Are households in trouble? | Answered: debt, service, rates, arrears by kind of loan and by state. In the research copy also disposable income | Distribution: nothing by income bracket. Arrears are not comparable across January 2025 |
| Are prices eating wages? | Answered: IPCA, INPC, by group and income bracket; real earnings | Metropolitan regions |
| Is the government under pressure? | Answered for the Union and the public sector as a whole | States only once a year, except in the research copy (see the [research notes](README.md)) |
| Is work holding up? | Answered: household survey, formal stocks by sector. In the research copy also hirings and separations | Formal jobs by state |
| Are companies failing? | **Not answered.** Six months of openings and closures, arrears by company size | Insolvency has no usable public source. See [gaps](data-gaps.md) |
| Do physical indicators agree with the accounts? | Answered: electricity, fuels, trade by weight, industry, energy load | Freight, ports, air traffic |
| Is the country exposed abroad? | Answered: balance of payments, reserves, external debt, exchange rates | |
| What do people expect, and how wrong are they? | In the research copy only | |
| Are banks sound? | System ratios. In the research copy, 87 institutions and totals by segment | Arrears by institution |
| Compare across units, frequencies and prices | Script [`research/graph.py`](../../research/graph.py) and, in the client, prices of one month and 12-month sums | The client cannot divide one series by another |

## What the graph alone cannot do

- It answers series by series. Ratios, sums over states and deflation happen in the client or in a script, and are ours.
- Search finds series well by name, but nothing says "these measure the same thing" or "do not compare these".
- Nothing marks a break in a series. The arrears of January 2025 look like any other month: the knowledge is in the report, not in the data.
