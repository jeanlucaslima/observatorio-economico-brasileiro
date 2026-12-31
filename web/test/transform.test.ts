import { describe, expect, it } from 'vitest'
import { commonBase, firstValue, needsPositiveBase } from '../src/domain/baseline'
import { toDay, toIso } from '../src/domain/calendar'
import { applyTransform, unavailable, type Transform } from '../src/domain/transform'
import type { Point, SeriesInfo } from '../src/domain/types'
import { daily, info, missing, monthly, point } from './fixtures'

const PERCENT = { code: 'percent', name: 'Percent', symbol: '%' }
const YOY: Transform = { kind: 'percent', basis: { type: 'year' } }
const PREVIOUS: Transform = { kind: 'percent', basis: { type: 'previous' } }

function values(series: SeriesInfo, points: Point[], transform: Transform) {
  return applyTransform(series, points, transform).points.map((p) => (p.value === null ? null : Number(p.value.toFixed(6))))
}

describe('original', () => {
  it('keeps the recorded text', () => {
    const p = { ...daily('2026-01-01', 1.5), text: '1.500' }
    expect(applyTransform(info(), [p], { kind: 'original' }).points[0]!.text).toBe('1.500')
  })
})

describe('rebase', () => {
  const quarters = monthly('2025-01-01', [50, 60, 75], 3)
  it('uses the period containing the reference day', () => {
    const t = applyTransform(info({ frequency: 'QUARTERLY' }), quarters, { kind: 'rebase', reference: toDay('2025-05-20') })
    expect(t.points.map((p) => p.value)).toEqual([(50 / 60) * 100, 100, 125])
    expect(t.calculation!.reference).toBe('Q2 2025')
    expect(t.points.every((p) => p.text === null)).toBe(true)
  })
  it('says so when the reference has no value, and names the nearest ones', () => {
    const t = applyTransform(info({ frequency: 'BUSINESS_DAILY' }), [daily('2026-12-24', 5), daily('2026-12-28', 6)],
      { kind: 'rebase', reference: toDay('2026-12-26') })
    expect(t.points).toEqual([])
    expect(t.problem).toBe('No value for the reference period, 26 Dec 2026 (a Saturday). The nearest with a value: 24 Dec 2026 and 28 Dec 2026.')
  })
  it('refuses a missing or zero reference', () => {
    const points = [...monthly('2026-01-01', [0]), missing('2026-02-01', '2026-02-28', 'UNAVAILABLE'), ...monthly('2026-03-01', [2])]
    expect(applyTransform(info(), points, { kind: 'rebase', reference: toDay('2026-01-05') }).problem).toMatch(/not above zero/)
    expect(applyTransform(info(), points, { kind: 'rebase', reference: toDay('2026-02-05') }).problem).toMatch(/Feb 2026/)
  })
})

describe('year over year', () => {
  it('follows the calendar, not the position', () => {
    // March 2025 is absent, so March 2026 has no base. By position it would be compared with April.
    const points = [...monthly('2025-01-01', [100, 100]), ...monthly('2025-04-01', [200, 1, 1, 1, 1, 1, 1, 1, 1]), ...monthly('2026-01-01', [110, 120, 130, 300])]
    expect(values(info(), points, YOY).slice(-4)).toEqual([10, 20, null, 50])
    expect(applyTransform(info(), points, YOY).points.at(-2)!.note).toMatch(/nothing recorded/)
  })
  it('gives no value on a zero base or a missing one', () => {
    const points = [...monthly('2025-01-01', [0]), missing('2025-02-01', '2025-02-28', 'SUPPRESSED'), ...monthly('2026-01-01', [5, 5])]
    const t = applyTransform(info(), points, YOY)
    expect(t.points.map((p) => p.note).slice(2)).toEqual(['the value in Jan 2025 is zero', 'no value in Feb 2025 to compare with'])
    expect(t.problem).toBe('No period has a value to compare with.')
  })
  it('compares weeks 52 weeks apart and has no base for 29 February', () => {
    const week = (start: string, end: string, v: number) => point(start, end, v)
    expect(values(info({ frequency: 'WEEKLY' }), [week('2025-12-20', '2025-12-26', 10), week('2026-12-19', '2026-12-25', 12)], YOY)).toEqual([null, 20])
    expect(values(info({ frequency: 'DAILY' }), [daily('2023-02-28', 1), daily('2023-03-01', 1), daily('2024-02-29', 2)], YOY).at(-1)).toBeNull()
  })
  it('keeps a missing period missing, with its reason', () => {
    const t = applyTransform(info(), [...monthly('2025-01-01', [1]), missing('2026-01-01', '2026-01-31', 'SUPPRESSED')], YOY)
    expect(t.points[1]).toMatchObject({ value: null, missingReason: 'SUPPRESSED', kind: 'MISSING' })
  })
})

