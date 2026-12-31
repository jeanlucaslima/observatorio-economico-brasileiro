# Source services and publication policies

Implemented in `source-api`, with statuses in `knowledge/Coverage.kt`. Nothing here does I/O, reads a
clock or keeps state. The real sources are in `connectors`; the synthetic ones are test fixtures.

## Source service

| Function | Returns |
|---|---|
| `datasets` | Descriptors: which datasets, distributions and series it serves, and how they behave |
| `plan(need)` | Groups of requests that would fetch a missing window |
| `followUps(artifact)` | More requests that an answer reveals, such as the next page |
| `interpret(artifacts)` | Candidates, stated coverage, unreadable records, notices and a cursor |
| `DiscoversDatasets` (optional) | Proposals for new datasets. A person decides what to register |

- **Pure.** The same artifacts always give the same result. Time comes from `retrievedAt`.
- **No secrets.** A request names a `CredentialRef`. Known secret headers and user names in addresses are
  rejected. A secret in a query string cannot be recognized, so never put one there.
- **Coverage is a claim.** `StatedCoverage` says the artifacts state everything the source has for a
  window. Only then does a missing period mean the source lacks it. Incomplete answers must claim none.
- **Candidates may be contradictory.** `toRevision()` applies the rules. The claim says whether a value
  is served now (`OBSERVATION_VALUE`) or belongs to an old edition (`PAST_EDITION_VALUE`).

New services should extend `SourceServiceContract` with recorded answers.

## Descriptors

`DatasetDescriptor` lists `DistributionDescriptor`s, each with its usual delay, and one
`SeriesDescriptor` per series and distribution. Each part of the latter answers one question:

| Part | Question | Implementations |
|---|---|---|
| `calendar` | Which periods exist? | `EveryDay`, `EveryWeek`, `EveryMonths`, `BusinessDays`, `IrregularPeriods` |
| `publication` | When may each be published? | `ReleaseCalendar`, `AfterPeriodEnds`, `DaysOfMonth`, `Unscheduled`, `FirstExpectation` |
| `coverage` | How far back and forward? | Start, and an end for series that ended |
| `revisions` | Which values may change, and how often do we look? | None, the latest N, or everything |
| `recheckEvery` | How long to wait before looking again? | A duration |

What a dataset is stays in the catalog. A descriptor only says how it behaves.

## Expected is not published

| | Comes from | Can be evidence |
|---|---|---|
| Expected publication | `PublicationPolicy` | Never |
| Confirmed publication | A `PublicationNotice`, or the value itself | Yes |
| Successful retrieval | A `Retrieval` and the `Check` that cites it | Yes |

An expectation is either `Unknown`, with a reason, or `Between` two moments. The distance between them is
the uncertainty. Its basis says whether the source announced it or we inferred it from habit. Stores
reject a notice dated after its own retrieval, because that is a plan.

Calendars can be uncertain too. `BusinessDays` marks weekdays beyond its known holidays as possible, so
an outdated holiday list gives `UNKNOWN` rather than a false gap.

## Assessment

`SeriesDescriptor.assess(facts, now)` is the only place that decides what is missing, late or out of
date. It uses values held, checks, notices, quarantine and the latest failure. It uses no record of past
runs, so weeks offline simply appear as periods nobody has looked for.

| Status | Meaning |
|---|---|
| `RECORDED`, `UNAVAILABLE`, `SUPPRESSED` | Settled, unless revised |
| `ANTICIPATED` | Only a scheduled or forecast value |
| `NOT_YET_DUE` | Before the expected window |
| `UNCHECKED` | May be out, and we have not looked since the window opened, or since it closed |
| `ANNOUNCED` | The source says it published it. We do not hold it |
| `AWAITED` | We looked. Not there, but not late |
| `DELAYED` | We looked after the window closed. Not there |
| `ABSENT` | Not there, and the source has moved on to later periods |
| `QUARANTINED` | Rejected, and nothing else is held |
| `UNKNOWN` | No basis to expect or rule out a value |

Periods outside the calendar are not listed. A held value there is marked `onCalendar = false`.

