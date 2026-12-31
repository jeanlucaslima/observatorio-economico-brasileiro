# Proposal: derived observations

The owner approved the direction on 2026-12-30. **Built on 2026-12-31** for the totals by segment of IF.data (`observatorio-ifdata-*`, migration V006). This is kept for its reasons. What was built differs in two ways:
a derived value is known from the day we calculated it, and one method, for segment S3, accepts missing institutions if 90% are there and names those left out.

A derived observation is a value that **we** calculated from stored observations. A publisher-stated one is read from an artifact. Nobody may mistake one for the other.

| Rule | Proposal |
|---|---|
| Marked where it is read | A field on the series: `STATED` or `DERIVED`. The graph, the client, exports and citations show it. Not a new `ValueKind`: a derived value can still be estimated or provisional |
| Producer | The Observatório is the producer of the indicator. The publisher stays the source of the inputs only |
| Separate series | Never in the same series as a stated value, even if they agree. If the publisher later states the figure, both stay, and a check compares them |
| Transformation | A named, versioned recipe: operation, input series or selection, and version. A changed recipe is a new version with new revisions |
| Provenance | Each value cites the exact input **revisions**, not only the series. An input revised later makes the derived value due again |
| Consolidation scope | Stated in the recipe and the title: for example "prudential conglomerates and independent institutions". Inputs from two scopes are refused, since they count the same bank twice |
| Completeness | Each value keeps the inputs expected, present and missing. By default one missing input means no value. A recipe may allow gaps only with a stated rule, and the value then shows its coverage |
| Not additive | Ratios, averages, medians and opening times are never summed or averaged without their weights |
| Time | Known from the day its last input was known. `asOf` must give the value computable from what was known then |

**First uses:** IF.data totals by segment, `Anac.kt` and `TreasuryTransfers.kt`. The two connectors, merged but switched off, predate these rules: they store sums as ordinary
observations and must be reworked, not merged as they are.

**Questions for the owner:** is a missing input always fatal? For IF.data, do institutions that did not report count as missing or as outside the total?
