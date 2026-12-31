# Files acquired on 2026-12-30, and what a connector needs to know

These files are kept through `capture` and read by nobody yet: no observation comes from them. The files themselves
are not in Git. Each has its SHA-256, page, address, time, filters, kind and licence in its `Acquisition`.
The staging copies and manifests are in `data/acquired/` on the owner's machine.

## What was registered

| Distribution | Files | Kind | Licence, and where it is stated |
|---|---|---|---|
| `mte-novo-caged-tables` | 9 workbooks, editions Aug–Oct and Dec 2023, Jan–May 2024 (the last two as .zip) | Data | CC BY-ND 3.0, footer of gov.br |
| `confaz-state-taxes-by-sector` | 1 `.xls`, 1997–2023 | Data | None on its own page. The dados.gov.br entry of the bulletin says CC BY, but links only the CNAE file |
| `confaz-state-taxes-by-cnae` | 2 workbooks, from 2024: the page's (June 2026) and dados.gov.br's (September 2026) | Data | CC BY, dados.gov.br entry |
| `bcb-ifdata-files` | 13 JSON: two lists of reports, and 11 files of quarter 2026-09 | Data | ODbL, BCB's open data catalogue |
| `bcb-ifdata-page-exports` | 1 CSV | Research sample: built by the page in the browser, never sent by BCB | ODbL, as above |
| `memp-mapa-de-empresas-bulletins` | 20 PDFs, every four-month edition from 2020-1 to 2026-2 | Data, as a publication | CC BY-ND 3.0, footer of gov.br |
| `memp-mapa-de-empresas-panel` | 5 workbooks: openings Apr 2020, Apr 2026 and 2010; closures 2018; opening time 2019 | Data, generated on request with our filters | CC BY-ND 3.0, footer of gov.br |
| `memp-mapa-de-empresas-documentation` | 1 PDF manual | Documentation | CC BY-ND 3.0, footer of gov.br |

External publication of anything read from the CAGED and Mapa files is **not approved**. See the terms below.

Not registered: the panel's openings of 1994–2000 (33,907,037 bytes, over the 32 MiB limit, and incomplete: see below).

**Unsuccessful responses.** The bulletins archive also holds 20 HTML pages, a script challenge the site gave the
engine on an earlier night. The tables are append-only, so they stay. Tell them apart by `content_type = 'text/html'`,
or by the hashes at the end of this page. The PDFs came later from the same addresses.

## Terms of the CAGED and Mapa files

What was read on 2026-12-30. This is a reading of the texts, not legal advice.

