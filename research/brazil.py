"""The tables behind the December 2026 report (see docs/research/README.md), from the graph. Usage: research/brazil.py [recordedBy] > tables.md

Give the `recordedBy` printed at the top of a set of tables to get the same ones again.
"""
import sys
from datetime import date, timedelta
from graph import *

RECORDED_BY = sys.argv[1] if len(sys.argv) > 1 else ask("{ catalog { recordingSpan { last } } }")["catalog"]["recordingSpan"]["last"]
UFS = {"11": "Rondônia", "12": "Acre", "13": "Amazonas", "14": "Roraima", "15": "Pará", "16": "Amapá", "17": "Tocantins", "21": "Maranhão",
       "22": "Piauí", "23": "Ceará", "24": "Rio Grande do Norte", "25": "Paraíba", "26": "Pernambuco", "27": "Alagoas", "28": "Sergipe",
       "29": "Bahia", "31": "Minas Gerais", "32": "Espírito Santo", "33": "Rio de Janeiro", "35": "São Paulo", "41": "Paraná",
       "42": "Santa Catarina", "43": "Rio Grande do Sul", "50": "Mato Grosso do Sul", "51": "Mato Grosso", "52": "Goiás", "53": "Distrito Federal"}


def sgs(code):
    return f"bcb-sgs-{code}"


def get(*ids):
    lines = fetch(ids, RECORDED_BY)
    return [lines[i] for i in ids]


def number(value, digits=1):
    return "–" if value is None else f"{value:,.{digits}f}"


def label(period, step):
    p = as_period(period)
    return {1: f"{p:%Y-%m}", 3: f"{p.year} Q{(p.month + 2) // 3}", 12: str(p.year)}[step]


def table(title, rows, periods, note=""):
    """`rows`: (name, line, digits)."""
    step = rows[0][1].step
    print(f"\n**{title}**\n")
    print("| |" + "".join(f" {label(p, step)} |" for p in periods))
    print("|---|" + "---:|" * len(periods))
    for name, line, digits in rows:
        print(f"| {name} |" + "".join(f" {number(line[p], digits)} |" for p in periods))
    if note:
        print(f"\n{note}")


def section(text):
    print(f"\n## {text}")


IPCA = get("ibge-sidra-1737-2266")[0]
GDP12 = get(sgs(4382))[0]  # Banco Central's GDP over 12 months, monthly


def growth():
    section("Growth")
    names = {"GDP": "", "Agriculture": "-c11255-90687", "Industry": "-c11255-90691", "Services": "-c11255-90696", "Household consumption": "-c11255-93404",
             "Government consumption": "-c11255-93405", "Fixed investment": "-c11255-93406", "Exports": "-c11255-93407", "Imports": "-c11255-93408"}
    lines = get(*("ibge-sidra-1621-584" + s for s in names.values()))
    quarters = ["2024Q3", "2024Q4", "2025Q1", "2025Q2", "2025Q3", "2025Q4", "2026Q1", "2026Q2", "2026Q3"]
    table("Volume, seasonally adjusted, % on the previous quarter", [(n, l.change(3), 1) for n, l in zip(names, lines)], quarters)
    table("Volume, seasonally adjusted, % on a year earlier", [(n, l.change(12), 1) for n, l in zip(names, lines)], quarters)
    gdp = lines[0]
    print("\n**Average growth a year between two quarters, GDP**\n\n| From | To | % a year |\n|---|---|---:|")
    for a, b in (("2002Q4", "2013Q4"), ("2013Q4", "2019Q4"), ("2019Q4", "2026Q3"), ("2022Q4", "2025Q1"), ("2025Q1", "2026Q3")):
        years = (as_period(b) - as_period(a)).days / 365.25
        print(f"| {a} | {b} | {((gdp[b] / gdp[a]) ** (1 / years) - 1) * 100:.2f} |")
    print("\n**Latest quarter against earlier levels (= 100)**\n\n| | 2013 Q4 | 2019 Q4 | Highest quarter | % below it |\n|---|---:|---:|---|---:|")
    for n, l in zip(names, lines):
        top = max(l.values, key=l.values.get)
        print(f"| {n} | {l[l.last] / l['2013Q4'] * 100:.1f} | {l[l.last] / l['2019Q4'] * 100:.1f} | {label(top, 3)} | {(1 - l[l.last] / l[top]) * 100:.1f} |")
    value, investment = get("ibge-sidra-1846-585", "ibge-sidra-1846-585-c11255-93406")
    table("Fixed investment, % of GDP, four quarters", [("Rate", investment.sum12().over(value.sum12(), 100), 1)], ["2013Q4", "2017Q4", "2021Q4", "2022Q4", "2023Q4", "2024Q4", "2025Q4", "2026Q3"])