describe('previous period', () => {
  it('does not reach over a gap', () => {
    expect(values(info(), [...monthly('2026-01-01', [10, 11]), ...monthly('2026-04-01', [22])], PREVIOUS)).toEqual([null, 10, null])
  })
  it('reaches over a weekend but not over two weeks', () => {
    const points = [daily('2026-12-04', 10), daily('2026-12-07', 11), daily('2026-12-21', 22)]
    expect(values(info({ frequency: 'BUSINESS_DAILY' }), points, PREVIOUS)).toEqual([null, 10, null])
  })
})

describe('interval', () => {
  const interval = (kind: 'percent' | 'difference', from: string, to: string): Transform =>
    ({ kind, basis: { type: 'interval', from: toDay(from), to: toDay(to) } })
  it('starts at zero in the first period and stops at the last', () => {
    expect(values(info(), monthly('2026-01-01', [5, 10, 12, 15, 20]), interval('percent', '2026-02-10', '2026-04-10'))).toEqual([0, 20, 50])
  })
  it('names its base in the unit, so changes since different periods never share a scale', () => {
    const points = monthly('2015-01-01', Array.from({ length: 72 }, (_, i) => i + 1))
    const unit = (kind: 'percent' | 'difference', from: string, series = info()) => applyTransform(series, points, interval(kind, from, '2020-01-01')).unit
    for (const kind of ['percent', 'difference'] as const) {
      expect(unit(kind, '2015-01-01').key).not.toBe(unit(kind, '2016-01-01').key)
      expect(unit(kind, '2015-01-01').key).toBe(unit(kind, '2015-01-01').key)
      expect(unit(kind, '2016-01-01').label).toMatch(/since the period of 1 Jan 2016/)
    }
    const rate = info({ unit: PERCENT })
    expect(unit('difference', '2015-01-01', rate).key).not.toBe(unit('difference', '2016-01-01', rate).key)
  })
  it('says which side of it holds more records', () => {
    const points = monthly('2026-01-01', [5, 10, 12, 15, 20])
    expect(applyTransform(info(), points, interval('percent', '2026-02-10', '2026-04-10')).outside).toEqual({ before: true, after: true })
    expect(applyTransform(info(), points, interval('percent', '2026-01-10', '2027-04-10')).outside).toEqual({ before: false, after: false })
    expect(applyTransform(info(), points, YOY).outside).toBeNull()
  })
  it('refuses an interval that ends before it starts', () => {
    expect(applyTransform(info(), monthly('2026-01-01', [1]), interval('percent', '2026-01-02', '2026-01-01')).problem).toMatch(/end after/)
  })
  it('allows a zero base for differences', () => {
    expect(values(info(), monthly('2026-01-01', [0, 3]), interval('difference', '2026-01-01', '2026-03-01'))).toEqual([0, 3])
  })
})

describe('units of a change', () => {
  const DIFFERENCE: Transform = { kind: 'difference', basis: { type: 'previous' } }
  it('reads differences of rates and shares in percentage points', () => {
    const rate = applyTransform(info({ unit: PERCENT }), monthly('2026-01-01', [10, 12.5]), DIFFERENCE)
    expect([rate.unit.symbol, rate.points[1]!.value]).toEqual(['p.p.', 2.5])
    const share = info({ unit: { code: 'fraction-of-gdp', name: 'Fraction of GDP', symbol: 'of GDP' } })
    expect(values(share, monthly('2026-01-01', [0.54, 0.55]), DIFFERENCE)).toEqual([null, 1])
  })
  it('never puts a change on the axis of the level', () => {
    const level = info()
    const points = monthly('2026-01-01', [1, 2])
    expect(applyTransform(level, points, DIFFERENCE).unit.key).not.toBe(applyTransform(level, points, { kind: 'original' }).unit.key)
  })
})

