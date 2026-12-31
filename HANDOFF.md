# Handoff

State as of 2026-12-31. The project is leaving the development machine for a dedicated Mac mini. This file and what
it links to are all there is to know: nothing depends on earlier conversations.

> **Read the research update just below first**, then the one on institutions, then the integration update, then the research client's and the overnight campaign's. They supersede everything
> after them where they disagree, including the earlier update of the same day (deployment onto this machine, the
> first twelve series).

## Session update, 2026-12-31 (research): from data to answers

On local `main`, not pushed and **not installed**. The operational database, its artifacts, the nightly job and the server on 8787 were not changed.

- **Research copy.** Everything below was ingested into an isolated copy: its own PostgreSQL on 127.0.0.1:55432 and artifact store, under `data/research/`, restored from the backup of 30 December and migrated to V006.
  This was also the rehearsal of the installation: the migration works on real data, and IF.data, tables 6579 and 3065 and the derived totals ingest cleanly. `source data/research/env.sh` gives the commands.
- **New sources**, all on request, so the nightly plan is still 429 of 430:
  - Focus: 290 series (`bcb-focus-*`), 462,042 values.
  - State taxes from CONFAZ: 621 series (`confaz-*`), 96,406 values. New `.xls` reader (`Xls.kt`), which SENATRAN's gaps and the old social security bulletins could use too.
  - Novo CAGED admissions, separations and balance, from Ipeadata: 6 series. Formal jobs by section and household disposable income, from SGS: 16.
  - Checked: 36 reference values read from the publishers' answers by separate scripts all match, and IF.data's 688 values of 2026 Q3 equal the page's CSV. A second run of the Focus, SGS and Ipeadata series sampled changed nothing.
- **Client.** Each series can be put at the prices of one month and summed over 12 months before any other calculation. Six new workspaces and two new queries.
- **Research.** [Notes](docs/research/README.md), [goals against capabilities](docs/research/goals-and-capabilities.md), [gaps](docs/research/data-gaps.md), and `research/brazil.py`, which recalculates every table.
  The report itself is in `data/reports/`, outside the repository, because the repository is public and the terms of IBGE, MDIC, ANP, EPE and SICONFI are not confirmed.

**Traps found**
- Arrears before and after January 2025 do not compare: new accounting rules. Nothing in the graph says so.
- Every amount of CONFAZ's `.xls` is one column left of its heading. Some states' months are copies of another month, or lack whole sectors (Santa Catarina, December 2024 and three months of 2025).
- `observatorio ingest` with an empty list of names runs *everything*. A script of this session did that by accident against the research copy; it was stopped after about two minutes. `ops/series-ids.sh` now prints a name that `ingest` refuses when it finds nothing or fails. A list from anywhere else still needs checking.
- An agent's first two Gradle runs lacked `GRADLE_USER_HOME` and wrote caches to `~/.gradle`, outside the repository. Nothing there was removed.

**To install**, with the owner's permission: `fullTest` in a clean clone; back up; check that no ingestion runs; install to `~/observatorio`; migrate the `observatorio` database (V004 to V006); `doctor`; ingest by name 6579, 3065, IF.data, Focus, CONFAZ, the
CAGED flows and the new SGS series; run `research/brazil.py` against it and compare; rebuild and restart 8787.

**Most valuable next**
1. Decide how on-request series are refreshed (decision 1 below). Everything new here ages from today.
2. Mark breaks in series, starting with January 2025 in the arrears.
3. Read SCR.data: arrears by income, age and occupation would say how much of the rise is the new rule.
4. Settle the terms of IBGE, MDIC, ANP, EPE and SICONFI, so that the report can be published.

## Session update, 2026-12-31: institutions, derived totals and large files, in code only

On local `main`, not pushed. **Nothing below is installed or has touched the operational database**: the release is still `62e2257`, and 8787 still runs its older build.

- **Early publication:** the 59 `SYNC_FAILED` series were never failed fetches. Their values are published before the period ends, which is legitimate: they measure 1 July (table 6579) or the
  month to the 15th (table 3065). `Series.measuredThrough` now says so. A reading we refuse has a status of its own, `READING_REJECTED`. The 59 clear only once this is installed and both tables are ingested again.
- **Institutions:** `Institution` (legal entity, operating institution, reporting group) and what each register says of it by period. The IF.data reader takes 8 figures of 87 institutions of S1 to S3
  from 2025 on, by name only (`bcb-ifdata-*`, some 50 requests and 175 MB for seven quarters).
- **Derived totals:** 35 series `observatorio-ifdata-*`, sums by segment. A missing input means no total. One other method, for S3, leaves out institutions without a figure, needs 90% of them, and names those
  left out. Each revision keeps its inputs, method and snapshot. Unlike the proposal, a derived value is known from the day we calculated it. They run every night, from what is held, without requests.
- **Large files:** up to 512 MiB, for `mte-novo-caged-tables` and `bcb-scr-data-files` only: see [ingestion](docs/ingestion.md).
- **Tested** on the merged tree: 828 unit and PostgreSQL tests, none skipped, and 139 of the client. IF.data's reader has only met synthetic files in the shape of the real ones, and no SCR.data file has been downloaded.

**Next, in this order:** `fullTest` in a clean clone; back up and verify the backup; check that no ingestion runs; install; migrate (V004, V005 and V006); `doctor`. Then ingest tables 6579 and 3065, IF.data and the totals,
check them against the files, capture one SCR.data year (`scrdata_2012.zip`, 57 MB) and `inspect` it. Then rebuild and restart 8787.

**Branches:** all is on `main`. The connectors for air transport (`Anac.kt`) and constitutional transfers (`TreasuryTransfers.kt`) are there with their tests but **not in `Portfolio.kt`**, so nothing reads them: they store our sums of
a file's rows as if the publisher had stated them. Before adding them, mark those series as derived, with a method and the rows used; the derived totals of today only take inputs already held as series.

## Session update, 2026-12-30 (integration): one release for the acquisition and the client

- **Installed release: `62e2257`**, from a clean clone, after `fullTest` on that commit: 691 unit and 72 PostgreSQL tests, none skipped. Later commits change documents only. Local `main` and
  `research-client` are the same commit. Pushed to `origin/main` on 31 December.
- **Going back:** `ln -sfn 04f533743ffa ~/observatorio/app/current`. No migration was added. A backup from before the ingestion below is in `data/backups/`.
- **52 captures** (39 files acquired by an agent, 13 of IF.data by our own fetcher) are in the archives, and `report` and `verify` count them all: 6,180 artifacts intact.
  What they hold, their terms and their traps: [acquired files](docs/sources/acquired-files.md).
