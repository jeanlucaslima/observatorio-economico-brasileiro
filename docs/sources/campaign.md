# The overnight campaign

How to work through the [queue](README.md), and when to call it done. **Not started.** The rules are the owner's.
The limits marked "proposed" come from the source research and still need the owner's yes.

## Before it starts

1. The two-series experiment has passed on the machine that will run the campaign, with separate database roles.
2. A backup has been restored and verified there.
3. The four SGS and SIDRA extensions of wave 1 are built, tested and reviewed. Without them only SGS 1, 11 and
   13982, SIDRA 1737 and national SIDRA 2296 can be ingested correctly.

## How it runs

Two queues, kept apart, so that a difficult connector never holds back one that works:

- **Discovery and connectors:** work done with the agent, reviewed and committed.
- **Ingestion and backfill:** whatever connectors work, run by `ops/ingest.sh`.

For each package:

1. Verify the source and how to reach it. The inventory is evidence from one day, not a guarantee.
2. Identify units, frequency, coverage and dimensions.
3. Fetch a small sample, validate it, and record it as a test fixture.
4. If it is straightforward, implement or configure it, then ingest.
5. If not, write down what blocks it and move to the next one. Return to it only after the other eligible work.

| Limit | Today, in code | Proposed for the campaign |
|---|---|---|
| Length of a run | 2 hours | 8 hours, no new group in the last 15 minutes |
| Requests in a run | 500 | To be set from the size of the queue |
| Requests at once | 1 | 1 per host, at most 4 hosts |
| Pause per host | 1 s | At least 1 s. `Retry-After` always wins |
| Attempts | 3, for connection errors, 408, 425, 429 and 5xx | The same, and none for certificate errors |
| Size of an answer | 32 MB | The same |
| Disk | No limit | 5 GB in total |
| Time on one connector problem | | 45 minutes |

The run ends when nothing eligible is left or the budget is used up.

## Rules

- A failed request says nothing about the economy. It is never recorded as missing data.
- A package is complete only when every planned period is recorded or has a stated reason. Otherwise it is partial.
- Never bypass a CAPTCHA, a login, a block on scripts or a source's terms. Never turn off certificate checks.
- Prefer, in order: documented APIs, structured downloads, catalogs, spreadsheets and reports, a person at a browser.
- The runtime never needs a browser. What a person downloads is recorded with page, file name, time, person and
  SHA-256, and then follows the normal path. A screenshot is never an observation.
- Do not join series across changes of method, and do not invent past publication dates.
- A series republished by someone else is a cross-check, not a second witness.
- Proceedings, companies and declarations of bankruptcy are different counts. So are asking rents and contract rents.

## Where history starts

| Subject | From |
|---|---|
| Daily financial series | 2000. USD/BRL from July 1994 |
| Monthly credit, inflation, fiscal | As far back as it is comparable |
| Labour | 2012. Novo CAGED from 2020 |
| GDP | 1996 |
| Focus | 2020 |
| Energy | Daily from 2015, hourly from 2024 |
| Trade | 2000, aggregated first |
| Weather, courts, company filings | Small representative samples |

## Accepted when

**Each run**
- It ends inside its budget, and `report` accounts for every requested window.
- Running it again adds checks only: no revisions, unless the source changed something.
- Killed at any point, the next run ends with the same history.
- `verify` finds every artifact intact, and a query leads from a value to its artifact.
- Anything quarantined or missing has been looked at by a person.

**The campaign**, by packages complete or partial with a stated reason: at least the 8 of the minimum, aiming for 22,
at best 31. See [expected coverage](README.md#expected-coverage).

**The data** should let an agent investigate, with its limits stated:

- Are household debt and delinquency getting worse relative to income?
- Are insolvencies rising relative to active companies?
- Does spending growth add tax pressure, and do revenues grow from activity, prices or policy?
- Do rents and housing costs outgrow labour income?
- Is deterioration national, or concentrated in some states or sectors?
- Do energy, transport and trade agree with the official activity statistics?
- Are market forecasts consistently too high or too low?

There is deliberately no single crisis score.
