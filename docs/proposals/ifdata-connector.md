# Proposal: a connector for IF.data

**Built on 2026-12-31**, for eight figures of 87 institutions of segments S1 to S3 from 2025 on, with an `Institution` entity (migration V005). This is kept for its reasons. All 688 values of 2026 Q3 equal the page's CSV. Paths, files and reader facts are in [acquired files](../sources/acquired-files.md#bcb-ifdata).
Checked on the files of 2026-09.

## Who an observation is about

A figure belongs to an **entity within a consolidation scope**, not to a bank's name. Three registers give three scopes:

| Register | Scope | Entities | Identifier (`c0`) |
|---|---|---|---|
| `1009` | Prudential conglomerates and independent institutions | 1,388 | Own code. Itaú: `1000080099`, whose conglomerate code (`c15`) is `C0080099` |
| `1005` | Financial conglomerates and independent institutions | 1,463 | Own code. Itaú: `10069`, conglomerate code (`c14`) `C0010069` |
| `1006` | Individual institutions | 1,612 | The first eight digits of the CNPJ, without leading zeros. Banco do Brasil is `0` |

- **Key:** register, then BCB's code, kept as text exactly as given. Never the name: names change and repeat across scopes.
- **As dimensions of a series:** `institution` with one scheme per register (`bcb-ifdata-prudential`, `bcb-ifdata-financial`,
  `bcb-ifdata-individual`), so that the same bank in two scopes is two series and can never be added together by accident.
- **Links** (an institution's conglomerates, `c14` and `c15`; its eight CNPJ digits, `c33`) change over time. They belong to a quarter's register, not
  to the series. The model has nowhere to keep them yet: an `Institution` entity with dated memberships is the owner's to approve.
- A merger or a new conglomerate code ends one series and starts another. No splicing.
- **Unresolved:** about 2,000 entities in `dados` are in no register. Most codes start with `110` or `130` (611 each), and some of these end in the
  number of a known conglomerate (`1300080099`). They may be other scopes of it. Do not ingest them until BCB says what they are; count them in a finding.

## What to read first

| Choice | Proposal | Why |
|---|---|---|
| Report | Resumo, register `1009` | The most used, and checked against the page's own CSV |
| Columns | Total assets, credit, securities, liabilities, funding, equity, net income, regulatory capital, Basel ratio, fixed-asset ratio | Each is found by its `lid` in the `info` file of the same quarter, never by position |
| Institutions | Those in segments S1 and S2 first, on request for the others | 1,388 × 10 series would double the catalogue |
| History | From 2025-03, then backwards one regime at a time | Accounts change in January 2025, and the prudential register starts later than 2000 |

Values are in R$ in the files, though the page shows thousands. "NI" is `MISSING`, not zero. Net income's accumulation period must be read from the
column's description before its frequency and transformation are fixed.

## Requests and revisions

One list, then per quarter the register, `info` and one or two `dados` files: 4 to 5 requests, at most 16.3 MB each, within today's limit. The nightly plan has room
for one more request, so this runs **on request** or once a quarter. The last four quarters are republished each December, so they are read again then.

## Totals

BCB states none. A system or segment total would be a **derived observation**: see [the rules](derived-observations.md).

## Acceptance

The CSV kept in `bcb-ifdata-page-exports` is the independent check: every institution row equal, and no total ingested from it. Also: each entity in
`dados` is in the register or counted; no code in two schemes becomes one series; a body that is not JSON is refused, since a wrong path answers 200.