- **First real ingestion with the refactored storage**, supervised: 16 on-request ONS inflow series from 20 December. Expected from the publisher's file beforehand and obtained: 16 new and 144 revised values. A second
  run: 160 unchanged. All 160 equal the file; old and new values cite their own artifacts; the log has no gap, no revision lacks evidence. `report` equals the old release's, except for the new archives.
- **The nightly job** (22:30) uses this release from 31 December on. It did not overlap: the 30 December run had ended, still on `04f5337`, with 266 new and 3,393 revised values. **Read the 31 December log**: it is the first unattended run of this
  code. `report` alone takes about 10 minutes, as before.
- **59 series say `SYNC_FAILED`** (IBGE 6579 for 2026 and 3065 for December). Not a fault of the sources or the release: a value for a period that has not ended cannot be `OBSERVED`, so it is quarantined. It should settle once the period ends.
- **The client's server on 8787** still runs the build from before the integration. The new release was checked with a temporary server: same answers, search, chart and table work. To update it: `./gradlew installDist`, then `ops/serve.sh restart`.
- **Waiting for the owner:** the proposals for [IF.data](docs/proposals/ifdata-connector.md), [derived observations](docs/proposals/derived-observations.md) and [larger files](docs/proposals/large-artifacts.md). Then the `.xls` reader (a priority) and CONFAZ.

## Session update, 2026-12-30 (research client): a local server and a browser workspace

A persistent GraphQL server and a browser client now read the database that the overnight campaign filled. How to run
and develop them, their limits and their design are in [docs/research-client.md](docs/research-client.md).

- **Where:** http://127.0.0.1:8787, playground at `/playground`. `ops/serve.sh start|stop|restart|status`, from this
  repository. It runs from `build/install`, not from the release in `~/observatorio`, and nothing restarts it.
- **State:** on `main`, since pushed. That session only read the database.
- **Installed** since, with the integration above.

### What the shared storage code means for ingestion
The code of the engine, the connectors and the scheduler did not change. `PostgresKnowledgeStore` did: `logs`, which
ingestion classifies against, now shares its queries with a form for many series, and transactions run suspending
blocks. No migration, table or privilege changed. Checked on 2026-12-30:

- `fullTest` passes with the restricted role: 691 unit tests and 72 with PostgreSQL, none skipped. They
  include ingestions killed at each stage and resumed.
- The installed release and the new code gave the same `logs`, findings and quarantine for all 14,297 series
  (1,739,450 periods) of the live database, in the same time.
- Both also gave the same `report`, line by line: what is missing, due or unchecked in every series.
- A real ingestion has since been run and checked: see the integration above.

### Tests that need PostgreSQL
They write only throwaway schemas in `observatorio_test`. The owner allowed them on 2026-12-30 for that database;
[CLAUDE.md](CLAUDE.md) otherwise forbids changing databases. The defaults write temporary files outside the
repository, so point `JAVA_TOOL_OPTIONS` at `-Djava.io.tmpdir=$PWD/data/test-tmp -XX:-UsePerfData`.

### Open
- Firefox and WebKit run under Playwright write a preference file each to `~/Library/Preferences`, whatever their
  home is set to. Use Chromium only, unless the owner allows it.
- 54 retrievals have `file:` addresses with a path on this machine. The client shows them as provenance.
- Some SEADE growth rates are stored with the transformation `NONE`, which is a matter for ingestion.
- Vintages, withdrawn and ambiguous values are tested only with synthetic data. Real corrections by a source now exist, and the client shows both values.
- Not tested: Safari itself, screen readers, touch.

## Session update, 2026-12-30 (overnight campaign) — from 12 series to 14,297

An eight-hour autonomous session with subagents built connectors for most of the source inventory, ingested their
history and verified it. Nothing was pushed. No sudo, no change to PostgreSQL's configuration or to the LaunchAgent,
nothing deleted. The morning report, with what was verified and how, is `~/observatorio/overnight/morning-report.md`;
the running log is `~/observatorio/overnight/progress.md`; research notes and sample files for every source are in
`~/observatorio/overnight/research/`.

### Current state
- **Commit:** the one that adds this section, on top of `29dfe9c` (the last change to code; the final full run
  was made on that build). 96 local commits after `5eb6a7c`. Working tree clean. Not pushed.
- **Installed release:** `~/observatorio/app/current`, built from that commit by `ops/install.sh`.
- **Database `observatorio`:** 14,297 series in 98 datasets, 14,274 with data; 1,748,433 revisions,
  5,681 retrievals (artifacts), 1,028 findings, 551 quarantine rows. Migrated to V003 (backup taken
  first: `~/observatorio/backups/2026-12-30T04-10-37Z`).
- **Series without data, on purpose:** 22 `anp-gas-available-*` (held back: decision 14) and `anp-price-gnv-uf12`
  (the ANP states no GNV price for Acre).
- **Tests:** `fullTest` passes, restricted-role tests included.
- **Nightly run:** a run that names no series plans 429 first requests (limit 500) and took 14 minutes with
  nothing to change (06:58–07:12: 445 requests, 429 groups, 1,291,149 values unchanged, nothing new or revised).

### Coverage by dataset (current values, first and last period)