**Freshness** looks at the periods after the last settled one, and at overdue looks anywhere. In order of
urgency: `SYNC_FAILED`, `SYNC_REQUIRED`, `UPSTREAM_DELAYED`, `FRESHNESS_UNKNOWN`, `NOT_YET_DUE`,
`UP_TO_DATE`. All that apply are returned. Elapsed time alone never makes a series stale, and a source
without a schedule is never called up to date.

**Completeness** covers the whole range and is true, false or unknown.

**Revisits** are due when the lookback interval has passed, or when the source reports a modification
after our last look. A modification on the day of the last look is checked once more.

## Limits

- Periods are whole days. Sub-daily calendars need a new `ObservationCalendar`.
- Versions that came and went between two looks cannot be recovered or detected.
- Holiday lists and release calendars are given in code. How to keep them current is undecided.
- Validation rules attached to a dataset come with step 6.

## Real sources

| | `SgsService` (BCB) | `SidraService` (IBGE) |
|---|---|---|
| Reads | Daily, monthly and quarterly series; days to come for a series marked scheduled | Monthly, quarterly and yearly tables, for Brazil, the states or listed municipalities (one level a request), with classifications |
| Window | Daily: at most 10 years per request, split by `plan`. Monthly and quarterly: whole | Split by `plan` to stay under 20,000 values |
| Nothing in the window | Status 404 with "Value(s) not found" | Status 200 with only the header row |
| Missing values | The period is left out | `...`, `..` or `X`. `-` too, outside monthly national tables |
| Checked on every answer | Dates and plain decimals within the window | Column names, unit, period, place, category and variable |
| Not offered | Unit, publication and revision dates | Those are in another service, not used yet |

| | `RtnService` (Treasury) | `DpfService` (Treasury) |
|---|---|---|
| Reads | Table 1.1 of the monthly bulletin's workbook: the central government's primary result | Annex 2.1 in the catalogue's workbook: the stock of the federal public debt |
| Address | Changes each month. The bulletin's page is asked first and the workbook is a follow-up | Fixed, overwritten each month |
| Window | The whole history, every time | The whole history, every time |
| Missing values | An empty cell is no value | An empty cell is no value |
| Checked on every answer | Title, unit, an unbroken run of months, each line's number and label, lines 1 - 2 - 4 = 5 | Title, unit, an unbroken run of months from December 2000, each line's block and label |

Workbooks are read by `Xlsx`, and those of Excel 97 to 2003 (`.xls`) by `Xls`, which need only the JDK. They give numbers exactly as stored and read nothing
but cell values: no formulas are evaluated, and external links are ignored.

The other services, each in a file of its own in `connectors`:

| Service | Publisher and file | Reads | Requests for the whole history |
|---|---|---|---|
| `RtnService` (`Treasury.kt`, `TreasuryTables.kt`) | Treasury, the monthly bulletin's historical-series workbook | Primary result of the central government and its details, investment, running costs, amounts paid, adjusted net revenue, and the main lines as a fraction of GDP | 2: the page, then the workbook |
| `RmdService` (`TreasuryDebtReport.kt`) | Treasury, the debt report's ZIP of annexes | Composition by index, holders, maturities, average term and life, cost of the federal public debt | 2: the page, then the ZIP |
| `CtbService` (`TreasuryTaxBurden.kt`) | Treasury, `Base CTB GG.xlsx` | Yearly gross tax burden by level of government, in reais and as a fraction of GDP | 2 |
| `SiconfiDcaService` (`Siconfi.kt`) | Treasury, SICONFI API | Each state's yearly revenue and expenditure from its declared accounts (DCA) | 1 per state and year: 378. On request only |
| `SiconfiRgfService` (`SiconfiRgf.kt`) | Treasury, SICONFI API | Each state's debt and executive personnel spending against net current revenue at year end (RGF) | 1 per state and year: 324. On request only |
| `ReceitaFederal.kt` | Receita Federal, two workbooks | Federal collection by tax, 1994 onwards; and the monthly report's table III | 3 |
| `Epe.kt` | EPE, one workbook | Electricity consumption by class, region, state and captive or free market, and consumers by region | 1 |
| `Ons.kt` | ONS, one CSV per year and dataset | Daily load and stored energy by subsystem; on request only, daily natural inflow energy and the weekly marginal operation cost, averaged and by load level | 2 per year: 54. On request, 50 more |
| `WorldBank.kt` | World Bank, the Pink Sheet's monthly workbook | Commodity prices and indices | 1 |
| `BcbFocus.kt` | Banco Central, Olinda | The Focus survey of market expectations, by survey date: medians by target year of IPCA (and their standard deviation), GDP, Selic, exchange rate, fiscal results and debt, external accounts, unemployment, and IPCA over the next 12 months. On request only | 13 |
| `BcbRealEstate.kt` | Banco Central, Olinda | Real estate credit and its sources, monthly | 2 |
| `ComexStat.kt` | MDIC, three workbooks and one per flow and partner | Exports and imports: total, by state, by economic category; FOB value in US$ million with 10 countries and 6 blocs | 35, read from the inbox: see below |
| `Anp.kt`, `AnpPrices.kt` | ANP, one CSV and two workbooks | Monthly fuel sales by state; average retail prices for Brazil and the states | 3 |
| `AnpProduction.kt` | ANP, ten CSVs | Monthly oil, gas and gas-liquids production by state, on and off shore; gas reinjected, flared and lost, used by the producers and available; imports and exports of oil, derivatives and gas | 10 |
| `BcbPayments.kt` | Banco Central, Olinda | Pix, TED, boleto, cheque, DOC and TEC by month; cards, withdrawals, intrabank transfers, direct debit and agreements by quarter; Pix users. On request: intrabank operations by kind and contested Pix transactions (MED) | 3, and 2 on request |
| `MapaDeEmpresas.kt` | MEMP, one workbook per month | Companies opened, closed and active, and opening time, by state | 1 page and 1 per month still linked: 7 |
| `Aneel.kt` | ANEEL, three CSVs | Installed generation capacity by state and by source; the tariff flag's charge | 3 |
| `Mds.kt` | MDS, the VIS DATA tool's tables | Bolsa Família and Cadastro Único, for Brazil and by state | 10 |
| `Seade.kt` | Fundação SEADE, CKAN and two workbooks | São Paulo's monthly and quarterly GDP | 4 |
| `Conab.kt` | CONAB, ten workbooks | Area, yield and production of grains, soy, maize by harvest, rice, beans, wheat and cotton lint, by crop year, for Brazil, regions and states. A crop year is stored under its second year; the year running is an estimate and the next a forecast | 10 |
| `Senatran.kt` | SENATRAN, a page per year and a workbook per month | Registered vehicles by type, for Brazil and the states. Only the months published as `.xlsx`: 2014, scattered months to 2023, and from February 2024 | 13 per year: 65. On request only |
| `Bndes.kt` | BNDES, three CSVs of its open data | Monthly disbursements by sector, by state and by company size, in R$ million. The files state no national total and none is summed | 3 |
| `Confaz.kt` | CONFAZ, two workbooks linked by two pages | What each state collected by month: ICMS, IPVA, ITCD, all but ICMS, and all, with the main parts of the ICMS. By economic sector 1997–2023 (`.xls`) and by CNAE section from 2024: two classifications, never one series. No national figure is stated and none is summed. A month without a report has zeros in the file and no value here | 2 for each workbook. On request only |
| `TreasuryGeneralGovernment.kt` | Treasury, two publication pages and their workbooks | Revenue, expense and net lending of the general government and of each level on the GFSM 2014 basis, yearly (also as fractions of GDP) and quarterly (general government, states, municipalities); general government expenditure by function (COFOG) | 6 |
| `Ipeadata.kt` | Ipea, the Ipeadata OData service | 45 national series Ipea itself computes: fixed capital formation and apparent consumption indicators, inflation by income bracket, real minimum wage, Gini and poverty, capital stock, monthly labour estimates. Also, as an exception because the Ministry of Labour's recent workbooks cannot be fetched, its Novo CAGED admissions, separations and balance, without and with late declarations (6). Each answer is checked against the series' own metadata (source, unit, multiplier, periodicity, index base) | 102, two a series. On request only |
| `Previdencia.kt` | Ministry of Social Security, the yearbook's zips of workbooks | Monthly benefits in payment and granted, count and value, by kind and (totals) by state, 2018 to 2025 | 9. On request only |
| `SiconfiUnion.kt` | Treasury, SICONFI API | The Union's yearly budgetary accounts and its executive's year-end fiscal report figures. Budgetary accounts, not the RTN's statistical result | 33. On request only |
| `SiconfiCapitals.kt` | Treasury, SICONFI API | The 26 state capitals' yearly accounts (with ISS, IPTU, ITBI, the ICMS share and FPM) and year-end fiscal report figures | 1 per capital and year: 676, in two runs. On request only |