HOUSEHOLD = {"Payroll loans, private workers": (20576, 21116), "Payroll loans, public servants": (20577, 21117), "Payroll loans, INSS": (20578, 21118),
             "Personal, not payroll": (20574, 21114), "Vehicles": (20581, 21121), "All card credit": (20590, 21129), "Overdraft": (20573, 21113),
             "Housing": (20612, 21151), "Rural": (20609, 21148)}


def households():
    section("Households and credit")
    months = ["2019-12", "2021-12", "2022-12", "2023-12", "2024-12", "2025-06", "2025-12", "2026-06", "2026-10", "2026-11"]
    codes = {"Debt, % of 12-month income": 29037, "Debt without housing, %": 29038, "Debt service, % of income": 29034, "of which interest": 29033, "of which repayment": 29036,
             "Rate on new credit, individuals, % a year": 20716, "Selic, month annualised, %": 4189, "Delinquency, individuals, %": 21084, "Delinquency, companies, %": 21083,
             "Delinquency, small and medium companies, %": 27703, "Delinquency, large companies, %": 27704}
    table("Debt, its service and its price", [(n, l, 1) for n, l in zip(codes, get(*map(sgs, codes.values())))], months)
    credit = {"Credit, total": 20539, "Credit to companies": 20540, "Credit to individuals": 20541, "New lending to individuals": 20633}
    lines = get(*map(sgs, credit.values()))
    table("Real growth over 12 months, %, deflated by IPCA", [(n, l.real(IPCA).change(12), 1) for n, l in zip(credit, lines)], months)
    contributions("2024-12", "2026-11")
    contributions("2025-06", "2026-11")
    total, rate, farm, late = get(sgs(20541), sgs(21084), sgs(20609), sgs(21148))
    rest = rate.of({p: (total[p] * v - farm[p] * late[p]) / (total[p] - farm[p]) for p, v in rate.values.items() if farm[p] and late[p] is not None and total[p]}, "", "")
    top = max(rest.values, key=rest.values.get)
    table("Delinquency of individuals with and without rural credit, %", [("All", rate, 2), ("Without rural credit", rest, 2)], ["2012-05", "2024-12", "2025-06", "2025-12", "2026-06", "2026-11"], f"Highest without rural credit: {rest[top]:.2f}% in {top:%Y-%m}.")
    income_and_consumption()