describe('baseline', () => {
  const view = { from: toDay('2020-01-01'), to: toDay('2026-12-31') }
  const early = { title: 'Early', points: monthly('2019-01-01', Array.from({ length: 60 }, () => 1)) }
  const late = { title: 'Late', points: monthly('2022-05-01', [-3, 0, 4]) }
  it('skips values that are not above zero only for a ratio', () => {
    expect(toIso(firstValue(late.points, view, false)!.start)).toBe('2022-05-01')
    expect(toIso(firstValue(late.points, view, true)!.start)).toBe('2022-07-01')
    expect(needsPositiveBase('rebase') && needsPositiveBase('percent-interval') && !needsPositiveBase('difference-interval')).toBe(true)
  })
  it('names the series that moves the common base of the others', () => {
    expect(commonBase([early, late], view, false)).toEqual({ day: toDay('2022-05-01'), setBy: 'Late' })
    expect(commonBase([early, early], view, false)).toEqual({ day: toDay('2020-01-01'), setBy: null })
    // The first day of a daily series lies inside the first month of the monthly one, so nothing moves.
    expect(commonBase([early, { title: 'Daily', points: [daily('2020-01-02', 1)] }], view, false)).toEqual({ day: toDay('2020-01-02'), setBy: null })
  })
  it('ignores a series with nothing in view', () => {
    expect(commonBase([early, { title: 'Old', points: monthly('1990-01-01', [1]) }], view, true)).toEqual({ day: toDay('2020-01-01'), setBy: null })
    expect(commonBase([{ title: 'Old', points: monthly('1990-01-01', [1]) }], view, true)).toBeNull()
  })
})

describe('certainty', () => {
  it('passes from the inputs to the result', () => {
    const points = [
      point('2025-01-01', '2025-01-31', 1, { stage: 'PROVISIONAL' }),
      point('2025-02-01', '2025-02-28', 1, { kind: 'ESTIMATED' }),
      point('2026-01-01', '2026-01-31', 2),
      point('2026-02-01', '2026-02-28', 2, { kind: 'FORECAST' }),
    ]
    const t = applyTransform(info(), points, YOY)
    expect(t.points[2]).toMatchObject({ kind: 'OBSERVED', stage: 'PROVISIONAL' })
    expect(t.points[3]).toMatchObject({ kind: 'FORECAST' })
  })
})

describe('what is offered', () => {
  const levels = monthly('2026-01-01', [1, 2])
  it('offers no ratio of rates, of published changes or across negative values', () => {
    expect(unavailable('rebase', info({ unit: PERCENT }), levels)).toMatch(/percentage points/)
    expect(unavailable('percent-year', info({ unit: PERCENT, transformation: 'CHANGE_ON_PREVIOUS_PERIOD' }), levels)).toMatch(/already changes/)
    expect(unavailable('percent-year', info(), monthly('2026-01-01', [1, -2]))).toMatch(/negative/)
    expect(unavailable('difference-year', info({ unit: PERCENT }), levels)).toBeNull()
    expect(unavailable('rebase', info(), levels)).toBeNull()
  })
  it('limits year-to-date changes and irregular periods', () => {
    const ytd = info({ unit: PERCENT, transformation: 'CHANGE_YEAR_TO_DATE' })
    expect(unavailable('difference-previous', ytd, levels)).toMatch(/January/)
    expect(unavailable('difference-year', ytd, levels)).toBeNull()
    expect(unavailable('percent-previous', info({ frequency: 'IRREGULAR' }), levels)).toMatch(/irregular/)
  })
  it('applies nothing that is not offered', () => {
    expect(applyTransform(info({ unit: PERCENT }), levels, YOY)).toMatchObject({ points: [], problem: expect.stringMatching(/percentage points/) })
  })
})
