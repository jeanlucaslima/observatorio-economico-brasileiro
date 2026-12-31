import { describe, expect, it } from 'vitest'
import type { History } from '../src/api/series'
import { DEFLATOR_ID, neededIds, viewsOf } from '../src/app/view'
import { applyAdjusted, realUnavailable, shownAs, sumLabel, sumUnavailable, type Adjust } from '../src/domain/adjust'
import type { Transform } from '../src/domain/transform'
import type { Point, SeriesInfo } from '../src/domain/types'
import { EMPTY, newSeries } from '../src/domain/workspace'
import { info, missing, monthly, point } from './fixtures'

const ORIGINAL: Transform = { kind: 'original' }
const YOY: Transform = { kind: 'percent', basis: { type: 'year' } }
const REAL: Adjust = { real: true, sum: false }
const SUM: Adjust = { real: false, sum: true }
const BOTH: Adjust = { real: true, sum: true }
const ones = (n: number, value = 1) => Array.from({ length: n }, () => value)

function run(points: Point[], adjust: Adjust, index: Point[] = [], transform = ORIGINAL, series: SeriesInfo = info()) {
  return applyAdjusted(series, points, adjust, { points: index, problem: null }, transform).transformed
}
const values = (t: { points: { value: number | null }[] }) => t.points.map((p) => (p.value === null ? null : Number(p.value.toFixed(6))))

describe('adjusted for inflation', () => {
  it('puts each month at the prices of the last month with an index, and says so', () => {
    const index = [...monthly('2026-09-01', [100, 110, 121]), missing('2026-12-01', '2026-12-31', 'UNAVAILABLE')]
    const t = run(monthly('2026-09-01', [10, 11, 12]), REAL, index)
    expect(values(t)).toEqual([12.1, 12.1, 12])
    expect(t.unit.label).toBe('Millions of reais, at prices of November 2026')
    expect(t.calculation!.formula).toBe('value × IPCA index of November 2026 ÷ IPCA index of the same month')
    expect(t.calculation!.reference).toMatch(/ibge-sidra-1737-2266/)
    // The last month is unchanged by the arithmetic, but still not the publisher's own text.
    expect(t.points[2]!.text).toBeNull()
  })
  it('gives no value without an index for the period, never the nominal one', () => {
    const t = run(monthly('2026-01-01', [10, 11, 12, 13]), REAL, [...monthly('2026-01-01', [100]), ...monthly('2026-03-01', [100])])
    expect(values(t)).toEqual([10, null, 12, null])
    expect(t.points[1]!.note).toBe('no IPCA index for February 2026')
    expect(run(monthly('2026-01-01', [10]), REAL).problem).toMatch(/No IPCA index is held/)
  })
  it('uses the mean index of a quarter or a year, and needs every month of it', () => {
    const index = monthly('2026-01-01', [90, 100, 110, 120, 120])
    const quarterly = info({ frequency: 'QUARTERLY' })
    const t = run(monthly('2026-01-01', [10, 10], 3), REAL, index, ORIGINAL, quarterly)
    expect(values(t)).toEqual([12, null])
    expect(t.points[1]!.note).toBe('no IPCA index for June 2026')
    const year = [point('2025-01-01', '2025-12-31', 5)]
    expect(values(run(year, REAL, monthly('2025-01-01', [...ones(6, 50), ...ones(6, 150)]), ORIGINAL, info({ frequency: 'YEARLY' })))).toEqual([7.5])
  })
  it('gives no value for a period that is not a calendar month', () => {
    expect(run([point('2026-01-01', '2026-03-31', 5)], REAL, monthly('2026-01-01', [1, 1, 1])).points[0]!.note).toMatch(/not a calendar month/)
  })
  it('is as uncertain as the index', () => {
    const index = monthly('2026-01-01', [100, 100]).map((p, i): Point => (i ? { ...p, kind: 'ESTIMATED', stage: 'PROVISIONAL' } : p))
    expect(run(monthly('2026-01-01', [1]), REAL, index).points[0]).toMatchObject({ kind: 'ESTIMATED', stage: 'PROVISIONAL' })
  })
  it('refuses what is not in current reais', () => {
    const named = (title: string, code = 'brl') => realUnavailable(info({ title, unit: { code, name: '', symbol: '' } }))
    for (const title of ['Real average monthly income usually received, all jobs', 'Real monthly wage bill', "Income per capita, at the latest year's prices",
      'Rendimento médio real', 'Receita a preços constantes', 'GDP accumulated over 12 months at current prices']) expect(named(title), title).not.toBeNull()
    for (const title of ['New lending, real estate financing', 'GDP at market prices', 'PIB a preços correntes', 'DPF: stock linked to price indices',
      'Average monthly wage, real estate']) expect(named(title), title).toBeNull()
    for (const code of ['brl-latest-year-prices', 'brl-million-1995', 'usd', 'brl-per-litre', 'percent']) expect(named('X', code), code).not.toBeNull()
    expect(realUnavailable(info({ frequency: 'BUSINESS_DAILY' }))).toMatch(/monthly/)
    const t = run(monthly('2026-01-01', [1]), REAL, monthly('2026-01-01', [1]), ORIGINAL, info({ title: 'Real average monthly income' }))
    expect([t.points, t.problem]).toEqual([[], 'By its name the series is already adjusted for inflation.'])
  })
})