def income_and_consumption():
    """Wages, all disposable income, and what is left of it after debt service, beside consumption."""
    bill, income, service, consumption = get("ibge-sidra-5606-6293", sgs(29025), sgs(29034), "ibge-sidra-1621-584-c11255-93404")
    # Both monthly series describe the three months to their month, so the quarter's last month is the quarter.
    quarter = lambda l: Line({add_months(p, -2): v for p, v in l.values.items() if p.month % 3 == 0}, 3)
    income, service = quarter(income), quarter(service)
    left = Line({p: v * (1 - service[p] / 100) for p, v in income.values.items() if service[p]}, 3)
    rows = {"Wage bill (PNAD)": bill, "Disposable income (Banco Central estimate)": income, "The same after debt service": left, "Household consumption, seasonally adjusted": consumption}
    changes = {n: l.change(12) for n, l in rows.items()}
    table("Real income and consumption, % on a year earlier", [(n, l, 1) for n, l in changes.items()],
          ["2024Q1", "2024Q2", "2024Q3", "2024Q4", "2025Q1", "2025Q2", "2025Q3", "2025Q4", "2026Q1", "2026Q2", "2026Q3"])
    # Between different quarters of the year only the seasonally adjusted estimate compares.
    adjusted = quarter(get(sgs(29027))[0])
    adjusted_left = Line({p: v * (1 - service[p] / 100) for p, v in adjusted.values.items() if service[p]}, 3)
    print("\n**Growth to 2026 Q3 in all, seasonally adjusted, %**\n\n| From | Disposable income | After debt service | Consumption |\n|---|---:|---:|---:|")
    for a in ("2019Q4", "2022Q4", "2024Q4"):
        ends = [(l["2026Q3"] / l[a] - 1) * 100 for l in (adjusted, adjusted_left, consumption)]
        print(f"| {label(a, 3)} |" + "".join(f" {v:.1f} |" for v in ends))
    print("\n**Correlation of each with consumption** (changes over a year, so neighbouring quarters overlap)\n\n| | 2013–2019 | Quarters | Since 2022 Q3 | Quarters |\n|---|---:|---:|---:|---:|")
    *incomes, spent = changes.items()
    for n, l in incomes:
        (a, m), (b, k) = correlation(spent[1].since("2013-01").until("2019-12"), l), correlation(spent[1].since("2022Q3"), l)
        print(f"| {n} | {a:.2f} | {m} | {b:.2f} | {k} |")


def contributions(a, b):
    """The rise in the delinquency rate of individuals, by kind of loan: change of (share of credit × its own rate)."""
    (total, rate), lines = get(sgs(20541), sgs(21084)), get(*(sgs(c) for pair in HOUSEHOLD.values() for c in pair))
    print(f"\n**Delinquency of individuals, {a} to {b}: {rate[a]:.2f}% to {rate[b]:.2f}%**\n")
    print("| Loan | Share of credit, % | Own rate, start | Own rate, end | Contribution, p.p. |\n|---|---:|---:|---:|---:|")
    rows, explained = [], 0
    for i, name in enumerate(HOUSEHOLD):
        balance, own = lines[2 * i], lines[2 * i + 1]
        c = balance[b] / total[b] * own[b] - balance[a] / total[a] * own[a]
        explained += c
        rows.append((c, f"| {name} | {balance[b] / total[b] * 100:.1f} | {own[a]:.2f} | {own[b]:.2f} | {c:+.2f} |"))
    print("\n".join(text for _, text in sorted(rows, reverse=True)))
    print(f"| Other loans, by difference | | | | {rate[b] - rate[a] - explained:+.2f} |")
    print(f"\nBalance overdue: R$ {total[a] * rate[a] / 1e5:.0f} billion to R$ {total[b] * rate[b] / 1e5:.0f} billion.")


def prices():
    section("Prices, wages and interest")
    months = ["2021-12", "2022-12", "2023-12", "2024-12", "2025-06", "2025-12", "2026-06", "2026-09", "2026-10", "2026-11"]
    ids = {"IPCA": "ibge-sidra-1737-2265", "INPC": "ibge-sidra-1736-2292", "Food and beverages": "ibge-sidra-7060-2265-c315-7170", "Housing": "ibge-sidra-7060-2265-c315-7445"}
    monthly = {"Services": sgs(10844), "Administered prices": sgs(4449), "Core without food and energy": sgs(28751), "Families of very low income (Ipea)": "ipea-dimac12-inf1",
               "Families of high income (Ipea)": "ipea-dimac12-inf6"}
    rows = [(n, l, 1) for n, l in zip(ids, get(*ids.values()))]
    rows += [(n + " *", chain(l).change(12), 1) for n, l in zip(monthly, get(*monthly.values()))]
    selic = get(sgs(4189))[0]
    expost = selic.of({p: ((1 + v / 100) / (1 + rows[0][1][p] / 100) - 1) * 100 for p, v in selic.values.items() if rows[0][1][p] is not None}, "", "")
    table("Inflation over 12 months, %", rows, months, "\\* Compounded by us from published monthly changes.")
    table("Interest, %", [("Selic, month annualised", selic, 2), ("The same less past 12-month IPCA", expost, 2)], months)
    income, bill, employed = get("ibge-sidra-5436-5933", "ibge-sidra-5606-6293", "ibge-sidra-4093-4090")
    table("Real earnings", [("Average monthly income, R$", income, 0), ("% on a year earlier", income.change(12), 1), ("Wage bill, % on a year earlier", bill.change(12), 1), ("People employed, %", employed.change(12), 1)],
          ["2014Q3", "2019Q3", "2022Q3", "2023Q3", "2024Q3", "2025Q3", "2025Q4", "2026Q1", "2026Q2", "2026Q3"])