| Source | What it says | What it covers |
|---|---|---|
| Footer of both ministries' sites | "Todo o conteúdo deste site" is under CC BY-ND 3.0 | The site as a whole. Neither the files nor their pages state terms of their own |
| [Decree 8.777/2016](https://www2.camara.leg.br/legin/fed/decret/2016/decreto-8777-11-maio-2016-783082-normaatualizada-pe.html), art. 4, as changed in 2019 | Data made available by the federal executive are "de livre utilização" by society. § 1 allows free use of databases whose copyright belongs to the Union. § 2 obliges the publisher to name any third party that holds rights | Federal executive data in general |
| [Law 9.610/1998](https://www2.camara.leg.br/legin/fed/lei/1998/lei-9610-19-fevereiro-1998-365399-normaatualizada-pl.html), art. 7 § 2 and art. 87 | Protection of a database does not cover the data themselves. The holder controls the form of its structure: copying it, adapting it, distributing it | Any database |
| Open data pages of the MTE and the MEMP | Both define open data as free to use without licence restrictions. The MEMP's plan for 2025–2027 lists the Mapa, "conjunto de painéis", as a dataset opened in June 2026, and its repository links the monthly workbooks | The Mapa's panels and workbooks. The bulletins are not named. The MTE's plan names CAGED only in a poll on data not yet opened, so not its published tables |

- **Faithful extraction** (a figure copied with its period, place, unit and source) takes facts, which the law leaves
  unprotected, and the decree points the same way. This supports reading the files and keeping observations here.
- **Copies and adaptations** (redistributing a workbook, a translated or rearranged version of its tables, a bulletin's text
  or charts) are what the no-derivatives footer and article 87 reach. The decree seems to allow this for the Union's
  own databases, but it and the footer do not say the same thing.
- **Open:** no licence specific to either dataset was found, and dados.gov.br answers 401 to a plain client. Before publishing,
  ask the MTE and the MEMP (drei@memp.gov.br) in writing which terms apply. Derived figures, once they exist, must be marked as ours.

## Novo CAGED

- **Path.** Read the month pages under `…/estatisticas-trabalho/novo-caged/` on gov.br (list: `…/novo-caged/meses-anteriores`)
  and take the workbook's link from each. A plain client works. File names are irregular: do not build them.
- **Missing editions are not missing months.** Every edition restates the monthly series from January 2020.

| | State |
|---|---|
| Observation months held | January 2020 to May 2024, with no gap (the May 2024 edition has all 53) |
| Observation months not held | June 2024 onwards. The later workbooks are only on Google Drive, which is not fetched |
| Editions missing | Before August 2023 (January 2022 to April 2023 have pages, and the two links tried were dead; May to July 2023 are not listed); November 2023 (its page links October's file); June 2024 (dead link); July 2024 on (Drive) |
| What a missing edition loses | That vintage of the adjusted figures and wages, and its own month's Tables 1 to 4. Unadjusted flows never changed between the editions held |
| What would close the gap | Any one later edition should restate the whole series (inference from the nine held) |

- **Revisions.** Table 5 (unadjusted): flows fixed; stocks rebased for all 48 months in the January 2024 edition.
  Table 5.1 (adjusted) and Table 9 (real wages, deflated by INPC) change for nearly every month in every edition.
- **Reader traps.** 15 sheets. Tables 1–4 cover only the edition's month, twelve months and the year to date.
  Table 9 of August 2023 labels the months of 2023 as "/2022". Tables 7.1 and 9 use date serials in places; 8.1 uses "Mar/2024".
  January 2020 has four columns, later months five. Tables 8.x end with accumulated blocks. Negative municipal stocks are
  shown as zero but counted in the totals. December 2022 stock is the 2023 reference stock.
- The files are 28 to 31 MB, just under the limit.

## CONFAZ, Boletim de Arrecadação dos Tributos Estaduais

- **Path.** `https://www.confaz.fazenda.gov.br/boletim-arrecadacao/setor-economico` and `…/boletim-arrecadacao/cnae`
  link the workbooks. A plain client works. The names carry the extraction date: read them from the page.
  The Power BI panel and the old query form are not needed.
- **Read by `Confaz.kt`**, on request: `confaz-sector-…-ufNN` and `confaz-cnae-…-ufNN`. No national figure by month is stated in either file.
- **By sector, 1997–2023:** 324 months × 27 states = 8,748 rows. Old binary `.xls`, read by `Xls`.
- **In the sector file every amount is one column left of its heading.** The heading `id_usuario` stayed when its column went, so
  `va_icms_total` stands over the IPVA. Read so, 97% of the totals are the sum of their parts, and the figures are those of CONFAZ's old query pages.
- **Totals wrong in the file, kept as stated:** the overall total of Acre in 8 months of 1997 (some 20 times too high) and of Rio Grande do Sul in March 2013 (a hundredth).
  Acre gives its ICMS without sectors for most of 2000 to 2009.
- **Months that hold only part of the ICMS**, with a total that agrees: Santa Catarina in December 2024 and January, July and October 2025
  (R$ 25 to 71 million where 3.7 billion is usual), and Bahia in December 2024 (no trade, transport or communication).
- **Months that copy another to the cent**, such as Minas Gerais in March and April 2026. The reader reports each one.
- **By CNAE division, from 2024:** `.xlsx`. The page's edition reaches June 2026; the dados.gov.br one is newer (extracted
  3 September 2026) and says data to July 2026, with states pending, though it has rows to September.
- **Do not join the two.** The classification changed with the agreement that defines it (Convênio ICMS 98/96, then 205/2023).
- In the CNAE file row 1 holds sums of the rows a filter left visible, not a header. A month a state has not reported is a row of zeros. The page lists them as "pendência".
- The page's edition has Acre's 2024 and 2025 twice. The dados.gov.br edition has the columns of the ICMS total and of the overall total empty.
  States may correct any month at any time.

## BCB IF.data

- **Path.** Not Olinda, but the files the query page itself reads, under `https://www3.bcb.gov.br/ifdata/rest/`:
  `relatorios2025a2030` (2025-03 to 2026-09) and `relatorios2000a2024` (2000-03 to 2024-12, 100 quarters) list each quarter's files;
  `arquivos?nomeArquivo=<path>` returns one. **Take the path from the list**: `ifdata_2025_2030//202609/…` now, `ifdata/200003/…` before 2025.
  A wrong path answers success with the text "Erro interno - Internal error", so check that the body is JSON.
- **The totals on the page are calculated by the page.** Its code starts each cell at zero and adds the institution rows.
  Recomputing all 180 totals of the sample (18 groups × 10 columns) from its 1,388 institutions gave no difference.
  For the eight summable columns traced to the files, no entity carries a system-wide value. A total stored by us would be our own sum,
  marked as derived, though BCB does mark which columns may be added.
- **Files of a quarter.** `cadastro…_1009/1005/1006`: institutions (prudential, financial, individual). `dados…_1..5`: values.
  `info`: columns. `filtro`: groupings. `sel`: institution types. `trel…`: report layouts, not captured for 2026-09.
- About 2,000 entities in `dados` are in none of the three registers. Report them, do not drop them silently.
- **Coverage varies by report:** assets, liabilities and summary from 2000-03; capital 2000-12; credit from 2012; segmentation 2017-03.
  Accounts change in January 2025 (new Cosif). Each December the last four quarters are republished.
- The page shows R$ thousand; the summary's values in the files are in R$. "NI" is not reported, not zero. The Basel and fixed-asset ratios have no totals.

## Mapa de Empresas

Three different things, not to be spliced:

| | Earliest | What it is |
|---|---|---|
| Bulletins | First edition 2020, first four months. Its chart gives January–April totals back to 2010 | What was published at the time, from 2020 on. The totals for 2010 to 2019 are what the register said in 2020 |
| Panel: openings and closures by date | Filter starts in 1931 | **Today's register, sorted by date.** Not what was observed then |
| Panel: opening time | January 2019 | Earlier months are empty |
| Panel: active companies | None | Always today's stock, whatever dates are chosen |

- **The earliest genuine observations** are therefore January 2019 for opening time and the first 2020 bulletin for the
  rest. Older panel counts are reconstructions: the 2010 file has 4,932 EIRELI, a form created in 2011, and 1994–2000 has
  33,030 MEI, which did not exist. Legal nature, size, MEI and status are the company's current ones.
- **It is close to the bulletins, not equal.** April 2020: 190,342 openings and 59,736 closures in the panel; 189,878 and 58,623 in
  the bulletin. In the periods compared, the gap was about 0.1% to 1.9%.
- **Definitions** (the panel's manual and notes). An opening is a new CNPJ: headquarters, branches and MEI, without Inova
  Simples. Size is self-declared. Opening time is feasibility plus registration, in hours, without MEI, the user's own time, weekends and
  holidays. Its process changed in December 2025 (MAT), a break.
- **The exact population.** Each unit is a CNPJ registration, so a company's branches count apart (1,004,120 of the 26,144,755 active). The panel's filter lists 17 legal
  natures, of which 16 were read by name, and a bulletin's footnote agrees: individual entrepreneurs, limited companies, corporations, cooperatives, EIRELI, consortia, state and mixed companies, partnerships of
  several kinds and branches of foreign companies. Associations, foundations, public bodies, investment funds, simple partnerships and law firms are not in the list.
  Closed companies stay in the counts of openings. Over all dates (30 December 2026): 66,607,304 opened, 30,599,396 closed, 26,144,755 active. The other **9,863,153 are neither
  active nor closed** ("Outra": presumably unfit, suspended or void; the panel does not define it).
- **So it is not a complete historical count.** (a) Openings less closures is not the active stock, and overstates it by those 9.9 million. (b) A closure is dated when the register recorded
  it: February 2018 has 1,449,508, mostly defaulting MEI cancelled at once. (c) A company that changed to or from a listed nature enters or leaves the whole
  history (inference from the current attributes above). (d) Whether today's register still holds everything closed before 2020 cannot be tested from these sources. From 2020 on the
  bulletins show no loss: counts only grew slightly.
- **Rule:** bulletin figures and panel figures are separate series, never one. A panel series must be titled as a reconstruction from the register of its export date.
- **Larger selections work, up to Excel's row limit, and fail silently.** One month is about 23,000 rows and a year of openings 268,000.
  1994–2000 stopped at 1,048,565 rows with no warning: April 1995 equals the panel (47,471), April 2000 does not (32,048 against 40,692).
  Export **one year at a time**, and check the sum against the panel's own number.
- **Path.** A person or agent at a browser: panel page, "Exportar Dados", then the table's menu "Download as… > Data > Export".
  Each file is generated for the session at a temporary address, so this is repeatable but not a stable download.
- **Reader traps.** "-" is an unknown or foreign place. Month names are in Portuguese. In the opening-time file, feasibility is a number of hours
  and the other two are text ("1 dia(s) e  7 hora(s)", truncated to the hour). They are averages by municipality without the
  counts behind them: they cannot be averaged into states.

## Deferred

- **ANTAQ.** The robots.txt of `download.antaq.gov.br` and `aquarela.antaq.gov.br` disallows ClaudeBot, anthropic-ai and Claude-Web.
  No agent of ours may fetch there. A person may, or ANTAQ may give permission.
- **ANTT.** The portal resets the connection, in a real browser too.

## Hashes of the 20 challenge pages

```
193eb59a5cadc3d840b66ac63431fd2e9ea1e6f699a2309e9f2c4f86710d879d
1ebc360234d70303efa19854b9d272160a6a7dc80337c8ef4a266f5484fa1303
27517dcdcddc8bcd153f659fa5054491bd782ad355f1cc4510e1d6a15a5d95f8
29e2e1b1ce1aedb7486c40111deb66d0968a8463c402279c1ec97966cc890f62
37df44c5e567351c03fa15b30ac003cdcb056e60cf5b1f91c47d294b6afd2977
3f635d3af284e0016f8e91c767ba04ec62e4ecd73c78e343fa47abf31523445b
5103d2dd1999ab45539a0e02d3afde7cddb7c78a6c2dbca72237805627df735d
787f357a7e47d5297b5a5ce2deac406c804369a304bc4d683d3fcca8cd06667d
8a66da7d863803b756853334eebdb4ca1a245a0c22b7fe7e38c779fcd97fe3ef
8bca7c6ec0b79aebd4c230e48dcb328097b8c8171c44a6432d4af971fe6e226e
995196bebd71d43f913f244807ec6906f36f912950d481c0a0696d124b00a28d
9f653d5a77b2f7d328fb4bebcd13cc2512e6b1328b20b949a08f5436ad19fe47
c2980465744d70cf2c2ea76626c855ef2af7e193f1e3464a8c64fe2f23d38264
c4c8f046460736499395fc174fae762f12a166f5d15623827d724b2184941185
c4cda5c75447701ede729b2ffb986f420d5ac11864c61af2efb080caa4d64b43
cfd5aa04a8857d76d1a21ae24778a78c12afd411d37c2ce08987814cc2007f2b
d5cfc7563c183e82ac491322ce039ac9c737a21dce94c57656bdd33a469ca280
dd4ae6520a29b85bfe1c6aa8f95e81e161bdd24221dab081d7a1be2be7fae796
f12c30fe136a3654b8862cd652106700de20eb97db11ac42207fbdcea5e96b1f
f51809dbdd3920c049afc1b0b09ca6a6a3fe3a7648d4ecb7b638844fa0773e43
```
