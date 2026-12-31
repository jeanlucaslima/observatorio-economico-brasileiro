# What the research could not answer, and what would answer it

Found while writing the December 2026 report. In order of what each would add to an answer, not of effort.
"Known" means checked; "to check" means nobody has looked.

| | Gap | Question it blocks | Route | State |
|---|---|---|---|---|
| 1 | No mark for a break in a series | Whether arrears rose or were only counted differently. Banks changed how long late loans stay on the books in January 2025, and the Banco Central put about 70% of the rise to June 2025 down to that. The graph shows one unbroken line | A finding or note attached to a series and a date, with its source. Small, in the engine | To design |
| 2 | Arrears by age, income and occupation | How much of the rise since 2025 is the new rule, and whose debts they are | SCR.data (ODbL, large files). [Streaming capture](../proposals/large-artifacts.md) is merged; sums over rows need [derived totals](../proposals/derived-observations.md) | Reader not built |
| 3 | Company failures | Whether credit stress has reached closures | Judicial recovery: Serasa is private, DataJud's terms forbid reuse. Openings and closures: the Mapa de Empresas has six months, and its past bulletins are kept, unread | No usable public source known |
| 4 | Formal jobs by state, and by sector after May 2024 | Where hiring stopped | Ministry's workbooks are on Google Drive, whose robots.txt forbids fetching. A person can download one and record it with `capture` | Needs the owner |
| 5 | Past editions | How far first estimates of GDP, jobs or the budget are revised, and what was known when a decision was taken | 86 Treasury bulletins are already kept; IBGE and Banco Central past releases to check | Needs `VERSION_AVAILABILITY` |
| 6 | State budgets within the year | Whether states' spending follows their revenue | SICONFI's bimonthly report | Needs a bimonthly frequency |
| 7 | Prices by metropolitan region | Whether purchasing power diverges between cities | IBGE table 7060, ready to read | Needs a geography scheme |
| 8 | Freight, ports and flights | An independent check on goods activity | ANAC (sums needed), ANTT, ANTAQ (its robots.txt refuses us) | ANAC waits on derived totals |
| 9 | Weather | Whether household electricity rose with incomes or with heat | INMET, to check | Not examined |
| 10 | Household income by bracket | Who carries the debt service | PNAD yearly tables by income class, to check | Not examined |

## Upkeep

- **On-request series grow old.** Two thirds of the catalogue, including everything added for this research, is read only when named. The nightly run
  has room for one more request. A run that asks only for what is due would remove the limit: decision 1 in the [handoff](../../HANDOFF.md).
- **Licences.** The report uses IBGE, MDIC, ANP, EPE and SICONFI, whose terms nobody has confirmed. Until then its figures stay out of this public repository.
- **Long daily series are cut at 10,000 periods** by one GraphQL answer. The Selic target from 1999 is over it: ask from a later date.