def fiscal():
    section("Government accounts")
    months = ["2010-12", "2013-12", "2016-12", "2019-12", "2021-12", "2022-12", "2023-12", "2024-12", "2025-12", "2026-11"]
    rtn = {"Net revenue": "3", "Total expenditure": "4", "Social security benefits": "4.1", "Personnel": "4.2", "Benefits for the poor aged and disabled (BPC)": "4.3.05", "Discretionary": "4.4.2"}
    flows = get(*("stn-rtn-1.1-" + c for c in rtn.values()))
    table("Central government, sums of 12 months, % of GDP", [(n, l.sum12().over(GDP12, 100), 1) for n, l in zip(rtn, flows)], months)
    real = [Line(l.real(IPCA).window(12, sum), 1) for l in flows]
    table("The same, real growth over 12 months, %", [(n, l.change(12), 1) for n, l in zip(rtn, real)], months[1:])
    primary, interest, nominal, gross, net = get(*map(sgs, (5793, 5760, 5727, 13762, 4513)))
    table("Consolidated public sector, 12 months, % of GDP", [("Primary deficit", primary, 2), ("Interest", interest, 2), ("Nominal deficit", nominal, 2), ("Gross debt of the general government", gross, 1), ("Net debt", net, 1)], months)
    print("\n**What moved gross debt over 12 months, points of GDP** (our approximation)\n\n| To | Change | Interest | Primary deficit | Growth of nominal GDP | Rest |\n|---|---:|---:|---:|---:|---:|")
    for b in ("2023-11", "2024-11", "2025-11", "2026-11"):
        a = add_months(as_period(b), -12)
        g = GDP12[b] / GDP12[a] - 1
        dilution, change = -gross[a] * g / (1 + g), gross[b] - gross[a]
        print(f"| {b} | {change:+.1f} | {interest[b]:+.1f} | {primary[b]:+.1f} | {dilution:+.1f} | {change - interest[b] - primary[b] - dilution:+.1f} |")
    cost, term, floating, year = get("stn-rmd-4.2-dpf", "stn-rmd-3.8-dpf", "stn-rmd-2.4-floating-rate-share", "stn-rmd-3.1-dpf-within-12-months-share")
    table("Federal debt", [("Average cost over 12 months, %", cost, 1), ("Average term, years", term, 2), ("Share at a floating rate, %", floating.of({p: v * 100 for p, v in floating.values.items()}, "", ""), 1),
                           ("Share due within 12 months, %", year.of({p: v * 100 for p, v in year.values.items()}, "", ""), 1)], months)