| Dataset | Series | Values | First | Last |
|---|---|---|---|---|
| `aneel-capacity-by-state` | 27 | 1,777 | 2006-12 | 2026-09 |
| `aneel-capacity-by-type` | 8 | 516 | 2001-12 | 2026-09 |
| `aneel-tariff-flags` | 1 | 143 | 2015-01 | 2026-11 |
| `anp-fuel-prices` | 196 | 28,356 | 2013-01 | 2026-11 |
| `anp-fuel-sales` | 216 | 95,688 | 1990-01 | 2026-11 |
| `anp-production` | 142 | 40,414 | 1997-01 | 2026-10 |
| `anp-trade` | 66 | 21,318 | 2000-01 | 2026-11 |
| `bcb-payments` | 40 | 4,476 | 2002-04 | 2026-11 |
| `bcb-pix` | 24 | 681 | 2020-11 | 2026-11 |
| `bcb-real-estate` | 39 | 5,167 | 2014-04 | 2026-09 |
| `bcb-sgs` | 715 | 303,643 | 1971-01 | 2027-01 |
| `bndes-disbursements` | 35 | 13,299 | 1995-01 | 2026-09 |
| `conab-grain-series` | 990 | 42,592 | 1977-01 | 2027-01 |
| `epe-electricity-consumption` | 285 | 76,914 | 2004-01 | 2026-11 |
| `ibge-sidra (all tables)` | 7,042 | 193,727 | 1970-01 | 2026-11 |
| `ipea-ipeadata` | 45 | 12,721 | 1940-07 | 2026-11 |
| `mdic-comex-monthly` | 220 | 79,186 | 1989-01 | 2026-11 |
| `mds-bolsa-familia` | 168 | 21,756 | 2004-01 | 2026-11 |
| `mds-cadunico` | 336 | 35,840 | 2012-08 | 2026-11 |
| `memp-mapa-de-empresas` | 108 | 567 | 2026-05 | 2026-10 |
| `mps-aeps` | 156 | 14,976 | 2018-01 | 2025-12 |
| `ons-daily-inflow-energy` | 16 | 157,744 | 2000-01 | 2026-12 |
| `ons-daily-load` | 4 | 39,424 | 2000-01 | 2026-12 |
| `ons-daily-stored-energy` | 12 | 118,308 | 2000-01 | 2026-12 |
| `ons-weekly-marginal-cost` | 16 | 18,352 | 2005-01 | 2026-12 |
| `rfb-collection` | 43 | 14,719 | 1994-07 | 2026-11 |
| `rfb-collection-by-state` | 675 | 194,694 | 2000-01 | 2026-10 |
| `seade-gdp-monthly` | 24 | 6,936 | 2002-01 | 2026-09 |
| `seade-gdp-quarterly` | 28 | 2,680 | 2002-01 | 2026-04 |
| `senatran-frota` | 252 | 13,104 | 2014-01 | 2026-10 |
| `stn-cofog-gg` | 11 | 165 | 2010-01 | 2024-01 |
| `stn-ctb` | 8 | 128 | 2010-01 | 2025-01 |
| `stn-dpf-stock` | 12 | 3,162 | 2000-12 | 2026-10 |
| `stn-efgg` | 162 | 4,792 | 2010-01 | 2026-04 |
| `stn-rmd` | 69 | 17,428 | 1999-12 | 2026-10 |
| `stn-rtn` | 223 | 55,605 | 1997-01 | 2026-11 |
| `stn-siconfi-dca` | 567 | 5,615 | 2013-01 | 2025-01 |
| `stn-siconfi-dca-capitals` | 676 | 6,184 | 2013-01 | 2025-01 |
| `stn-siconfi-dca-union` | 17 | 182 | 2013-01 | 2025-01 |
| `stn-siconfi-rgf` | 270 | 2,185 | 2015-01 | 2025-01 |
| `stn-siconfi-rgf-capitals` | 260 | 2,086 | 2015-01 | 2025-01 |
| `stn-siconfi-rgf-union` | 6 | 61 | 2015-01 | 2025-01 |
| `world-bank-pink-sheet` | 87 | 63,435 | 1960-01 | 2026-11 |

SIDRA is 100 or so tables counted as one line. Services, addresses and the rules of each source are in
[docs/sources-and-policies.md](docs/sources-and-policies.md); the state of each inventory package is in
[docs/sources/README.md](docs/sources/README.md) and `docs/sources/queue.json`.

### What changed in the engine
- **Kinds of series:** scheduled days (SGS 432), monthly, quarterly and yearly SGS and SIDRA series, SIDRA
  classifications, states and listed municipalities, a spreadsheet reader, ZIP members, pages followed to files.
- **`onRequest`:** a part or some of its series are left out of a run that names no series. This is how the
  500-request limit is kept: see the list below. **Nothing refreshes these series unless someone names them.**
- **`askedOnce`:** needs of one distribution that ask for the same addresses are asked for once.
- **Classifier:** a quadratic step removed; a 190,000-value file is classified in seconds, not minutes.
- **Clock and caches:** the clock check accepts the two ways caches state the present; an older copy than one
  captured before is refused when its bytes differ; `x-varnish-age` is kept with each retrieval.
- **Resumption:** a run concludes what any service left captured, and a failure there cannot stop the run.
- **`capture`:** keeps a file as an artifact with who acquired it, read by nobody (Mapa de Empresas workbooks).
- Two independent reviews of these changes found 16 defects between them; all but the ones listed under limits
  were fixed with tests. More reviews, of statistical meaning, found 26 (false zeros, misleading titles, a
  revision scope, estimates stored as observed): fixed, except source inconsistencies kept as served (decision
  28) and a unit that is part of identity (decision 36). Three independent audits
  re-read 340 sampled values and then 121,176 values from their artifacts: none differed.

### Ingested only when named (commands)
```shell
# States' accounts and fiscal reports (SICONFI): one request per state and year, so a span of years at a time
ops/observatorio.sh ingest $(ops/series-ids.sh stn-siconfi-dca) --from 2020-01-01 --to 2025-12-31
ops/observatorio.sh ingest $(ops/series-ids.sh stn-siconfi-rgf)
# The Union: 33 requests
ops/observatorio.sh ingest $(ops/series-ids.sh stn-siconfi-dca-union) $(ops/series-ids.sh stn-siconfi-rgf-union)
# Capitals: 364 and 312 requests, one run each
ops/observatorio.sh ingest $(ops/series-ids.sh stn-siconfi-dca-capitals)
ops/observatorio.sh ingest $(ops/series-ids.sh stn-siconfi-rgf-capitals)
# ONS inflow energy and marginal cost, SENATRAN fleet, social security yearbooks, closed IPCA/INPC tables
ops/observatorio.sh ingest $(ops/series-ids.sh 'ons-ena-%') $(ops/series-ids.sh 'ons-cmo-%')
ops/observatorio.sh ingest $(ops/series-ids.sh senatran-frota) --from 2026-01-01
ops/observatorio.sh ingest $(ops/series-ids.sh mps-aeps)
ops/observatorio.sh ingest $(ops/series-ids.sh ibge-sidra-1419) $(ops/series-ids.sh ibge-sidra-1100)
# SGS credit by state, by modality and rounds four to six (fiscal by level, balance of payments detail): one
# request per series. Their codes are `seriesOnRequest` in BcbSgs.kt; `ops/series-ids.sh bcb-sgs` lists all.
# Intrabank operations and contested Pix transactions
ops/observatorio.sh ingest $(ops/series-ids.sh 'bcb-payments-intrabank-%-count') $(ops/series-ids.sh 'bcb-pix-med-%')
# Ipea's own series (two requests a series) and SIDRA's yearly and census tables
ops/observatorio.sh ingest $(ops/series-ids.sh ipea-ipeadata)
ops/observatorio.sh ingest $(ops/series-ids.sh 'ibge-sidra-9510-%')   # likewise 9509, 9418, 1685, 202, 9923, 9929, 1757, 10441, 4093, 5436
# MDIC trade (its host omits an intermediate certificate, so curl fetches and the engine reads the inbox)
ops/acquire-comex.sh        # prints the ingest command for the 32 partner series; the others are in the nightly run
```
`ops/series-ids.sh` (new) prints the ids of a dataset or of a `LIKE` pattern. A run may make 500 requests: split
by years or by dataset when a group is larger.

