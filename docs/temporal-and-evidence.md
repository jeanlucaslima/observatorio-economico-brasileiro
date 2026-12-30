# Temporal and evidence semantics

Implemented in `knowledge`: `Observations.kt`, `Log.kt`, `Temporal.kt` and `Chronology.kt`. Every store
must check new revisions with `dateRevision` and answer queries as `ObservationLog.observation` does.

## Two questions about the past

| Question | `asOf` | `recordedBy` |
|---|---|---|
| What was public on day D, judged by all we know now? | D | omitted |
| What did our system know at instant T? | omitted | T |
| Repeat an answer given at T about day D | D | T |

- `asOf` means the close of that day in `America/Sao_Paulo`.
- `recordedBy` first removes everything committed after T. The same rules then run on the rest.
- Recording time is the commit, not the retrieval. An artifact fetched in January but interpreted in
  February was not knowledge in January.
- Every answer returns the `recordedBy` it saw. A default `asOf` answer can improve as evidence arrives.
  One that also passes `recordedBy` never changes.

## The log

Entries are only ever added. Each belongs to one `Commit`, which records when and by which parser.

| Entry | Effect |
|---|---|
| `RevisionEntry` | A version of an observation, with a stable ID |
| `EvidenceEntry` | More evidence for an existing revision |
| `RetractionEntry` | Our recording was wrong. Hidden, except from an earlier `recordedBy` |
| `CheckEntry` | A distribution still served what it last served |
| `DatasetInterpretationEntry` | What a dataset's modification dates mean |

A change by the source is a revision. A correction of our reading is a retraction plus a replacement
that cites the original artifact, so it keeps the original date.

## Evidence

Each item names one retrieval, one claim and an optional locator. Dates belong to the evidence, so two
proofs can carry different days.

| Claim | Establishes | Also carries |
|---|---|---|
| `OBSERVATION_VALUE` | The distribution served this value, or none, when retrieved | |
| `PAST_EDITION_VALUE` | An old edition states this value. Needs `VERSION_AVAILABILITY` too | |
| `PUBLICATION_TIMING` | Something was published for the period that day | `date` |
| `VERSION_AVAILABILITY` | This exact version was public that day | `date` |
| `MODIFICATION_TIMING` | The source reports this modification date | `date` |
| `SUPERSEDES` | The source says this version replaced another | Revision ID |
| `METHODOLOGY` | This version used a methodology | Methodology ID |
| `POLICY_DECISION` | An authority's decision set the value. Never affects availability | |

A revision needs evidence for its value from its own dataset. Other evidence may come from any dataset.
Locators are JSON Pointers for JSON, or URL fragments such as `page=3`. They are not validated.

## Availability

`knownFrom` is the first day we can show a version was public. It is the **earliest** of:

- `PUBLISHED`: a `VERSION_AVAILABILITY` date.
- `SOURCE_MODIFIED`: a modification date, if the dataset is documented to give it that meaning.
- `RETRIEVED`: the day we first retrieved the value.

A publication date for the period alone does not count: the value we hold may be a later revision.
Because the earliest wins, new evidence never makes a version known later.

## Which version was current

This is an interpretation, computed on every read and never stored. One version follows another if:

1. The source says so (`SUPERSEDES`). This outranks the rest.
2. One distribution served the first and later the second, including through checks.
3. Every dated sighting of the first, up to `asOf`, precedes every one of the second.

Rules 2 and 3 have equal weight and can disagree. If B was released on 15 January but an API still
served A on the 20th, the API was late or the release was reverted. We cannot tell, so between the
20th and the API's switch to B the answer is `AMBIGUOUS`:

- `value` and `revision` are null, and the kind is `AMBIGUOUS`. `candidates` lists every contender.
- Derived values treat it as unavailable.
- No evidence is refused or hidden for contradicting an inferred order.

`currentBasis` says whether the answer is the only known version, authoritative, inferred or ambiguous.
Contenders with the same content are not ambiguous. An inferred answer means "the latest version we can
show", not "what the source displayed": versions we never captured are invisible.

`Revision.number` is a position in one answer and can shift. Cite `revisionId`.

## Kind, stage and missing values

**Kind** is what sort of statement a value is: `OBSERVED`, `SCHEDULED`, `FORECAST`, `ESTIMATED` or
`MISSING`. **Stage** is whether it may be revised: `PROVISIONAL`, `FINAL` or `UNSPECIFIED`. A `MISSING`
value has a reason: `NOT_STATED`, `UNAVAILABLE`, `SUPPRESSED` or `WITHDRAWN`.

BCB lists the Selic target up to the next Copom decision. Days after the retrieval are `SCHEDULED`.
Once a later retrieval confirms a day, that is a new `OBSERVED` revision, even with the same value.

## Rejected as impossible

- A value that is absent without being `MISSING`, or the reverse.
- Evidence retrieved before the date it claims. A release calendar is a plan, not proof.
- A new revision whose value was retrieved before every date it was supposedly public.
- An `OBSERVED` value public before its period ended.