def work():
    section("Work")
    quarters = ["2012Q3", "2014Q3", "2017Q1", "2019Q3", "2022Q3", "2023Q3", "2024Q3", "2025Q3", "2026Q1", "2026Q2", "2026Q3"]
    ids = {"Unemployment, %": "ibge-sidra-4099-4099", "Underutilisation, %": "ibge-sidra-4099-4118", "Participation, %": "ibge-sidra-4093-4096", "Employed, % of people of 14 or more": "ibge-sidra-4093-4097", "Informality, %": "ibge-sidra-4093-12466"}
    table("Household survey (PNAD Contínua)", [(n, l, 1) for n, l in zip(ids, get(*ids.values()))], quarters)
    codes = {"All": 28763, "Agriculture": 28764, "Manufacturing": 28766, "Construction": 28770, "Trade": 28771, "Services": 28772}
    months = ["2023-11", "2024-11", "2025-05", "2025-11", "2026-03", "2026-06", "2026-09", "2026-10", "2026-11"]
    thousand = lambda l: l.of({p: v / 1000 for p, v in l.values.items()}, "", "")
    table("Formal jobs, thousands more than a year earlier", [(n, thousand(l.difference(12)), 0) for n, l in zip(codes, get(*map(sgs, codes.values())))], months)
    hired, left = get("ipea-caged12-admisnaju12", "ipea-caged12-deslignaju12")
    table("Hirings and separations, 12 months, % on a year earlier", [("Admissions", hired.sum12().change(12), 1), ("Separations", left.sum12().change(12), 1)], ["2023-12", "2024-06", "2024-12", "2025-06", "2025-12", "2026-06", "2026-10"])
    adjusted = get(sgs(28784))[0]
    table("Formal jobs, seasonally adjusted, thousands more than the month before", [("All", thousand(adjusted.difference(1)), 0), ("Mean of 3 months", thousand(adjusted.difference(1).mean(3)), 0)],
          ["2025-11", "2026-01", "2026-03", "2026-05", "2026-06", "2026-07", "2026-08", "2026-09", "2026-10", "2026-11"])


def activity():
    section("Physical activity and trade")
    months = ["2023-12", "2024-06", "2024-12", "2025-06", "2025-12", "2026-03", "2026-06", "2026-08", "2026-10", "2026-11"]
    ids = {"IBC-Br": sgs(24363), "Manufacturing": "ibge-sidra-8888-12606-c544-129316", "Mining": "ibge-sidra-8888-12606-c544-129315", "Capital goods": "ibge-sidra-8887-12606-c543-129278", "Retail volume": "ibge-sidra-8880-7169-c11046-56734",
           "Services volume": "ibge-sidra-5906-7167-c11046-56726", "Electricity, industrial": "epe-consumption-industrial", "Electricity, commercial": "epe-consumption-commercial", "Electricity, residential": "epe-consumption-residential",
           "Exports, US$": "mdic-comex-exports-fob-usd", "Exports, weight": "mdic-comex-exports-net-kg", "Imports, US$": "mdic-comex-imports-fob-usd", "Imports, weight": "mdic-comex-imports-net-kg"}
    rows = [(n, l.mean(3).change(12), 1) for n, l in zip(ids, get(*ids.values()))]
    for name, fuel in (("Diesel sales *", "oleo-diesel"), ("Gasoline sales *", "gasolina-c"), ("Hydrated ethanol sales *", "etanol-hidratado")):
        states = get(*(f"anp-sales-{fuel}-uf{u}" for u in UFS))
        rows.append((name, Line({p: sum(l[p] for l in states) for p in states[0].values if all(l[p] is not None for l in states)}, 1).mean(3).change(12), 1))
    table("Mean of 3 months, % on a year earlier, not seasonally adjusted", rows, months, "\\* Our sum of the 27 states.")
    dollars, weight, fuels = get("mdic-comex-exports-fob-usd", "mdic-comex-exports-net-kg", "mdic-comex-exports-fob-usd-cgce-410")
    billions = lambda l: l.of({p: v / 1e9 for p, v in l.sum12().values.items()}, "", "")
    table("Exports, 12 months", [("US$ billion", billions(dollars), 1), ("of which primary fuels (mostly crude oil)", billions(fuels), 1), ("US$ a tonne", dollars.sum12().over(weight.sum12(), 1000), 0)], ["2022-11", "2023-11", "2024-11", "2025-11", "2026-11"])
    usa, china = get("mdic-comex-exports-fob-usd-million-partner-usa", "mdic-comex-exports-fob-usd-million-partner-chn")
    table("Exports to two partners, mean of 3 months, % on a year earlier", [("United States", usa.mean(3).change(12), 1), ("China", china.mean(3).change(12), 1)], ["2025-05", "2025-08", "2025-11", "2026-02", "2026-05", "2026-08", "2026-11"])