### Known limits found tonight
- The stale-copy guard can refuse a page that differs on every rendering, or a good file served after a night's
  error page, until the cache renews it. The run reports the group as failed with that reason.
- CONAB: a crop year stays an estimate while the year after it is a forecast, so wheat of 2025 reads ESTIMATED
  until CONAB stops calling 2026 a forecast.
- An `OutOfMemoryError` while concluding a resumed group would stop every run until someone looks.
- `ops/observatorio.sh report` assesses every series, one at a time: about 11 minutes with 14,000 series, and a very
  long text. The nightly job runs it after each ingestion (`ops/ingest.sh`), so a night is about 25 minutes.
- Titles repeat between old and new IBGE survey tables (5603/10455, 1407/10653, 2715/10762, 1419/7060,
  1100/7063); the dataset tells them apart.
- Units of `bcb-payments`, `rfb-collection-by-state`, `anp-trade`, `bndes-disbursements` and `mds-*` come from the
  publishers' documentation, not from the files read.
- 26 findings a run say the capitals have no accounts for 2026 yet; about 170 say CONAB's files break area × yield
  = production, states ≠ Brazil or a region ≠ its states in some years (values kept as written).
- Yearly series with values only in census years (SIDRA 202) hold nothing in between; nothing claims absence.
- `~/observatorio/app` holds every release installed tonight (1.3 GB); old ones can be removed by the owner.
- 20 of the 40 files in the Mapa de Empresas bulletins archive are script-challenge pages (`text/html`); the other 20 are the PDFs, captured later on 2026-12-30. Hashes in [acquired files](docs/sources/acquired-files.md).

