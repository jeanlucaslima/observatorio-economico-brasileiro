"""Reads series from the Observatório's GraphQL server, and compares them. Standard library only.

Everything calculated here is ours, for exploration: nothing is written back, and no result is a publisher's figure.
A `Line` keeps its values by period start. Every function refuses what it cannot do properly instead of guessing:
a missing period gives no result for whatever depends on it.
"""
import base64
import json
import math
import os
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import date

URL = os.environ.get("OBSERVATORIO_GRAPHQL", "http://127.0.0.1:8787/graphql")
STEP = {"MONTHLY": 1, "QUARTERLY": 3, "YEARLY": 12}

QUERY = """query Lines($ids: [ID!]!, $recordedBy: DateTime, $from: Date) {
  nodes(ids: $ids) { ... on Series {
    id title frequency unit { code name } dataset { code title } indicator { name producer { code } }
    observations(last: 10000, from: $from, recordedBy: $recordedBy) { periodStarts values kinds stages truncated recordedBy }
  } }
}"""


def ask(query, variables=None):
    body = json.dumps({"query": query, "variables": variables or {}}).encode()
    request = urllib.request.Request(URL, body, {"content-type": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        answer = json.load(response)
    if answer.get("errors"):
        raise RuntimeError(answer["errors"])
    return answer["data"]


def add_months(day, months):
    index = day.year * 12 + day.month - 1 + months
    return date(index // 12, index % 12 + 1, 1)


class Line:
    def __init__(self, values, step, name="", unit="", id="", stages=None):
        self.values, self.step, self.name, self.unit, self.id = dict(sorted(values.items())), step, name, unit, id
        self.stages = stages or {}

    def __getitem__(self, period):
        return self.values.get(as_period(period))

    def __len__(self):
        return len(self.values)

    @property
    def last(self):
        return next(reversed(self.values))

    @property
    def first(self):
        return next(iter(self.values))

    def of(self, values, name, unit):
        return Line(values, self.step, name, unit, self.id)

    def since(self, period):
        start = as_period(period)
        return self.of({p: v for p, v in self.values.items() if p >= start}, self.name, self.unit)

    def until(self, period):
        end = as_period(period)
        return self.of({p: v for p, v in self.values.items() if p <= end}, self.name, self.unit)

    def window(self, months, how):
        """`how` over the `months` ending with each period. Nothing where one is missing."""
        count = months // self.step
        out = {}
        for p in self.values:
            parts = [self.values.get(add_months(p, -self.step * i)) for i in range(count)]
            if None not in parts:
                out[p] = how(parts)
        return out

    def sum12(self):
        return self.of(self.window(12, sum), self.name + ", 12-month sum", self.unit)

    def mean(self, months):
        return self.of(self.window(months, lambda v: sum(v) / len(v)), f"{self.name}, {months}-month mean", self.unit)

    def change(self, months=12):
        """Percent change on the same period `months` earlier."""
        out = {p: (v / b - 1) * 100 for p, v in self.values.items() if (b := self.values.get(add_months(p, -months))) and b > 0}
        return self.of(out, f"{self.name}, change over {months} months", "percent")

    def difference(self, months=12):
        out = {p: v - b for p, v in self.values.items() if (b := self.values.get(add_months(p, -months))) is not None}
        return self.of(out, f"{self.name}, difference over {months} months", self.unit)

    def over(self, other, scale=1.0, name="", unit="ratio"):
        """Period by period division. Both must have the same frequency."""
        assert self.step == other.step, "different frequencies"
        return self.of({p: v / other.values[p] * scale for p, v in self.values.items() if other.values.get(p)}, name, unit)

    def real(self, index, base=None):
        """At prices of `base` (the last period both have), by a price index of the same frequency."""
        assert self.step == index.step, "different frequencies"
        base = as_period(base) if base else max(p for p in self.values if p in index.values)
        return self.of({p: v * index.values[base] / index.values[p] for p, v in self.values.items() if p in index.values},
                       f"{self.name}, at prices of {base:%Y-%m}", self.unit)

    def yearly(self, how="mean"):
        """Calendar years with every period present."""
        years = {}
        for p, v in self.values.items():
            years.setdefault(p.year, []).append(v)
        full = {y: v for y, v in years.items() if len(v) == 12 // self.step}
        return Line({date(y, 1, 1): sum(v) / (len(v) if how == "mean" else 1) for y, v in full.items()}, 12, self.name, self.unit, self.id)

    def quarterly(self, how="mean"):
        assert self.step == 1
        quarters = {}
        for p, v in self.values.items():
            quarters.setdefault(date(p.year, (p.month - 1) // 3 * 3 + 1, 1), []).append(v)
        full = {q: v for q, v in quarters.items() if len(v) == 3}
        return Line({q: sum(v) / (3 if how == "mean" else 1) for q, v in full.items()}, 3, self.name, self.unit, self.id)


def as_period(value):
    if isinstance(value, date):
        return value
    text = str(value)
    if "Q" in text:
        return date(int(text[:4]), int(text[-1]) * 3 - 2, 1)
    return date.fromisoformat({4: text + "-01-01", 7: text + "-01"}.get(len(text), text))


def fetch(ids, recorded_by=None, start=None):
    """The lines of `ids`, by id, from `start` on. Fails if one does not exist, has no values, or was cut short."""
    ids = list(dict.fromkeys(ids))
    batches = [ids[i:i + 8] for i in range(0, len(ids), 8)]
    nodes = lambda batch: ask(QUERY, {"ids": [base64.b64encode(f"Series:{i}".encode()).decode() for i in batch], "recordedBy": recorded_by, "from": start})["nodes"]
    with ThreadPoolExecutor(4) as pool:
        answers = list(pool.map(nodes, batches))
    lines = {}
    for id, node in zip(ids, (n for answer in answers for n in answer)):
        if not node or not node["observations"]["periodStarts"]:
            raise LookupError(f"no values for {id}")
        table = node["observations"]
        if table["truncated"]:
            raise ValueError(f"{id} has more than 10000 periods")
        values, stages = {}, {}
        for p, v, kind, stage in zip(table["periodStarts"], table["values"], table["kinds"], table["stages"]):
            if v is not None and kind != "SCHEDULED":
                values[date.fromisoformat(p)] = float(v)
                stages[date.fromisoformat(p)] = stage
        lines[id] = Line(values, STEP.get(node["frequency"], 0), node["title"], node["unit"]["code"], id, stages)
    return lines


def month_end(line):
    """The last value in each month of a daily series."""
    out = {}
    for p, v in line.values.items():
        out[date(p.year, p.month, 1)] = v
    return Line(out, 1, line.name + ", last of the month", line.unit, line.id)


def month_mean(line):
    months = {}
    for p, v in line.values.items():
        months.setdefault(date(p.year, p.month, 1), []).append(v)
    return Line({m: sum(v) / len(v) for m, v in months.items()}, 1, line.name + ", monthly mean", line.unit, line.id)


def chain(changes, name="index"):
    """An index, 100 before the first period, from changes in percent on the previous period."""
    level, out = 100.0, {}
    for p, v in changes.values.items():
        level *= 1 + v / 100
        out[p] = level
    return Line(out, changes.step, name, "index", changes.id)


def correlation(a, b, lag=0):
    """Pearson's r of `a` with `b` `lag` months earlier, and the number of pairs. Of levels with trends it means little."""
    pairs = [(v, w) for p, v in a.values.items() if (w := b.values.get(add_months(p, -lag))) is not None]
    n = len(pairs)
    if n < 8:
        return None, n
    ma, mb = sum(x for x, _ in pairs) / n, sum(y for _, y in pairs) / n
    cov = sum((x - ma) * (y - mb) for x, y in pairs)
    sa, sb = math.sqrt(sum((x - ma) ** 2 for x, _ in pairs)), math.sqrt(sum((y - mb) ** 2 for _, y in pairs))
    return cov / (sa * sb), n