def external():
    section("External accounts")
    months = ["2019-12", "2021-12", "2022-12", "2023-12", "2024-12", "2025-06", "2025-12", "2026-06", "2026-11"]
    rate, current, direct, reserves, goods, services, income = get(*map(sgs, (1, 23079, 23080, 3546, 22707, 22719, 22800)))
    billions = lambda l: l.of({p: v / 1000 for p, v in l.values.items()}, "", "")
    table("Flows and reserves", [("R$ per US$, mean of the month", month_mean(rate), 2), ("Current account, 12 months, % of GDP", current, 2), ("Direct investment in Brazil, 12 months, % of GDP", direct, 2),
                                 ("Goods, 12 months, US$ billion", billions(goods.sum12()), 1), ("Services", billions(services.sum12()), 1), ("Primary income", billions(income.sum12()), 1), ("Reserves, US$ billion", billions(reserves), 1)], months)
    gross, short, position = get(sgs(3684), sgs(21519), sgs(24010))
    quarters = ["2024Q3", "2025Q1", "2025Q3", "2026Q1", "2026Q3"]
    cover = short.of({p: reserves[add_months(p, 2)] / v for p, v in short.values.items() if reserves[add_months(p, 2)]}, "", "")
    table("External debt", [("Gross debt, US$ billion", billions(gross), 1), ("Short term, US$ billion", billions(short), 1), ("Reserves ÷ short-term debt", cover, 1), ("Net international investment position, US$ billion", billions(position), 0)], quarters)
    print(f"\nReais per US dollar, last day held ({rate.last}): {rate[rate.last]:.4f}. Lowest day since June 2026: {min(rate.since('2026-06-01').values.values()):.4f}. Highest: {max(rate.since('2026-06-01').values.values()):.4f}.")