### Decisions needed from the owner
1. **Nightly request budget.** A run may make 500 requests and the nightly one now plans 429 first requests (445 made), because `ingest` asks every source for its whole history every night. About two thirds of the series are therefore ingested only when named (most SGS rounds, SICONFI, the yearly and census SIDRA tables, ONS inflow and marginal cost, SENATRAN, the yearbooks, Ipea, trade by partner), and nothing refreshes them. Choose: a need-driven nightly run (ask only for what is due), a higher limit, or a second scheduled job. I changed neither the limit nor the scheduler.
2. **MDIC trade data needs a manual step.** `balanca.mdic.gov.br` omits its intermediate certificate. `ops/acquire-comex.sh` downloads with `curl` (which verifies) and records the acquisition; it is not in the nightly run. Alternative: allow the JDK to fetch missing intermediates (`com.sun.security.enableAIAcaIssuers`), which is a security setting and yours to decide.
3. **Figures that would be our own sums.** Approved in principle on 2026-12-30, if the recipe, inputs, scope and completeness are explicit and the result cannot be taken for a stated figure: [proposed rules](docs/proposals/derived-observations.md). Two connectors, `Anac.kt` and `TreasuryTransfers.kt`, predate the rules. They are on `main` but switched off, and must be reworked before they are used.
4. **Licences that forbid derivatives.** gov.br sites of the Receita Federal, MDIC, ANP, MEMP and MTE state CC BY-ND 3.0. Reading and storing is done; republishing transformed data needs your decision. SEADE, the MDS tool, SICONFI and the CTB state no licence. Two committed test fixtures are the Receita's real workbooks.
5. **MDS route.** Bolsa Família and Cadastro Único are read from the VIS DATA tool's JSON output, addressed by table tokens taken from its catalogue. It is public and unauthenticated but not a documented API. Accept or drop.
6. **Period conventions still open.** Focus expectations (not ingested); PNAD moving quarters (not read); IPCA-15, which IBGE labels with a calendar month but publishes about the 25th, so the engine holds each month until it ends; the yearly population estimate, held until January for the same reason.
7. **Past editions as vintages.** 86 past RTN workbooks are kept as files. Reading them as what was known at the time needs the `VERSION_AVAILABILITY` claim in the engine.
8. **SIDRA's `-`.** IBGE means zero; the reader records missing. Decide before crop tables are added.
9. **Series identity choices made tonight that cannot change later.** Fiscal ratios of the states are split where the denominator's definition changed (personnel 2016/17, debt 2019/20); SICONFI revenue series are split at the 2018 reclassification; ANEEL capacity is `IRREGULAR` in frequency; SEADE's "12 months on the previous 12" has no transformation of its own; the monthly Pix series live in dataset `bcb-payments`; indicator id `credit-interest-nonearmarked` names the total rate (a misnomer kept). If any is wrong, the fix is a new series, not an edit.
10. **Mapa de Empresas history.** Decided on 2026-12-30: bulletins and panel reconstructions are separate series. The panel is not a complete historical count ([why](docs/sources/acquired-files.md#mapa-de-empresas)). Publication outside is not approved.
11. **Novo CAGED.** Nine workbooks kept, unread: every month from January 2020 to May 2024. Later ones are only on Google Drive. Open: whether a person downloads one recent workbook, which needs [larger files](docs/proposals/large-artifacts.md). Publication outside is not approved.
12. **Still pending from before, untouched:** DataJud, Serasa, FGV, FipeZAP, FRED.
13. **A bimonthly frequency.** The states' budget execution reports (RREO) are bimonthly and cumulative within the year. The model has no such frequency, and no transformation for an amount accumulated in the year (the year-to-date one is used for percentage changes). Both become part of a series' identity. Not built; a full history is 1,800 requests or more, so it would be on request.
14. **The ANP's "available gas".** Read but held on request: the ANP's dictionary does not define it, 678 cells are negative, and it differs from production less reinjection, flaring and own use in 344 of 7,015 state-months. Keep, or drop.
15. **CONAB's crop year.** Stored under the second year of the safra (1976/77 is 1977), from the bulletins' tables, not from a stated rule. Changing it later means new series.
16. **SENATRAN's gaps.** Most months of 2015–2023 are `.xls` or `.rar`. A reader for the old Excel format would fill many of them; it is a new parser, so yours to approve.
17. **Stale copies from caches.** The engine now refuses an answer older than one it captured before when the bytes differ. If a publisher legitimately serves two editions from one address this will show as a failed group naming the reason.
18. **Income at the latest year's prices (SIDRA 7533).** IBGE restates the whole history every year at the new year's prices. It is stored as plain reais with that in the title; each yearly release will revise every value. Accept, or drop the series.
19. **BNDES.** Only the three open CSVs (ODbL) are read; they state no national total, and none is summed. A workbook on the BNDES site states the total and subsectors but shows "all rights reserved" and changes address every edition. Current-year figures are provisional by that workbook's footnote; they are stored as observed.
20. **Capitals' fiscal accounts.** A full history is 676 requests, so it takes two runs by name (accounts, then reports). Like every on-request group, nothing refreshes it.
21. **A kind that changes with the calendar.** CONAB's latest unmarked crop year is stored as an estimate for as long as the year after it is a forecast (changed tonight after the third review; before, it became observed on 1 January). When CONAB drops the forecast mark the kind changes with the same value, which the engine records as a revision. Either accept, or give the engine an outcome of its own for "same value, kind changed".
22. **General government statistics** (Treasury, GFSM 2014) are read from two publication pages that state no licence. Percent-of-GDP lines and quarterly state and municipal figures were left out.
23. **Metropolitan regions.** IBGE's regional inflation covers ten metropolitan regions and six municipalities. The model's geography has country, state and municipality only, so only the six municipalities are held. Adding a metropolitan-region scheme is yours to decide (IBGE calls the level "metropolitan region until 2020, and municipality": what the areas are from 2021 needs settling first).
24. **The nightly plan is at 429 of the 430 first requests the test allows** (a run may make 500; pages that lead to files add about a dozen). Anything more must be on request until decision 1 is taken.
25. **Social security yearbooks** run about a year behind; the monthly bulletin (two months behind) exists only as legacy `.xls` and PDF. An `.xls` reader would also fill SENATRAN's gaps (decision 16).
26. **Hourly data.** The ONS states generation by source (hydro, thermal, wind, solar) by subsystem only by the hour. The engine keeps checks and absences by day and no source uses hours; the ONS's dictionary does not say whether a timestamp starts or ends its hour, and the 2018 file has rows for an hour that daylight saving skipped. Not built. Decide whether an hourly calendar is worth it (proposal: from 2020, on request).
27. **Trade by partner** is in US$ million (as the MDIC states it there), unlike the other trade series in US$; the ids say so. The MDIC's links for Mercosur and ASEAN are broken on its page. No weight by partner is stated; the ComexStat API could give it (the fetcher can POST), not examined.
28. **Source inconsistencies found by the third review, kept as served.** Gross external debt (SGS 3684) disagrees with its own breakdowns in 2017 Q3, 2017 Q4 and 2018 Q2 (by up to US$ 20 billion), and floating + fixed (21543 + 21544) fall short of the total from 2023; `mdic-comex-exports-net-kg-cgce-999` states 24 billion kg in August 2022 for US$ 2 million (the national weight spikes with it); CONAB's North region has a yield of 13,784 kg/ha and a first-harvest maize area of 3.8 in 2004 against its states' sums. Decide whether such cells get a finding rule, a quarantine, or stay as they are. Regions are not yet checked against their states.
29. **Real income and wage bill (SIDRA 5436, 5606) are restated whole at every release** (reviewer's knowledge of PNAD Contínua; not confirmed in the table's metadata). They are now re-read whole; each release will therefore revise every quarter. Decide whether a price-base dimension or vintage is wanted instead.
30. **SCR.data (credit registry panel).** Rows only, no stated totals; yearly ZIPs of 57–180 MB (2.07 GB in all, rewritten several times a year). Decide (a) whether sums over its rows may be published as derived series (decision 3), and (b) whether to preserve the raw files, which needs a capture limit above 32 MiB with streaming. Note in `~/observatorio/overnight/research/scr-data.md`.
31. **CONFAZ state taxes.** Approved where the licence is established. That is the CNAE workbooks from 2024 (CC BY, dados.gov.br). The sector workbook for 1997–2023 states no licence of its own, and needs the `.xls` reader. Two separate sets of series.
32. **Size of the catalogue.** The company register by CNAE section and state (9510, 9418) added 3,618 series with three years each. They are stated figures and on request; say if such fine cuts are not wanted and they stay un-refreshed (series cannot be deleted, only left).
33. **Ipeadata.** Terms found: "de uso público… desde que o Ipeadata seja citado" (no named licence). The real minimum wage and the constant-price series are restated at every release (about 1,000 revisions a month for the minimum wage): keep as revisions, or model the price base. Whether to schedule these 45 series (90 requests) monthly. Three seasonally adjusted series are named "2002 = 100" but behave as 2012 = 100 and were recorded so: confirm.
34. **Two counts of companies.** SIDRA 9418 gives 10,607,110 companies and organisations for 2024 and 9509 gives 11,222,295 active ones; the difference was not explained (methodology unread). They are kept as different indicators.
35. **Livestock surveys.** Eggs are read from SIDRA 7524, not the closed 915 (which differs from it in 21 quarters from 2008). Brazil only, because SIDRA's `-` (decision 8) matters for states. The nightly plan is now 429 of 430 first requests: nothing more fits without decision 1.
36. **Unit of Ipea's inflation by income bracket and ICTI change** (`ipea-dimac12-inf1`–`inf6`, `ipea-dimac12-icti2`): ingested as `percent-per-month`, while IPCA, INPC and the cores use `percent` for the same kind of change. The unit is part of a series' identity and cannot be changed in place; decide whether to leave it or to supersede the seven with new ids.
37. **Ipea's capital stock, depreciation and investment** (`ipea-dimac-cf*`) are Ipea's estimates stored as OBSERVED; its monthly labour estimates were changed to ESTIMATED tonight ("estimativas não oficiais"). Decide whether model-based series of a producer should all be ESTIMATED.
38. **Duplicate identity tuples outside tonight's last rounds** (found by the fourth review, not investigated): 5 pairs in `rfb-collection` (such as `rfb-collection-total` and `rfb-collection-monthly-total`, two files of the Receita stating the same thing) and 56 pairs in `mds-cadunico` (half-wage against half-wage-2012-2023). Decide whether a distinguishing dimension is wanted.
39. **Coverage thresholds of the livestock surveys** (eggs: larger laying farms; hides: larger tanneries) are not in the descriptions because they were not verified at IBGE.
40. **The Union in SICONFI.** Personnel of 2015 and 2016 left out (the 2016 tables carry no label telling the Union from the territories it pays for); the other powers' reports and a consolidated personnel ratio not read; whether the executive report's debt annex is the Union-wide consolidated debt was not verified in the manual.
41. **Payment statistics.** Values of intrabank operations left out (the documentation names no currency); the quarterly field for boletos is described in the documentation as cheques and was read as boletos on the evidence of magnitudes; Pix fraud (MED) history before 2025 never answered; DOC and TEC read zero after February 2024, as served.
42. **Indicators of the newest payment series (identity, cheapest to change now).** (a) Four series of Pix held as a precaution (`bcb-pix-med-held-*`) and two of marked users and keys sit in the indicators `pix-med-count` / `pix-med-value` beside payer contestations; titles, names and descriptions now say what each is, but a separate indicator would need new ids. (b) Ten intrabank operations in units share `payment-transactions-count` with quarterly series in thousands that state the same quantities (book transfers = intrabank transfers; collections = convênios; direct debits); the relation is now in the description. Decide whether to supersede them with ids under their own indicators. (c) Values of intrabank operations could be added: the reviewer showed they are reais (they reproduce the documented R$ million columns within 0.04%), though the documentation names no currency.

### Next steps, in order of value
1. Decide 1 (need-driven nightly run): it removes the request ceiling that put a third of the series on request.
2. Decide 3 (derived sums), which unlocks ANAC, constitutional transfers and anything from microdata.
3. Decide 13 and 23 (bimonthly frequency; metropolitan regions): RREO and IPCA by metropolitan region are ready
   to build the day they exist.
4. An `.xls` reader (decisions 16 and 25): monthly social security bulletin, SENATRAN 2015–2023.
5. `VERSION_AVAILABILITY`, so the 86 past RTN editions become vintages.
6. Remaining inventory: CVM, RAIS, PNCP, INMET, ANA, state portals; Focus once its convention is set; SCR.data,
   IF.data and CONFAZ once decisions 3, 30 and 31 are made.

## Session update, 2026-12-30 — data coverage expanded

An autonomous session deployed the project on this machine (mise, not Homebrew) and expanded coverage from two
series to twelve, all read by the existing SGS and SIDRA services. No pushes. No sudo. No data deleted.

### Current state
- **Commit:** `725a621` (`Add credit and government-debt monthly series`). Working tree clean. Not pushed.
- **Three new commits** on `main` after `b899224`: `b9b025d` (FX + IPCA monthly/YTD), `19aa4c2` (monthly-SGS
  engine support + household debt), `725a621` (credit + government debt).
- **Database `observatorio`:** 12 series, 21,740 observations and revisions, 168 artifacts (all intact, 0 lost),
  0 quarantined. Revision fingerprint `21740 | bc1eacb0011014a577c7d5e6533e3524`.
- **Tests:** `fullTest` green, including the 20 restricted-role tests. **Idempotency:** a re-run reports only
  `unchanged`, 0 findings. **Provenance:** `verify` reports every artifact intact.

### Implemented series and historical coverage (all BCB SGS daily/monthly and IBGE SIDRA monthly, national)
| Series | What | Period kind | Coverage | Values |
|---|---|---|---|---|
| `bcb-sgs-11` | Effective Selic | business-daily | 1986-06-04 → 2026-12-29 | 10,170 (+314 UNKNOWN pre-2017) |
| `bcb-sgs-1` | BRL/USD selling rate | business-daily | 1994-07-01 → 2026-12-29 | 8,155 |
| `bcb-sgs-29037` | Household debt / income | monthly | 2005-01 → 2026-10 | 262 |
| `bcb-sgs-29034` | Household debt service ratio | monthly | 2005-03 → 2026-10 | 260 |
| `bcb-sgs-20539` | Credit balance (R$ mn) | monthly | 2007-03 → 2026-11 | 237 |
| `bcb-sgs-20622` | Credit / GDP (%) | monthly | 2007-03 → 2026-11 | 237 |
| `bcb-sgs-20714` | Non-earmarked credit rate (% a.a.) | monthly | 2011-03 → 2026-11 | 189 |
| `bcb-sgs-13762` | General govt gross debt / GDP (%) | monthly | 2006-12 → 2026-10 | 239 |
| `bcb-sgs-4513` | Public-sector net debt / GDP (%) | monthly | 2001-12 → 2026-10 | 299 |
| `ibge-sidra-1737-2265` | IPCA, 12-month (%) | monthly | 1980-12 → 2026-11 | 552 |
| `ibge-sidra-1737-63` | IPCA, monthly (%) | monthly | 1980-01 → 2026-11 | 563 |
| `ibge-sidra-1737-69` | IPCA, year-to-date (%) | monthly | 1980-01 → 2026-11 | 563 |

Every endpoint was verified live on 2026-12-30 and values spot-checked against the source. Covers P0 interest
rates, exchange rate, inflation, household debt, credit, and government debt. Revenue and expenditure remain open.

### Architectural change this session
- **SgsService now reads monthly series** (first-of-month dated) as whole months, not single days; a value dated
  any other day is refused (`bcb-sgs.monthly`). This removed the landmine that blocked every monthly SGS series.
  A series is marked monthly via the new `monthly` set on `SgsService`; the Portfolio uses one `monthlySgs()`
  descriptor helper. See `connectors/.../SgsService.kt` and `Portfolio.kt`.
- **`KilledProcessTest` decoupled from the live catalog:** it now pins the two canonical series, so adding series
  no longer changes its request/group counts. Do this for any future engine test that drives the real Portfolio.

### Investigated but NOT implemented (with blockers)
- **SGS 13982 — international reserves (daily, US$ mn):** verified, but 404 before its (≈2000s) start; deferred
  only to pin the start date. Trivial to add (daily, existing service).
- **SGS 432 — Selic target (daily):** publishes *future* calendar days (to 2027-01-27). Needs a `SCHEDULED`
  release stage first, or future days would be stored as `RECORDED`. Do not add before that.
- **Government revenue & expenditure (P0):** central-government primary revenue/expenditure are published in the
  Treasury RTN as **XLSX**; needs the spreadsheet reader (JDK ZIP+XML, no new library). Check whether any usable
  aggregates exist in SGS monthly first.
- **BCB SGS transient HTML-200 under burst load:** rapid back-to-back requests occasionally get a 200 with an
  HTML error page; the engine correctly sets the group aside and the next run repairs it (observed and recovered
  this session). Not a bug. Pace requests (the campaign's 1 req/s, one host at a time).

### Deployment and scheduled ingestion on this machine
- **PostgreSQL 18.7 via mise** (not Homebrew). Running cluster, data dir `~/.local/share/postgres/18`, listens on
  `localhost` only. pg_hba already requires scram over TCP — **not changed**.
- **Config:** `~/.config/observatorio/config.env` (no secrets). `PG_BIN=~/.local/share/mise/installs/postgres/18/.mise-bins`,
  `JAVA_HOME=~/.local/share/mise/installs/java/temurin-21`. Passwords in `~/.pgpass` (0600).
- **Roles/DBs:** owner `observatorio`, runtime `observatorio_app`; databases `observatorio`, `observatorio_test`.
  Drill DBs `observatorio_drill`, `observatorio_recovery_drill` and one backup under `~/observatorio/backups/` are
  kept on purpose.
- **Scheduled ingestion:** user **LaunchAgent** `~/Library/LaunchAgents/org.observatorio.ingest.plist`, nightly
  **22:30**, loaded in `gui/$(id -u)` (no sudo, no system daemon). **It only fires while the user is logged in and
  the Mac is awake (caffeinate).** The `render-launchd.sh`/`brew services`/`/Library/LaunchDaemons` path in
  `docs/deployment.md` does NOT apply here. To pause: `launchctl bootout gui/$(id -u)/org.observatorio.ingest`.
- A running progress log and morning report for this session are in `~/observatorio/overnight/` (outside the repo).

### Exact commands
```shell
# Ingest (bounded; writes a run log, report and verify; appends runs/history.tsv)
ops/ingest.sh                       # or: ops/ingest.sh --detach   (survives logout)
ops/observatorio.sh ingest          # the raw command (no wrapper)

# Tests (the env var runs the 20 restricted-role tests too; without it they are skipped)
OBSERVATORIO_TEST_RUNTIME_DATABASE_URL='jdbc:postgresql://localhost:5432/observatorio_test?user=observatorio_app' \
    ./gradlew --parallel fullTest

# Verification and reports
ops/observatorio.sh verify          # artifact integrity
ops/observatorio.sh report          # per-series state and coverage
column -t ~/observatorio/runs/history.tsv

# After changing connector code: rebuild the release and re-point current
ops/install.sh && ops/observatorio.sh migrate && ops/doctor.sh

# One-off query against the graph
ops/observatorio.sh query '{ economy { exPostRealInterestRate(month: "2026-11-01") { realPercent } } }'
```

### Remaining P0 / P1, by relevance and feasibility
1. **Money & more credit (trivial now, monthly SGS):** M1/M2/M4 (27791/27810/27815), corporate credit
   (20540/20632/20718/21083/21086/20787), whole-market spreads (20783/20786). Config-only; backfill + verify.
2. **Reserves 13982** (pin start) and **Selic target 432** (after a `SCHEDULED` stage). External sector + policy.
3. **Government revenue & expenditure (P0):** build the spreadsheet reader, then Treasury RTN. Also unlocks SINAPI
   and EPE later.
4. **Raw-capture command** (store a file as an artifact without a parser): unblocks wave 0's overwrite-prone files
   (Mapa de Empresas, May–Oct 2026 only) and any AI-acquired `file:` request.
5. **SIDRA classifications** → GDP by sector, IPCA groups, retail/industry; then states/municipalities, then
   quarterly/yearly. These open most of wave 1–2.

### Decisions
- **Approved this session:** use mise for PostgreSQL; a user LaunchAgent (no sudo); keep the drill DBs and backup;
  expand P0 coverage now; an agent may *acquire* hard sources (as `file:` bytes) but must never *author*
  observations. See [[ai-assisted-acquisition]] in the agent's memory.
- **Still needed from the owner:** the five in [the owner's open decisions](#the-owners-open-decisions) below
  (DataJud terms, the private publishers, FRED key, the Focus convention, the campaign limits); and whether to
  raise the per-run limits (500 req / 2 h) for a longer backfill.

### Recommended next steps for a multi-hour autonomous session
Work in small commits, each with `fullTest` passing; pace requests to BCB. Order: (1) money + corporate/market
credit monthly series — fast, high value; (2) reserves 13982 and the `SCHEDULED` stage then Selic target 432;
(3) the spreadsheet reader → Treasury RTN for revenue/expenditure; (4) the raw-capture command for wave-0
overwrite-prone files; (5) SIDRA classifications. Backfill and verify (provenance, idempotency, value spot-checks)
after each. For browser-only / discovery sources, acquire as `file:` artifacts — never transcribe numbers.

## What this is

An executable knowledge graph of the Brazilian economy: Kotlin, Viaduct 3.0.0, PostgreSQL, and raw artifacts kept by
hash. It should let people and agents examine claims about the economy (recession, boom, fiscal pressure) through
many independent signals, each traceable to the bytes a source served and to when we saw them. There is
deliberately no single crisis score.

**UrbanMesh** is a possible later system for urban and economic intelligence. This project is independent of it. It
tests patterns that UrbanMesh might reuse: source services without I/O, evidence and provenance, append-only time,
offline recovery, and domains composed in one graph. What is proven here holds for scalar time series only, not for
places, networks or registries.

**The Mac mini** is to be a persistent data node that need not always be on. Two principles follow. Offline
first: being off for weeks loses nothing that sources still serve. Self-healing: every run derives what
is missing from the data itself, so the next run repairs what the last one left.

## Where things stand

| Part | State |
|---|---|
| Model, time and evidence rules, PostgreSQL and artifact stores | Done |
| Source contract, publication policies, assessment | Done. `assess()` only reports, it does not decide what to fetch |
| Engine: capture, classify, quarantine, commit, resume | Done |
| Connectors | 30 or so source services for 18 publishers: see [docs/sources-and-policies.md](docs/sources-and-policies.md) |
| Series ingested | **14,297** after the overnight campaign of 2026-12-30 (was twelve). See the update at the top |
| Commands | `migrate`, `ingest`, `report`, `verify`, `query`, `sample` |
| Restricted runtime role, deployment scripts, backup and restore | Done and rehearsed, not yet used on the Mac mini |
| Source inventory of 50 packages | 18 verified end to end, 11 partly covered, 13 blocked: [docs/sources/README.md](docs/sources/README.md) |
| Scheduling, alerts, HTTP, MCP, frontend | Not started |

### The supervised experiment, 2026-12-29

| Check | Result |
|---|---|
| Backfill | 10,734 values, 1979 to 2026, 6 requests, 12 s. No findings, nothing quarantined |
| Repeated twice | Identical bytes. No revision or evidence added, only checks |
| Values against raw artifacts | All 10,734 match, checked by a separate script |
| `kill -9` four times during a real backfill | The history ended identical to the uninterrupted one |
| Offline | Failed in about 12 s, touched nothing, recovered on the next run |
| Viaduct on PostgreSQL | Real rate for November 2026 is 8.9006%, as with the sample. Evidence leads to the stored artifact |

The deployment rehearsal repeated it the same evening on an empty database, as the restricted role, and got the same
10,734 values. Two more `kill -9` during that backfill, and a restored backup, gave the same history too.

**Not shown by any of this:** a real revision, a run longer than seconds, or a run without supervision.

## Read

| Document | For |
|---|---|
| [Architecture](docs/architecture.md) | Modules, storage, domain model |
| [Temporal and evidence semantics](docs/temporal-and-evidence.md) | The rules everything rests on |
| [Decisions, limitations, open questions](docs/decisions.md) | Why things are as they are |
| [Ingestion](docs/ingestion.md) | The engine. Section 15 is what was built, and wins over the rest |
| [Source services and policies](docs/sources-and-policies.md) | Before writing a connector |
| [Deployment](docs/deployment.md) | Install, run, back up, restore, credentials, approvals |
| [Source inventory](docs/sources/README.md), [`queue.json`](docs/sources/queue.json) | The 50 packages in order, with access, terms and checks |
| [Campaign](docs/sources/campaign.md) | How to run the overnight ingestion, and its acceptance criteria |
| [Independent review](docs/reviews/2026-12-29-independent-review.md), [outcome](docs/reviews/2026-12-29-review-outcome.md) | Claude Fable's critique, what was decided, what stays open |
| [PostgreSQL on the development machine](docs/postgresql.md) | Only for that machine |

## Sequence on the Mac mini

Follow [deployment](docs/deployment.md). Commit nothing machine-specific. Stop at the first step that does not give the
expected result.

1. Clone or unpack the repository. Compare the commit with the departure report.
2. Install the dependencies. *(approval)*
3. Bootstrap PostgreSQL: require passwords *(approval)*, then create the roles and databases.
4. Install the release and apply the migrations.
5. Configure storage outside the repository. `ops/doctor.sh` must be all `ok`.
6. Run the complete test suite, including the tests of the restricted role.
7. Repeat the two-series experiment, supervised.
8. Verify provenance, idempotency, the Viaduct queries and recovery.
9. Back up, restore into a new database, compare.
10. Report to the owner. With a yes, install the `launchd` jobs *(approval)* and let the two series run for some nights.
11. Then work through the queue, starting with the priorities below.

## Priorities after that

1. **Certificate errors are retried as if temporary.** They should be permanent failures. Small, in `HttpFetcher`.
2. **Raw capture of files that publishers overwrite** (wave 0). Mapa de Empresas links only May to October 2026,
   and each month of delay may lose history for good. There is no command yet that captures without a parser.
3. ~~**SGS monthly periods**~~ — **done 2026-12-30** (monthly series are stored as whole months; off-first-day
   values are refused). Still open: **future days of series 432 as `SCHEDULED`**. Do not add series 432 before
   that, or its future target-rate days would be stored as `RECORDED`.
4. **SIDRA classifications, then states and municipalities, then quarters and years.** With the item above, these four
   open the 8 packages of wave 1.
5. **Alerts, and scheduled backups to another disk.**
6. Longer limits for a campaign: today 500 requests and 2 hours, one request at a time.
7. A spreadsheet reader. Nine packages need it, and the JDK's ZIP and XML parsers are enough.
8. Rolling quarters, cross-source checks, needs derived from `assess()`, reprocessing.

## Known defects and limits

- Certificate errors, as above.
- SIDRA rolling quarters are refused, because their codes look like months.
- Daily Selic before 2017 shows 314 weekdays without a value as `UNKNOWN`. Holidays are only trusted from 2017.
- `BankHolidays` ends in 2027 and is code.
- Holding only what we fetched: earlier `asOf` dates than a machine's first run return nothing.
- One failed source does not stop the others, but trouble with the database or disk stops the run.
- Library logs are discarded (`slf4j-nop`). Our own events are in `home/logs`.
- No credentials, FTP or 7z, and answers are held in memory up to 32 MB.
- Checks grow with each run, and reading a series slows with them. Not a problem yet.
- On the development machine, the 12 commits before the millisecond fix have finer times than the graph shows.

## Licences and access

Details for each package are in the inventory. **Most licences were not checked**, so check before redistributing.

| Finding | Sources |
|---|---|
| Open licence seen | BCB open data, Treasury RTN and debt, ANEEL (ODbL), ONS (CC BY) |
| Terms forbid commercial use and redistribution, and using it means accepting them | CNJ DataJud. Never called |
| No permission found to store or redistribute | Serasa, FGV, FipeZAP |
| Needs the owner's API key and a review of its terms | FRED/ALFRED |
| Refuses scripts. Do not work around it | São Paulo ITBI |
| Not reachable as tried | ANTT, ANA HidroWeb |

Corporate insolvency has no usable source yet.

## The owner's open decisions

1. May UrbanMesh become commercial? If so, leave DataJud out.
2. May FipeZAP, FGV and Serasa data be stored privately, without a permission we found?
3. Is FRED/ALFRED wanted?
4. For Focus: is the period the survey date, and the target year a dimension? Recommended, as the model stays as it is.
5. The campaign's proposed limits, in [the campaign](docs/sources/campaign.md).

## Rules for working here

[CLAUDE.md](CLAUDE.md) comes first: nothing outside the repository changes without the owner's word.

- One small commit per finished task, with `./gradlew --parallel fullTest` passing. **Never push without being asked.**
- Not allowed without approval: installing software, changing PostgreSQL's configuration, macOS settings, network exposure,
  or `launchd` jobs. Nor starting the campaign, MCP, or serving beyond 127.0.0.1.
- Never delete evidence: databases, artifacts, backups. Never edit a migration that has run.
- Passwords stay in `~/.pgpass`. Never print them, or put them in a URL, a file here or a log.
- The runtime connects as `observatorio_app`, never as the owner. Only `migrate`, backups and restores use the owner.
- Add no dependency, pool or infrastructure without a demonstrated need.
- `mise install` provides Java 21. Do not upgrade Kotlin past 2.3: Viaduct 3.0.0 accepts only 2.2 or 2.3.
- Use the Viaduct docs from the `v3.0.0` tag of `airbnb/viaduct`. Later docs describe another version.
- Keep the memory settings in `gradle.properties`. Repeated builds fail without them.
- Viaduct checks at startup that every `@resolver` has an implementation. Keep it that way.

## What the two sources returned on 2026-12-29

| Endpoint | Behaviour |
|---|---|
| `api.bcb.gov.br/dados/serie/bcdata.sgs.{code}/dados` | `dd/MM/yyyy` dates and string values. No publication date and no unit. 404 means nothing in this window, 406 a daily window over 10 years |
| Same, series 432 (Selic target) | Every calendar day, including future days up to 2027-01-27 |
| Same, series 11 (effective Selic) | Business days only, in percent per day |
| Same, `ultimos/N` | Not always in date order |
| `apisidra.ibge.gov.br/values/t/1737/...` | First array element is a header row. Months are `yyyyMM`. A future period gives only the header |
| `servicodados.ibge.gov.br/api/v3/agregados/1737/periodos` | A `modificacao` date per month. Many old months show a load date in 2008 |