Three things here are not as the engine would have them, and each is deliberate:

- **Some series are ingested on request.** A run that names no series, such as the nightly one, leaves out
  what the portfolio marks `onRequest` (a whole part) or `seriesOnRequest` (some of a part's series), because a
  run may make 500 requests in all and the nightly one already plans 424 first requests. These are the states' accounts and
  fiscal reports from SICONFI (one request per state and year), the SGS series of credit by state and by
  modality (one request per series), the ONS's inflow energy and marginal cost (a file per year), the capitals' accounts and reports likewise, the social security yearbooks (published once a year), the SENATRAN's
  fleet (a workbook per month), the MDIC's trade by partner (a workbook per flow and partner), Ipea's own series (two requests a series), SIDRA's yearly and census tables by state (company register, construction survey, census, capitals' labour and population), SIDRA's municipal price tables of 2012 to 2019 (1419 and 1100, which have ended), the Focus survey and the ANP's available gas (held back until its meaning is known). Ingest them by
  naming their series, and for SICONFI a span of years at a time:
  `ops/observatorio.sh ingest <series ids> --from 2020-01-01 --to 2025-12-31`. Nothing refreshes them otherwise.
  `SiconfiDcaServiceTest` fails if a run that names nothing would plan more than 430 first requests, counted as
  the run asks: needs of one distribution that ask for the same addresses are asked for once.
- **The MDIC's workbooks are fetched by `ops/acquire-comex.sh`, not by the engine.** `balanca.mdic.gov.br` sends
  its certificate without the intermediate one, which the JDK does not go and fetch. Certificate checks are
  never turned off. The script downloads with `curl`, which does verify, puts the files in the inbox and
  records who acquired them; `ingest` then reads them as `file:` addresses. It is not part of the nightly run.
- **The MDIC's trade by partner is stated, never summed.** The workbooks of the consolidated series give FOB
  value in US$ million, and no weight. Ten countries and six blocs are read; a bloc's figure is the MDIC's, under
  whatever membership it applies. `acquire-comex.sh` prints the command that ingests them. Mercosur and ASEAN are
  linked on the page but their four addresses answered with a script of the site on 2026-12-30.
- **The Selic target lists days to come.** `SgsService` asks 90 days past the window for a series marked
  `scheduled`, records a day after the retrieval day as `SCHEDULED`, and claims nothing beyond the last day
  listed. The last 60 days are read again each night, so a scheduled day becomes `OBSERVED` once it has come.
  A run with `--to` in the past therefore also reads the 90 days after it.

To add a series one of them can read, edit the publisher's file. Known gaps:

- SIDRA moving quarters. They are refused, not misread: their codes look like months.
- SIDRA's `-` is recorded as missing. IBGE uses it for a true zero, which matters for crop tables. Decide
  this before adding one.
- A value published before its period ends is set aside until the period is over, because a period that has
  not ended cannot hold an `OBSERVED` value. This holds back the yearly population estimate until January and
  the IPCA-15 of a month until the first night after it, though IBGE publishes it around the 25th: its prices
  are collected from mid-month to mid-month, and the table labels it with the calendar month.
- Past editions of a workbook are kept as files only. Reading them as past values needs the
  `VERSION_AVAILABILITY` claim, which the engine does not record yet.
- The ONS revises days older than the 45 that are read again; those changes are seen only by a run that
  names the series and the dates.