def expectations():
    """The Focus medians, how they moved, and how far those of each December were from what happened."""
    section("Expectations (Focus survey, medians)")
    focus = lambda *slugs: fetch([f"bcb-focus-{s}" for s in slugs], RECORDED_BY)
    names = {"ipca": "IPCA, %", "gdp": "GDP growth, %", "selic": "Selic, end of year, %", "fx": "R$ per US$", "primary": "Primary result, % of GDP", "gross-debt": "Gross debt, % of GDP"}
    lines = focus(*(f"{s}-{y}" for s in names for y in (2026, 2027, 2028)))
    last = max(l.last for l in lines.values())
    days = [last.replace(year=last.year - 1), last - timedelta(182), last - timedelta(91), last]
    held = lambda l, day: next((v for p, v in reversed(l.values.items()) if p <= day), None)
    print("\n| Expected | For |" + "".join(f" {d} |" for d in days) + "\n|---|---|" + "---:|" * len(days))
    for s, name in names.items():
        for y in (2026, 2027, 2028):
            print(f"| {name} | {y} |" + "".join(f" {number(held(lines[f'bcb-focus-{s}-{y}'], d), 2)} |" for d in days))
    ahead, disagreement = focus("ipca-12m-smoothed", "ipca-stddev-2027").values()
    target = fetch([sgs(432)], RECORDED_BY, "2005-01-01")[sgs(432)]
    ahead, target = month_mean(ahead), month_mean(target)
    real = ahead.of({p: ((1 + target[p] / 100) / (1 + v / 100) - 1) * 100 for p, v in ahead.values.items() if target[p] is not None}, "", "")
    table("Interest against expected inflation, means of the month, %", [("Selic target", target, 2), ("IPCA expected over the next 12 months", ahead, 2), ("Selic less expected inflation", real, 2)],
          ["2016-10", "2019-12", "2020-12", "2022-12", "2023-12", "2024-12", "2025-12", "2026-06", "2026-10", "2026-12"])
    top = max(real.values, key=real.values.get)
    print(f"\nHighest since 2005: {real[top]:.2f}% in {top:%Y-%m}. Standard deviation of IPCA 2027 across respondents on {disagreement.last}: {disagreement[disagreement.last]:.2f} p.p.")
    dollar = month_mean(get(sgs(1))[0])
    december = lambda l: {p.year: v for p, v in l.values.items() if p.month == 12}
    volume = get("ibge-sidra-1620-583")[0].yearly()
    happened = {"ipca": december(get("ibge-sidra-1737-2265")[0]), "gdp": {p.year: v for p, v in volume.change(12).values.items()}, "selic": december(month_end(fetch([sgs(432)], RECORDED_BY, "2005-01-01")[sgs(432)])), "fx": december(dollar)}
    years = range(2011, 2027)
    then = focus(*(f"{s}-{y}" for s in happened for y in years))
    print("\n**What happened less what the survey expected at the end of the year before**\n\n| Year | IPCA, p.p. | GDP, p.p. | Selic, p.p. | R$ per US$, % |\n|---|---:|---:|---:|---:|")
    misses = {s: [] for s in happened}
    for y in years:
        cells = []
        for s in happened:
            before, now = held(then[f"bcb-focus-{s}-{y}"], date(y - 1, 12, 31)), happened[s].get(y)
            # A year still running has no outcome: December's IPCA and the year's GDP come later.
            miss = None if before is None or now is None or (s == "fx" and y < 2021) else (now / before - 1) * 100 if s == "fx" else now - before
            if miss is not None:
                misses[s].append(miss)
            cells.append(f" {'–' if miss is None else f'{miss:+.1f}'} |")
        print(f"| {y} |" + "".join(cells))
    print("| Mean |" + "".join(f" {sum(m) / len(m):+.1f} |" for m in misses.values()))
    print("| Mean size |" + "".join(f" {sum(map(abs, m)) / len(m):.1f} |" for m in misses.values()))
    print("\nOutcomes are today's figures: GDP has been revised since. The exchange rate is compared from 2021, when the survey came to ask the mean of December.")