describe('sum of a year', () => {
  it('needs all 12 months', () => {
    const t = run(monthly('2025-01-01', ones(13)), SUM)
    expect(values(t)).toEqual([...ones(11).map(() => null), 12, 12])
    expect(t.unit.label).toBe('Millions of reais, sum of 12 months')
    const absent = run([...monthly('2025-01-01', ones(3)), ...monthly('2025-05-01', ones(12))], SUM)
    expect(values(absent).slice(-2)).toEqual([null, 12])
    expect(absent.points.at(-2)!.note).toBe('one of the 12 months is not recorded')
    const reported = run([...monthly('2025-01-01', ones(3)), missing('2025-04-01', '2025-04-30', 'SUPPRESSED'), ...monthly('2025-05-01', ones(8))], SUM)
    expect(reported.points.at(-1)).toMatchObject({ value: null, note: 'no value in Apr 2025, one of the 12 months' })
    expect(reported.points[3]).toMatchObject({ value: null, note: null, missingReason: 'SUPPRESSED' })
    expect(reported.problem).toMatch(/No period has everything/)
  })
  it('sums 4 quarters, and no overlapping ones', () => {
    const quarterly = info({ frequency: 'QUARTERLY' })
    expect(sumLabel(quarterly)).toBe('Sum of the last 4 quarters (flows only)')
    expect(values(run(monthly('2025-01-01', [1, 2, 3, 4, 5], 3), SUM, [], ORIGINAL, quarterly))).toEqual([null, null, null, 10, 14])
    const moving = monthly('2025-01-01', ones(12)).map((p) => ({ ...p, end: p.end + 60 }))
    expect(run(moving, SUM).points.at(-1)!.note).toMatch(/not calendar months/)
  })
  it('is as uncertain as its least certain month', () => {
    const points = monthly('2025-01-01', ones(13)).map((p, i): Point => (i === 0 ? { ...p, kind: 'ESTIMATED' } : p))
    expect(run(points, SUM).points.slice(-2).map((p) => p.kind)).toEqual(['ESTIMATED', 'OBSERVED'])
  })
  it('refuses rates, shares, indices, prices, changes and other frequencies', () => {
    const coded = (code: string) => sumUnavailable(info({ unit: { code, name: '', symbol: '' } }))
    for (const code of ['percent', 'fraction-of-gdp', 'index', 'index-1993-12', 'ratio', 'brl-per-usd', 'gini', 'years']) expect(coded(code), code).not.toBeNull()
    for (const code of ['brl', 'usd-million', 'mwh', 'count', 'brl-million-1995']) expect(coded(code), code).toBeNull()
    expect(sumUnavailable(info({ frequency: 'YEARLY' }))).not.toBeNull()
    expect(sumUnavailable(info({ transformation: 'CHANGE_OVER_12_MONTHS' }))).not.toBeNull()
    expect(sumUnavailable(info({ title: 'Net income since the half-year began' }))).toMatch(/twice/)
  })
})

describe('all steps together', () => {
  // Nominal amounts grow with prices by 10% in the second year, and by 5% on top of that.
  const index = monthly('2025-01-01', [...ones(12, 100), ...ones(12, 110)])
  const points = monthly('2025-01-01', [...ones(12, 10), ...ones(12, 11.55)])
  it('gives the real growth of the yearly total', () => {
    const t = run(points, BOTH, index, YOY)
    expect(values(t).at(-1)).toBe(5)
    expect(values(t).slice(0, -1).every((v) => v === null)).toBe(true)
    expect(t.unit.label).toBe('Percent change on a year earlier, at prices of December 2026, sum of 12 months')
    expect(t.calculation!.formula).toBe('value × IPCA index of December 2026 ÷ IPCA index of the same month; '
      + 'then sum of the 12 months up to and including the period; then (value ÷ value a year earlier − 1) × 100')
    expect(t.calculation!.reference).toMatch(/^prices of December 2026, .*; the same calendar period one year earlier$/)
    expect(shownAs(BOTH, info(), '% change on a year earlier', false))
      .toBe('Adjusted for inflation (IPCA), then Sum of the last 12 months (flows only), then % change on a year earlier')
  })
  it('never shares a scale between different preparations', () => {
    const none: Adjust = { real: false, sum: false }
    for (const transform of [ORIGINAL, YOY]) {
      const keys = [none, REAL, SUM, BOTH].map((a) => run(points, a, index, transform).unit.key)
      keys.push(run(points, REAL, index.slice(0, 20), transform).unit.key)
      expect(new Set(keys).size).toBe(5)
    }
  })
  it('leaves original values as sent', () => {
    expect(run(points, { real: false, sum: false }).points[0]!.text).toBe('10')
  })
})

describe('the index in a workspace', () => {
  const entry = newSeries(EMPTY, 'a', 0)
  const real = { ...EMPTY, series: [{ ...entry, adjust: REAL }] }
  const history = (points: Point[]): History => ({ info: info(), points, recordedBy: null, pages: 1 })
  it('is loaded only if a series needs it', () => {
    expect(neededIds({ ...EMPTY, series: [entry] })).toEqual(['a'])
    expect(neededIds(real)).toEqual(['a', DEFLATOR_ID])
  })
  it('is waited for, and another one replaces the results of the first', () => {
    const own = { status: 'ready', history: history(monthly('2026-01-01', [10, 10])) } as const
    const view = (index: number[] | null) => viewsOf(real, new Map([['a', own],
      [DEFLATOR_ID, index ? { status: 'ready', history: history(monthly('2026-01-01', index)) } : { status: 'loading' }]]))[0]!
    expect(view(null).transformed).toMatchObject({ points: [], problem: 'Loading the IPCA index.' })
    expect(values(view([100, 110]).transformed)).toEqual([11, 10])
    expect(values(view([100, 120]).transformed)).toEqual([12, 10])
  })
})
