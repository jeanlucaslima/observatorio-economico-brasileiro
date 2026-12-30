# Outcome of the independent review

What was decided after the [review of 2026-12-29](2026-12-29-independent-review.md), and what became of its points.
The owner approved these decisions the same evening, before the supervised experiment.

## Decisions

| Subject | Decision |
|---|---|
| Order of work | A thin slice of two real series first, then the rest of the engine as real data demands |
| HTTP status and headers | Recorded on every retrieval. Each request says which statuses are answers |
| Past editions | Deferred. The types stay, nothing more is built on them until a source needs them |
| Concurrent runs | One writer, by an advisory lock, instead of reclassifying |
| Late groups | Set aside whole, with a finding. Evidence and artifacts are kept |
| Failing groups | Always concluded, so none can block its distribution |
| What to fetch | Explicit windows. `assess()` only reports |
| Role split | Not needed for the experiment. Mandatory for the persistent deployment |

## Where we did not follow the review

| The review said | We did | Why |
|---|---|---|
| Publish whatever is readable in a damaged answer | Publish nothing from it | A number cut short can look valid |
| Test three interruption points | Those three with real processes, and every write in the in-memory store | It is cheap there |
| About 16 series in the first night | Two, supervised | Prove the path before widening it |

## Its critical issues

| # | Issue | Now |
|---|---|---|
| C1 | No executable path | Fixed |
| C2 | 404 means "empty" at BCB | Fixed |
| C3 | A poison group blocks its distribution | Fixed |
| C4 | A late artifact reverses history | Fixed, by setting the group aside |
| C5 | Daily series are never requested without a holiday list | Partly. `BankHolidays` covers 2017 to 2027. Fetching does not depend on it |
| C6 | Rolling quarters cannot be expressed | **Open.** They are refused, not misread |
| C7 | A value before its period ends is rejected | Such a value is quarantined and does not stop the batch |
| C8 | Logs are discarded | Fixed: JSON lines and `report`. Library logs are still off (`slf4j-nop`) |
| C9 | No resource bounds | Fixed: `FetchLimits` and `HttpFetcher` |

## Its points that stay open

- `Check` is the weakest abstraction in the model: its meaning depends on the log when it was written.
- A dataset has one meaning for its modification dates. SIDRA 1737 would need one per range of periods.
- Checks grow with every run, and reading a series grows with them. Watch it, do not optimize yet.
- The temporal log is proven for scalar time series only. That is no evidence for UrbanMesh's places,
  networks or registries. One variable over all municipalities would be 5,570 series.
- One derived metric and no server: the "semantic layer for agents" is still a claim.
- Revisions need weeks of runs across real releases. One night cannot test them.