def state_taxes():
    """ICMS in real terms. No figure for a state with a month missing, far from its neighbours, or equal to another to the cent."""
    section("State taxes (CONFAZ)")
    ids = [f"confaz-cnae-icms-uf{u}" for u in UFS]
    stated = dict(zip(UFS, get(*ids)))
    # One of two equal months is a copy, and nothing says which.
    single = {u: l.of({p: v for p, v in l.values.items() if list(l.values.values()).count(v) == 1}, "", "") for u, l in stated.items()}
    lines = {u: l.real(IPCA) for u, l in single.items()}
    usable = {}
    for u, l in lines.items():
        values = dict(l.values)
        for p, v in l.values.items():
            around = sorted(l.values[q] for k in (-3, -2, -1, 1, 2, 3) if (q := add_months(p, k)) in l.values)
            if around and not around[len(around) // 2] / 2 <= v <= around[len(around) // 2] * 2:
                del values[p]
        usable[u] = Line(values, 1)
    end = date(2026, 3, 1)  # The last month nearly every state had sent
    print("\n| State | ICMS, January to March 2026, real, % on a year earlier |\n|---|---:|")
    rows = []
    for u, l in usable.items():
        now, before = ([l[add_months(end, -k - back)] for k in range(3)] for back in (0, 12))
        rows.append((None if None in now or None in before else (sum(now) / sum(before) - 1) * 100, UFS[u], now, before))
    whole = [r for r in rows if r[0] is not None]
    for change, name, *_ in sorted(whole, reverse=True):
        print(f"| {name} | {change:+.1f} |")
    total = sum(sum(r[2]) for r in whole) / sum(sum(r[3]) for r in whole) - 1
    print(f"| **Sum of these {len(whole)} states** | {total * 100:+.1f} |")
    print("\nLeft out, for a month missing, implausible or copied: " + (", ".join(r[1] for r in rows if r[0] is None) or "none") + ".")


def series_by_state(title):
    found = ask("query($t: String!) { catalog { search(text: $t, limit: 100) { series { externalCode title dataset { code } dimensions { scheme code } } } } }", {"t": title})["catalog"]["search"]["series"]
    return {d["code"]: sgs(s["externalCode"]) for s in found if s["title"].startswith(title) for d in s["dimensions"] if d["scheme"] == "ibge-uf" and s["dataset"]["code"] == "SGS"}


def states():
    section("States")
    late = series_by_state("Credit delinquency rate (over 90 days)")
    assert set(late) == set(UFS), "a state has no delinquency rate"
    column = lambda pattern: get(*(pattern.format(u) for u in UFS))
    unemployment, income, informal, per_person = (column(p) for p in ("ibge-sidra-4099-4099-uf{}", "ibge-sidra-5436-5933-uf{}", "ibge-sidra-4093-12466-uf{}", "ibge-sidra-7533-10816-uf{}"))
    debt, personnel, overdue = column("stn-siconfi-rgf-debt-consolidated-net-ratio-uf{}"), column("stn-siconfi-rgf-personnel-executive-ratio-uf{}"), get(*(late[u] for u in UFS))
    print("\n| State | Unemployment 2026 Q3, % | Informality, % | Real income a month, R$ | Household income per person 2025, R$ | Delinquency 2024-10, % | 2026-10, % | Rise, p.p. | Net debt 2025, % of revenue | Personnel 2025, % of revenue |")
    print("|---|" + "---:|" * 9)
    rows = sorted(zip(UFS.values(), unemployment, informal, income, per_person, overdue, debt, personnel), key=lambda r: r[5]["2024-10"] - r[5]["2026-10"])
    for name, u, i, w, h, o, d, s in rows:
        print(f"| {name} | {number(u['2026Q3'])} | {number(i['2026Q3'])} | {number(w['2026Q3'], 0)} | {number(h['2025'], 0)} | {number(o['2024-10'])} | {number(o['2026-10'])} | {number(o['2026-10'] - o['2024-10'])} | {number(d['2025'], 0)} | {number(s['2025'], 0)} |")
    pairs = lambda a, b: correlation(Line(dict(zip(MONTHS27, a)), 1), Line(dict(zip(MONTHS27, b)), 1))[0]
    MONTHS27 = [add_months(date(2000, 1, 1), i) for i in range(27)]
    at = lambda lines, p: [l[p] for l in lines]
    rise = [l["2026-10"] - l["2024-10"] for l in overdue]
    jobless_change = [l["2026Q3"] - l["2024Q3"] for l in unemployment]
    print("\n**Across the 27 states, unweighted. Arrears are of all credit, companies included**\n\n| | Correlation |\n|---|---:|")
    for name, a, b in (("Arrears 2026-10 and unemployment", at(overdue, "2026-10"), at(unemployment, "2026Q3")), ("Arrears 2024-10 and unemployment", at(overdue, "2024-10"), at(unemployment, "2024Q3")),
                       ("Rise in arrears and rise in unemployment", rise, jobless_change), ("Arrears 2026-10 and household income", at(overdue, "2026-10"), at(per_person, "2025"))):
        print(f"| {name} | {pairs(a, b):+.2f} |")
    print("\n**Household income per person across states**\n\n| | Highest ÷ lowest | Coefficient of variation |\n|---|---:|---:|")
    for year in ("2012", "2019", "2025"):
        values = [l[year] for l in per_person]
        mean = sum(values) / 27
        print(f"| {year} | {max(values) / min(values):.2f} | {(sum((v - mean) ** 2 for v in values) / 27) ** .5 / mean:.3f} |")


if __name__ == "__main__":
    print(f"Tables from the graph. `recordedBy`: {RECORDED_BY}")
    for part in (growth, households, prices, expectations, fiscal, work, activity, external, states, state_taxes):
        part()
