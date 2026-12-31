# Source inventory and ingestion queue

A separate research session investigated the 50 candidate packages on 2026-12-29 and wrote this report. It is
kept as written, so "I" is that session. Its published page no longer exists: this file and
[`queue.json`](queue.json) replace it.

- **`queue.json` is the queue.** One object per package, in the order to work through. `position` is that order,
  `n` the package's fixed number, `wave` its group. `captureEarly` marks files the publisher overwrites: keep a raw
  copy during wave 0, before their own turn. Endpoints, coverage, units, terms, dependencies and checks are there.
- **States:** `READY` (at least in part, with today's connectors), `NEEDS_CONNECTOR`, `NEEDS_DISCOVERY`,
  `COMPUTER_ASSISTED`, `BLOCKED`, `DEFERRED`.
- The rules for running it are in [the campaign](campaign.md).

## Implementation status as of 2026-12-30

The research narrative below is kept as written. This section records what has been built and ingested since, and
supersedes the states below where they differ. The same status is in `queue.json`, in each package's
`implemented` field. Services, addresses and rules are in
[sources-and-policies.md](../sources-and-policies.md); the state of the machine is in [HANDOFF.md](../../HANDOFF.md).

The statuses, in order: Discovered, Distribution verified, Raw artifacts preserved, Connector implemented,
Historical data ingested, Integration verified, Partial coverage, Blocked. "Integration verified" means ingested,
sampled values equal to an independent reading of the publisher's file, a second run that changes nothing, and
evidence reachable through the graph. It does not mean every series of the publisher is held.

| Package | Status | What is held, and what is not |
|---|---|---|
| 06 Mapa de Empresas | Partial coverage | Workbooks May–Oct 2026 read by state (opened, closed, active, opening time; no national row in the source). Six workbooks also kept raw. All 20 bulletins (2020 to August 2026) now kept as PDFs, not read; 20 challenge pages from an earlier run remain beside them. The panel exports openings and closures by date (today's register, not past observations) and opening time from January 2019; the active stock has no history, and openings less closures does not give it. Five sample exports kept. See [acquired files](acquired-files.md). |
| 01 BCB SGS | Integration verified | 731 series (rounds four to seven add credit by sector, borrower size and lender control, cost of credit, terms, payroll loans, new credit granted by modality, six more currencies, exchange flows, external debt, capital ratios, the public sector's borrowing and net debt by level of government, the balance of payments by component; 514 of them on request): rates incl. the Selic target with scheduled days, money, credit (totals, modality, state), delinquency, spreads, fiscal by level, external, reserves, IBC-Br, IBCR, core inflation, IC-Br, formal-job stocks republished from Novo CAGED (totals, and on request by CNAE section from 2007); household gross disposable income (on request). Credit by state and by modality are ingested on request. |
| 02 IBGE SIDRA, national | Integration verified | National tables for prices (IPCA, IPCA-15, INPC, IPP), activity (PIM, PMC, PMS), labour (true-quarter PNAD tables), quarterly and annual national accounts, annual surveys of industry, trade, services and construction, quarterly livestock surveys. Moving-quarter tables not read (owner decision). |
| 19 SINAPI and housing prices | Partial coverage | SINAPI national and by state from SIDRA; BCB collateral value index (IVG-R) from SGS. FipeZAP not touched (permission pending). |
| 22 Regional accounts, labour and activity | Partial coverage | By state: GDP and value added by sector (5938), PNAD quarterly labour, income per capita and Gini, retail, services, industry, annual surveys. GDP and value added of the 27 capitals; unemployment, participation, employment and earnings by capital; IPCA and INPC of the six surveyed municipalities (the ten metropolitan regions wait for a geography of their own). Other municipalities not read. |
| 23 BCB regional activity (IBCR) | Integration verified | IBCR for 13 states and 5 regions, adjusted and unadjusted. |
| 16 IBGE CEMPRE | Integration verified | Companies, local units, staff, pay and average pay for Brazil and the states, in total and by CNAE section (9509, 9510, 9418; 2022–2024), and the closed table of 2006–2021 (1685), not spliced. Municipalities, CNAE divisions and size bands not read. |
| 50 Census and population | Partial coverage | Population estimates (6579) for Brazil, states and capitals; census residents 1970–2010 (202) and 2022 (9514, 9923) with urban and rural; households by tenure 2022 (9929). Other municipalities and the census themes not read. |
| 43 IBGE crops and livestock (PAM, PPM) | Discovered | Not started: SIDRA writes a true zero as "-", which the reader records as missing. Decide that first. |
| 03 Treasury: RTN | Integration verified | Tables 1.1–1.6 monthly and 2.1-A yearly from the bulletin workbook (223 series). 86 past editions kept raw, unread: reading them as vintages needs the VERSION_AVAILABILITY claim. |
| 08 Federal public debt | Integration verified | Stock by security (annex 2.1) and the debt report annexes: composition by index, holders, maturities, average term and life, cost. |
| 04 Receita Federal: collection | Integration verified | National collection by tax from 1994, the monthly report table, and collection by state for 25 taxes from 2000 (the state file has format faults in 2001–2002, whose ambiguous cells are not read, and a doubtful September 2024). |
| 09 BCB Focus | Integration verified | 290 series: medians by target year (2010 on) of IPCA, GDP, Selic, exchange rate, fiscal results and debt, external accounts, unemployment and administered prices, the standard deviation of IPCA, and IPCA over the next 12 months. The period is the survey date, the target year a dimension: the convention proposed here, for the owner to confirm. The exchange rate changed definition on 2021-01-19. On request. Not installed yet. |
| 20 BCB real estate market | Partial coverage | 39 monthly series from Olinda. Series in money amounts left out: no documented unit. |
| 14 SICONFI | Partial coverage | States, the 26 capitals and the Union: yearly accounts (DCA, 2013–2025) and year-end fiscal report figures (RGF, 2015–2025; the Union's executive only). Ingested on request. Other municipalities and the bimonthly RREO not read (RREO waits for a bimonthly frequency). |
| 11 ONS | Integration verified | Daily load and stored energy by subsystem from 2000. On request: daily natural inflow energy and the weekly marginal cost (average and by load level). |
| 12 Comex Stat | Integration verified | Totals, by state and by economic category from 1989/1997, and by partner (10 countries, 6 blocs, FOB US$ million from 1997; Mercosur and ASEAN links broken at the source). Acquired by ops/acquire-comex.sh, not by the nightly run: the host omits its intermediate certificate. |
| 17 FipeZAP | Blocked | Permission pending. Nothing fetched. |
| 35 ANP fuel sales | Integration verified | Monthly sales of 8 fuels by state from 1990. |
| 36 ANP fuel prices | Integration verified | Monthly average retail prices, Brazil and states, from 2013. The publisher states GNV for August 2014 twice in six states; those months hold no value. |
| 34 EPE electricity consumption | Integration verified | Consumption by class, region, subsystem, state and market (captive and free, also by state); consumers by region. |
| 46 World Bank Pink Sheet | Integration verified | 87 monthly series from 1960. |
| 49 MDS CadÚnico and Bolsa Família | Integration verified | Bolsa Família and Cadastro Único, Brazil and states, through the VIS DATA tool (not a documented API; owner to accept). |
| 32 Portal da Transparência | Discovered | Not started: the API needs a registered key. |
| 05 Gross tax burden (CTB) | Integration verified | Yearly, by level of government, 2010–2025. |
| 10 Novo CAGED | Partial coverage | National admissions, separations and balance from January 2020 come from Ipeadata, with and without late declarations. The Ministry's nine workbooks are kept, not read. Months January 2020 to May 2024 are complete, though editions are missing. From July 2024 the workbook is only on Google Drive (robots.txt disallows fetching). Licence CC BY-ND 3.0; nothing of it is published outside. Formal job stocks, by sector and section, come from SGS (package 01). See [acquired files](acquired-files.md). |
| 24 Fundação SEADE | Integration verified | São Paulo monthly and quarterly GDP. No licence declared. |
| 40 ANAC | Connector implemented | Merged but switched off (not in the portfolio): every figure would be our own sum of airline rows. Owner decision. |
| 37 ANEEL | Partial coverage | Installed capacity by state and by source, and the tariff flag charge. Tariffs and SAMP too large as CSV. |
| 27 BCB Pix | Integration verified | Monthly Pix count and value, and registered users. |
| 28 BCB payment statistics | Partial coverage | TED, boleto, cheque, DOC and TEC monthly; cards, withdrawals, intrabank transfers, direct debit, agreements quarterly; intrabank operations by kind; contested Pix transactions (MED) from 2025. Pix by nature, cards issued, terminals and fees exist only as cross-classified rows or by state: not read. |
| 47 FRED / ALFRED | Blocked | Permission pending. Nothing fetched. |
| 18 FGV IVAR | Blocked | Permission pending. Nothing fetched. |
| 07 Serasa Experian | Blocked | Permission pending. Nothing fetched. |
| 21 São Paulo ITBI | Blocked | Scripted requests are refused (403). Not worked around. |
| 25 CONFAZ state taxes | Integration verified | 621 series by state and month in two classifications that are never one series: by sector 1997 to 2023 (.xls) and by CNAE from 2024 (.xlsx). Every amount of the .xls sits one column left of its heading; the reader proves it by the sums. Months a state did not send are zeros in the file and absent here. Santa Catarina and Bahia have months with whole sectors missing. The .xls states no licence of its own; the .xlsx is CC BY by the dados.gov.br entry. On request. Not installed yet. |
| 30 BCB IF.data | Integration verified | Eight figures of 87 institutions of segments S1 to S3 from 2025 on, from the JSON files the query page reads, and 35 totals by segment calculated by us and marked as derived. All 688 values of 2026 Q3 equal the page's own CSV. Olinda's data functions still answered HTTP 500 when last tried. ODbL. On request. Not installed yet. |
| 39 ANTAQ | Blocked | Deferred. The robots.txt of its download hosts disallows our agents by name, so nothing is fetched. A person, or permission from ANTAQ, is needed. |
| 41 SENATRAN fleet | Partial coverage | Fleet by type, Brazil and states, for the 51 months published as .xlsx (2014, scattered months to 2023, Feb 2024–Oct 2026). Other months are .xls or .rar: not read. Ingested on request. |
| 42 CONAB | Integration verified | Area, yield and production of ten crops and the grain total by crop year 1976/77–2026/27, Brazil, regions and states. The files are XLSX named .xls. Crop year stored under its second year (our reading of the bulletins; CONAB does not state it in one sentence). |
| 13 BCB SCR.data | Blocked | Only cross-classified rows (month × state × sector × size × modality…), no stated totals: series would be our own sums (owner decision). Yearly files of version 2 are 57 to 180 MB, over the 32 MiB limit, so they were not preserved either. Stated credit totals come from SGS. |
| 48 Ipeadata | Partial coverage | 45 national series that Ipea itself computes (fixed capital formation indicator, apparent consumption, inflation by income bracket, real minimum wage, Gini and poverty, capital stock, monthly labour estimates). Series Ipeadata republishes from others are left to their producers, except six of the Novo CAGED (admissions, separations and balance from 2020, without and with late declarations), whose producer's recent files cannot be fetched. |
| 38 ANTT | Blocked | Deferred. Connection reset for every client tried, a real browser included. |
| 15 CNJ DataJud | Blocked | Permission pending. Nothing fetched. |

Sources added that the inventory did not list: BNDES disbursements (`Bndes.kt`), the Treasury's general
government statistics and COFOG (`TreasuryGeneralGovernment.kt`), the social security yearbooks
(`Previdencia.kt`), the Treasury's debt report and tax burden by level, ANP production and trade. All are
"Integration verified" in the sense above.

Packages not listed are as the research below left them. Of the engine extensions asked for below, done: monthly
SGS periods, scheduled days (SGS 432), SIDRA classifications, territories, quarters and years, a spreadsheet
reader, ZIP members, a raw-capture command, pages followed to files, and series ingested only on request. Not
done: moving quarters, past editions as vintages, a bimonthly frequency (the states' RREO waits for it).

Checked against the live sources on 29 December 2026, using small samples. Nothing was ingested and I did not change the repository. The SGS and SIDRA connectors were committed during this work (27ec7ad). As written they read only daily SGS series and national, monthly SIDRA tables, so three packages can start now, and only in part.

## Five decisions are yours

- **DataJud terms.** Using the API means accepting them. They bar commercial use, redistribution and modification. I did not call it. If UrbanMesh may become commercial, leave it out.
- **Private publishers.** Serasa, FGV and FipeZAP: I found no permission to store or redistribute. FipeZAP has a public file, so it can be captured privately once you accept that risk.
- **FRED key.** It needs your account and a review of the API terms.
- **Rolling quarters.** Four national labour tables need a new calendar type. Without it, use the quarterly tables 4099 and 5436.
- **Focus convention.** Built this way on 2026-12-31, for the owner to confirm: the period is the survey date and the target year is a dimension. A survey median is then an observed fact about that day, and the model does not change.

## Overnight queue

**Before it starts:** the supervised experiment passes, the SGS and SIDRA extensions below are done, and the PostgreSQL role is split as HANDOFF.md requires before any real source.

| Wave | Packages, in order | Needs |
|---|---|---|
| 0. Capture first | 06 Mapa de Empresas: only May to October 2026 are still linked. Then keep a raw copy of 03, 17, 34 and 46, whose publishers overwrite or replace the file each month | Raw capture only. Parsing can wait |
| 1. Extend, then configure | 01, 02, 19, 22, 23, 16, 50, 43 | The four extensions listed under “Easy additions” |
| 2. High value, one new reader each | 03, 08, 04 (fiscal), 09 (Focus), 20 (mortgages), 14 (states), 11 (energy), 12 (trade), 17 (housing), 35, 36, 34, 46 | Spreadsheet reader, OData, CSV with CKAN discovery, two JSON connectors |
| 3. Second value, or one open question | 49, 32, 05, 10, 24, 40, 37, 27, 28 | Wave 2 readers. 05, 10, 27 and 28 first need the access question solved |
| 4. Harder or waiting on you | 47, 29, 18, 07, 21, 25, 30, 39, 41, 42 | Permission, a person at a browser, or a new format |
| 5. After this campaign | 44, 13, 26, 31, 33, 45, 48, 38, 15 | See “Not in the first run” |

### Proposed limits

- Two queues. Ingestion runs whatever connector works. Discovery and connector work never blocks it.
- Stop at 8 hours or when no eligible item is left. Start no new group in the last 15 minutes, so commits can finish.
- One request at a time per host, at least 1 second apart, at most four hosts at once. Retry-After always wins.
- Three attempts for timeouts, 429 and 5xx. None for 401, 403, unexpected 404 or certificate errors.
- 45 minutes per connector problem, then record the blocker and move on.
- 32 MiB per answer, as the fetcher already enforces. 5 GB of disk in total.
- A package is complete only when each planned period is recorded or has a stated reason. Otherwise it is partial.

## Easy additions to SGS and SIDRA

**Works now, by configuration:** SGS 1 and 13982, the other variables of SIDRA 1737, and national SIDRA 2296.

**Four extensions open the rest:**

- SGS monthly periods. Today every value becomes a one-day period, so a monthly series would be stored wrongly. Mark future days of 432 as scheduled.
- SIDRA classifications, for GDP sectors, IPCA groups, retail and industry.
- SIDRA states and municipalities, split to stay under 100,000 values.
- SIDRA quarterly and yearly periods. Rolling quarters also need a calendar.

| Subject | Codes |
|---|---|
| Corporate credit (SGS) | 20540 balance, 20632 lending, 20718 interest rate, 21083 and 21086 delinquency, 20787 spread |
| Whole credit market (SGS) | 20539 balance, 20622 share of GDP, 20714 interest rate, 20783 and 20786 spreads |
| Money (SGS) | 27791 M1, 27810 M2, 27815 M4 |
| Housing | SGS 21340 collateral values, 21151 mortgage delinquency. SIDRA 2296 building cost, 7060/7447 rent |
| Regions | SGS IBCR codes. SIDRA 5938, 4099, 5436, 5434, 8880, 5906, 8888 |
| GDP detail (SIDRA) | 1620, 1621 and 1846, split by classification 11255: sectors, consumption, investment |
| Denominators (SIDRA) | 6579 population, 9509 and 9582 companies, 9514, 9923 and 9929 census |
| Farming (SIDRA) | 5457 crops, 3939 herds |

The extra SGS codes are confirmed in the BCB catalog, but I did not fetch their values. SGS 433 is only a cross-check of IBGE’s IPCA, not a second witness.

## Sources that need a person at a browser

| Source | Task | Afterwards |
|---|---|---|
| 10 Novo CAGED | Open the Google Drive folder and find the tables workbook | Automated, if its address is stable |
| 21 São Paulo ITBI | Download by hand. The site refuses scripts, and that should not be worked around | Repeatable, by a person |
| 25 CONFAZ | Check the dados.gov.br entry for files behind the Power BI panel | Automated if files exist. SICONFI until then |
| 39 ANTAQ | Find where the download moved | Automated |
| 07 Serasa, 18 IVAR | Look for official series files and read the terms | Depends on permission |
| 04, 05 | Copy the real link for 2026 revenue and for the tax burden tables | Automated |
| 27, 28, 30 | Watch the request made by BCB’s own query page | Automated |

For anything acquired by hand, record the page, file name, time, person and SHA-256, and register it as a `file:` request so it follows the normal path. No screenshot becomes an observation.

## Not in the first run

| Source | Why |
|---|---|
| 13 SCR.data | 151 to 414 MB per yearly file, against a 32 MiB cap. SGS already has the national totals |
| 44 INMET | 90 MB for one year, and hourly periods have no calendar yet |
| 31 RAIS | Large microdata on FTP. CEMPRE covers structure |
| 33 PNCP | Contract records, not series. Growth mostly reflects more bodies joining (my inference) |
| 15 DataJud, 47 FRED | Your decisions above |
| 38 ANTT | The data portal resets every connection |
| 45 ANA | The service I found uses plain http, which the engine refuses |
| 48 Ipeadata, 26 state portals | Use only to fill a gap that primary sources leave |

## Expected coverage

| Level | Packages | What you can study |
|---|---|---|
| Minimum: 8 | Wave 1, plus raw capture of wave 0 | Rates, inflation, credit, GDP, jobs, activity, fiscal ratios, building costs, states, population |
| Target: 22 | Waves 0 to 2 | Adds spending and taxes in detail, debt structure, business openings and closures, forecasts, housing prices, state finances, energy, fuel, trade |
| Stretch: 31 | Waves 0 to 3 | Adds social programmes, formal hiring, tax burden, air traffic, tariffs, payments |

The minimum needs the four extensions. The target also needs the new readers built and reviewed. If the run starts with today’s connectors, expect only rates, the exchange rate, reserves, IPCA and national building costs.

## Architecture gaps

Compared with the code at commits 4a67f20 and 27ec7ad.

- **Overlapping periods.** `ReferencePeriod` can hold a rolling quarter, but `EveryMonths` cannot list them. Affects 6381, 6379, 6390 and 6392.
- **No spreadsheet reader.** Nine connector packages depend on XLSX: 03, 04, 06, 17, 24, 34, 36, 41, 46. I read six of these workbooks with only a ZIP and XML parser, so no new library is needed. CONAB’s older .xls is a separate problem.
- **Certificate failures are retried.** The fetcher treats them as temporary because they arrive as `IOException`. They should be permanent. Comex bulk files, CONAB’s old portal and FGV fail this way in Java. Never turn verification off.
- **Totals built from rows.** Debt, ITBI, flights and contracts are published as records. We need a rule for a value that we summed, because no single locator proves it.
- **Places.** Only country, state and municipality exist. Missing: macro-regions (IBCR, SIDRA), electric subsystems (ONS) and foreign or world scope (trade, commodities).
- **Transformations.** There is no year-on-year, four-quarter or 3- and 6-month change, and no seasonal adjustment. Ingest levels, and make adjustment a dimension.
- **Restated prices.** RTN’s constant-price tables change completely every month. Store current prices and deflate ourselves.
- **Overwritten files.** Most spreadsheets keep no old editions. Our own raw captures will be the only record of revisions, so late capture loses history for good.
- **Fetching.** No credentials, no FTP, no 7z, and whole answers in memory. This rules out FRED, CAGED microdata, SCR.data and INMET.

## Corrections to the backlog

- SGS `ultimos/N` is not always in date order. Series 29034, 13762 and 4513 came newest first.
- SGS 29034 is the seasonally adjusted debt burden. SGS 1 starts in 1984, so cut it at July 1994.
- 5932 is the GDP growth table. Use level tables 1621 and 1846 as the base.
- 5938 has state and municipal GDP, but not per person, and ends in 2023.
- 7060 starts in 2020. Earlier IPCA components sit in other tables with other weights. Do not splice them.
- The Novo CAGED, CONAB and Comex Stat addresses have moved. ANTAQ’s old download host is gone.
- Focus reaches back to 1999, so 2020 is a choice, not a limit.

## Which questions the target can answer

| Question | Packages | Limit |
|---|---|---|
| Household debt against income | 01, 02 | Well covered |
| Insolvencies against active companies | 06, 16 | Not answered: no usable insolvency source yet (07, 15) |
| Spending and tax pressure | 03, 04, 08 | Shows size and timing, not cause. Total burden needs 05 |
| Growth, inflation or policy behind revenue | 03, 04, 02 | Policy changes need a dated list of tax measures, which no package supplies |
| Housing costs against labour income | 17, 19, 22 | Asking rents only, until 18 |
| National or regional decline | 22, 23, 14 | Industry covers only some states |
| Physical signals against official data | 11, 12, 34, 35 | Ports, roads and rail missing |
| Forecast bias | 09 against 01 and 02 | Good from 1999. Compare with first releases where we hold them |
| Cyclical, structural or sectoral | 02, 22, 16 | Method changes in 2012, 2020 and 2022 limit long comparisons |

## All 50 packages

“Verified” means I got a real answer or file from the main access route. “Partial” means a key part is unproven. Items marked “assumption” were not checked.

| # | Package | State | Evidence | Wave | Difficulty | Terms |
|---|---|---|---|---|---|---|
| 1 | 06 Mapa de Empresas | `NEEDS_CONNECTOR` | Verified | 0 | Low | No login. Licence not checked |
| 2 | 01 BCB SGS | `READY` | Verified | 1 | Low | No login. ODbL |
| 3 | 02 IBGE SIDRA, national | `READY` | Verified | 1 | Low | No login. Licence not checked |
| 4 | 19 SINAPI and housing prices | `READY` | Verified | 1 | Low | As 02 |
| 5 | 22 Regional accounts, labour and activity | `NEEDS_CONNECTOR` | Verified | 1 | Low | As 02 |
| 6 | 23 BCB regional activity (IBCR) | `NEEDS_CONNECTOR` | Verified | 1 | Low | No login. ODbL |
| 7 | 16 IBGE CEMPRE | `NEEDS_CONNECTOR` | Verified | 1 | Low | As 02 |
| 8 | 50 Census and population | `NEEDS_CONNECTOR` | Verified | 1 | Low | As 02 |
| 9 | 43 IBGE crops and livestock (PAM, PPM) | `NEEDS_CONNECTOR` | Verified | 1 | Low | As 02 |
| 10 | 03 Treasury: RTN | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. ODbL |
| 11 | 08 Federal public debt | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. ODbL |
| 12 | 04 Receita Federal: collection | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. Licence not checked |
| 13 | 09 BCB Focus | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. ODbL |
| 14 | 20 BCB real estate market | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. ODbL |
| 15 | 14 SICONFI | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. ODbL on the API catalog entries is likely, not checked |
| 16 | 11 ONS | `NEEDS_CONNECTOR` | Verified | 2 | Low | No login. CC BY |
| 17 | 12 Comex Stat | `NEEDS_CONNECTOR` | Verified | 2 | Low | No login. Licence not checked |
| 18 | 17 FipeZAP | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. Reuse terms unverified |
| 19 | 35 ANP fuel sales | `NEEDS_CONNECTOR` | Verified | 2 | Low | No login. Licence not checked |
| 20 | 36 ANP fuel prices | `NEEDS_CONNECTOR` | Partial | 2 | Low | No login. Licence not checked |
| 21 | 34 EPE electricity consumption | `NEEDS_CONNECTOR` | Verified | 2 | Medium | No login. Licence not checked |
| 22 | 46 World Bank Pink Sheet | `NEEDS_CONNECTOR` | Verified | 2 | Low | No login. Licence not checked |
| 23 | 49 MDS CadÚnico and Bolsa Família | `NEEDS_CONNECTOR` | Verified | 3 | Medium | No login. Licence not checked |
| 24 | 32 Portal da Transparência | `NEEDS_CONNECTOR` | Verified | 3 | Medium | Bulk: no login. Licence not checked |
| 25 | 05 Gross tax burden (CTB) | `NEEDS_DISCOVERY` | Partial | 3 | Medium | Not checked |
| 26 | 10 Novo CAGED | `COMPUTER_ASSISTED` | Verified | 3 | High | No login. Licence not checked |
| 27 | 24 Fundação SEADE | `NEEDS_CONNECTOR` | Verified | 3 | Medium | No login. No licence declared |
| 28 | 40 ANAC | `NEEDS_CONNECTOR` | Verified | 3 | Medium | No login. Licence not checked |
| 29 | 37 ANEEL | `NEEDS_CONNECTOR` | Partial | 3 | Medium | No login. ODbL |
| 30 | 27 BCB Pix | `NEEDS_DISCOVERY` | Partial | 3 | Medium | No login. ODbL likely, not checked |
| 31 | 28 BCB payment statistics | `NEEDS_DISCOVERY` | Partial | 3 | Medium | As 27 |
| 32 | 47 FRED / ALFRED | `BLOCKED` | Verified | 4 | Low | Key and API terms. Some series belong to third parties |
| 33 | 29 CVM filings | `NEEDS_CONNECTOR` | Verified | 4 | High | No login. Licence not checked |
| 34 | 18 FGV IVAR | `COMPUTER_ASSISTED` | Partial | 4 | Medium | Permission unverified |
| 35 | 07 Serasa Experian | `COMPUTER_ASSISTED` | Partial | 4 | High | Permission to store or redistribute is unverified |
| 36 | 21 São Paulo ITBI | `COMPUTER_ASSISTED` | Partial | 4 | High | Licence not checked |
| 37 | 25 CONFAZ state taxes | `COMPUTER_ASSISTED` | Partial | 4 | Medium | Not checked |
| 38 | 30 BCB IF.data | `NEEDS_DISCOVERY` | Partial | 4 | Medium | ODbL likely, not checked |
| 39 | 39 ANTAQ | `COMPUTER_ASSISTED` | Partial | 4 | Medium | Unknown |
| 40 | 41 SENATRAN fleet | `NEEDS_CONNECTOR` | Partial | 4 | Medium | No login. Licence not checked |
| 41 | 42 CONAB | `NEEDS_CONNECTOR` | Partial | 4 | High | No login. Licence not checked |
| 42 | 44 INMET | `DEFERRED` | Verified | 5 | Medium | No login. Licence not checked |
| 43 | 13 BCB SCR.data | `DEFERRED` | Verified | 5 | High | No login. ODbL |
| 44 | 26 State open data portals | `NEEDS_DISCOVERY` | Partial | 5 | Medium | CC BY 4.0 on the dataset checked |
| 45 | 31 RAIS | `DEFERRED` | Partial | 5 | High | Not checked |
| 46 | 33 PNCP | `DEFERRED` | Verified | 5 | High | No login. Licence not checked |
| 47 | 45 ANA HidroWeb | `NEEDS_DISCOVERY` | Partial | 5 | High | Not checked |
| 48 | 48 Ipeadata | `DEFERRED` | Verified | 5 | Low | No login. Licence not checked |
| 49 | 38 ANTT | `BLOCKED` | Partial | 5 | Medium | Unknown |
| 50 | 15 CNJ DataJud | `BLOCKED` | Partial | 5 | High | Terms: use means acceptance, no commercial use, no redistribution or modification, tell CNJ about published studies |
