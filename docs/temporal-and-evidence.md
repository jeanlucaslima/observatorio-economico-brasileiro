# Temporal and evidence semantics

Implemented in `knowledge`, in `Temporal.kt` and `Observations.kt`. Every store must date revisions
with `dateRevision` and answer `asOf` as `observationAsOf` does.

## Dates

| Field | Question it answers | Can it set availability? |
|---|---|---|
| `period` | Which days does the value describe? | No |
| `publishedOn` | When did the source publish something for this period? | Only with `VERSION_AVAILABILITY` evidence |
| `sourceModifiedOn` | What modification date does the source report? | Only if the dataset is marked `REVISION_AVAILABILITY` |
| `retrievedAt` | When did we fetch the artifact? | Yes, as the fallback |
| `knownFrom` | From which day can we show this version was available? | It is the result |

A publication date for a period does not show which version was published. The value we hold may be a
later revision. So `knownFrom` uses the first rule that applies:

1. `PUBLISHED`: `publishedOn`, if evidence shows this exact version was public that day.
2. `SOURCE_MODIFIED`: `sourceModifiedOn`, if the dataset is documented to give it that meaning.
3. `RETRIEVED`: the day we first retrieved **the value**. Retrieving other evidence does not count.

## `asOf`

- It means the close of that day in `America/Sao_Paulo`. Omitting it returns everything known now.
- Revisions with a later `knownFrom` are removed first. The value, the history and every derived value
  come from what remains.
- Revisions are ordered by `knownFrom`, then retrieval time. Later ones never renumber earlier ones.
- An answer means "the latest version we can show was available", not "what the source displayed that
  day". Versions we never captured are invisible.
- A visible revision may cite evidence we retrieved after `asOf`. That shows how we know about it, and
  is not a leak of a later value.

## Evidence

Each item names one retrieval, one claim and an optional locator.

| Claim | Establishes | Required when |
|---|---|---|
| `OBSERVATION_VALUE` | The value, or that the source gave none | Always. Must come from the series' own dataset |
| `PUBLICATION_TIMING` | Something was published for the period on `publishedOn` | `publishedOn` is set, unless the next claim is present |
| `VERSION_AVAILABILITY` | This exact version was public on `publishedOn` | `knownFrom` should use `publishedOn` |
| `MODIFICATION_TIMING` | The source reports `sourceModifiedOn` | `sourceModifiedOn` is set |
| `METHODOLOGY` | This version used `methodologyId` | `methodologyId` is set |
| `POLICY_DECISION` | An authority's decision set the value | Optional. Never affects availability |

One artifact can support several claims, and one claim can cite several artifacts. Evidence other than
the value may come from any dataset. Locators are JSON Pointers for JSON, or URL fragments such as
`page=3` for other formats. The format is a convention and is not validated.

## Kind and stage

**Kind** is what sort of statement a value is: `OBSERVED`, `SCHEDULED`, `FORECAST`, `ESTIMATED` or
`MISSING`. **Stage** is whether it may be revised: `PROVISIONAL`, `FINAL` or `UNSPECIFIED`. They are
separate because an estimate can also be provisional.

BCB lists the Selic target up to the next Copom decision. Days after the retrieval are `SCHEDULED`.
Once a later retrieval confirms a day, that is a new `OBSERVED` revision, even with the same value.

## Rejected as contradictory

- A value that is absent without being `MISSING`, or the reverse.
- A recorded date or methodology without its evidence, or evidence without the date or methodology.
- Timing evidence retrieved before the date it is cited for. A release calendar fetched in advance is
  a plan, not proof of publication.
- A value retrieved before it was supposedly available.
- An `OBSERVED` value known before its period ended.
