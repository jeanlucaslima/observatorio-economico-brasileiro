import { describe, expect, it } from 'vitest'
import { drawGaps, type Context } from '../src/chart/draw'
import { timeline } from '../src/chart/geometry'
import { toDay, toIso } from '../src/domain/calendar'
import { absences, buildPath } from '../src/domain/gaps'
import { instant, instantsApart } from '../src/domain/instant'
import { arrangePanes, paneChoices, type PlacedSeries } from '../src/domain/layout'
import { presetRange } from '../src/domain/presets'
import { headline } from '../src/domain/readout'
import { whatChanged } from '../src/domain/revisions'
import { applyTransform, type Transform } from '../src/domain/transform'
import type { Frequency, Point, ValueKind } from '../src/domain/types'
import { originalUnit } from '../src/domain/units'
import { daily, info, missing, monthly, point } from './fixtures'

const TODAY = toDay('2026-12-30')
const year = (y: number, kind: ValueKind = 'OBSERVED') => point(`${y}-01-01`, `${y}-12-31`, 1, { kind })

it('anchors the last day of the time axis with data, since the library scrolls no further than its last data', () => {
  const data = timeline({ from: 10, to: 14 })
  expect(data).toHaveLength(5)
  expect(data.map((d) => 'value' in d)).toEqual([false, false, false, false, true])
})

describe('range presets', () => {
  const range = (years: number, ...series: Point[][]) => {
    const r = presetRange(years, series, TODAY)!
    return [toIso(r.from), toIso(r.to)]
  }
  it('count back from today and keep the future in view', () => {
    const cotton = [...Array.from({ length: 49 }, (_, i) => year(1977 + i)), year(2026, 'ESTIMATED'), year(2027, 'FORECAST')]
    expect(range(1, cotton)).toEqual(['2025-12-30', '2027-12-30'])
  })
  it('count back from the last recorded period if it is earlier', () => {
    expect(range(1, monthly('2020-01-01', [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13]))).toEqual(['2020-02-01', '2021-01-31'])
  })
  it('do not let a far forecast push the past out of view', () => {
    expect(range(5, [year(2020), ...Array.from({ length: 40 }, (_, i) => year(2027 + i, 'FORECAST'))])).toEqual(['2020-01-01', '2025-12-31'])
  })
  it('need data', () => expect(presetRange(1, [[]], TODAY)).toBeNull())
})

describe('year on year on business days', () => {
  const YOY: Transform = { kind: 'percent', basis: { type: 'year' } }
  const run = (points: Point[], transform = YOY) => applyTransform(info({ frequency: 'BUSINESS_DAILY' }), points, transform)
  it('compares with the last recorded day on or before the same date, at most 7 days back', () => {
    // 28 Dec 2025 is a Sunday, so its base is Friday the 26th.
    const t = run([daily('2025-12-19', 5), daily('2025-12-26', 10), daily('2025-12-29', 20), daily('2026-12-28', 12), daily('2026-12-29', 22)])
    expect(t.points.slice(-2).map((p) => Number(p.value!.toFixed(6)))).toEqual([20, 10])
    expect(t.calculation!.reference).toBe('the last recorded day on or before the same date a year earlier, at most 7 days back')
    const difference = run([daily('2025-12-26', 10), daily('2026-12-28', 12)], { kind: 'difference', basis: { type: 'year' } })
    expect(difference.points.at(-1)!.value).toBe(2)
  })
  it('has no base beyond that, and none after the date', () => {
    const t = run([daily('2025-12-20', 10), daily('2025-12-29', 20), daily('2026-12-28', 12)])
    expect(t.points.at(-1)!.value).toBeNull()
    expect(t.points.at(-1)!.note).toBe('nothing recorded in the 7 days up to 28 Dec 2025')
  })
  it('gives 29 February the base of 28 February', () => {
    expect(run([daily('2023-02-28', 10), daily('2024-02-29', 11)]).points.at(-1)!.value).toBeCloseTo(10)
  })
  it('breaks the line at a day without a base, as at any period without a value', () => {
    const points = run([daily('2025-06-02', 1), daily('2025-06-20', 1), daily('2026-06-08', 2), daily('2026-06-17', 2), daily('2026-06-18', 2), daily('2026-06-22', 2)]).points
    const path = buildPath(points, 'BUSINESS_DAILY')
    expect(path.gaps.filter((g) => g.reason === 'NOT_CALCULATED').map((g) => toIso(g.start))).toEqual(expect.arrayContaining(['2026-06-17', '2026-06-18']))
    const flat = [daily('2026-06-15', 1), daily('2026-06-16', 1), daily('2026-06-17', 1)].map((p) => ({ ...p, note: null }))
    expect(buildPath([flat[0]!, { ...flat[1]!, value: null, text: null, note: 'no base' }, flat[2]!], 'BUSINESS_DAILY').joined).toEqual([false, false])
  })
})

describe('the value beside a series', () => {
  const say = (points: Point[], frequency: Frequency = 'MONTHLY', transform: Transform = { kind: 'original' }) => {
    const t = applyTransform(info({ frequency }), points, transform)
    return headline(t, buildPath(t.points, frequency), TODAY)!
  }
  it('is the latest', () => {
    expect(say(monthly('2026-10-01', [1, 2]))).toMatchObject({ when: 'latest', notes: [] })
  })
  it('says that later periods have none, and why', () => {
    const h = say([year(2022), missing('2023-01-01', '2023-12-31', 'SUPPRESSED'), missing('2024-01-01', '2024-12-31', 'SUPPRESSED')], 'YEARLY')
    expect([toIso(h.point.start), h.when]).toEqual(['2022-01-01', 'last value'])
    expect(h.notes).toEqual(['2 later periods, 2023 to 2024, have no value. Suppressed: a value exists but is withheld'])
    expect(say([year(2022), missing('2023-01-01', '2023-12-31', 'UNAVAILABLE')], 'YEARLY').notes).toEqual(['2023 has no value. Unavailable: the source says no value exists'])
  })
  it('is the one in force today when later ones are only scheduled', () => {
    const rate = Array.from({ length: 5 }, (_, i): Point => ({ ...daily('2026-12-29', 13 + i), start: TODAY - 1 + i, end: TODAY - 1 + i, kind: i < 2 ? 'OBSERVED' : 'SCHEDULED' }))
    const h = say(rate, 'DAILY')
    expect([h.point.value, h.when, h.notes]).toEqual([14, 'in force today', ['Scheduled values until 2 Jan 2027']])
  })
  it('stays the last value of a chosen interval', () => {
    expect(say(monthly('2026-01-01', [1, 2, 3]), 'MONTHLY', { kind: 'percent', basis: { type: 'interval', from: toDay('2026-01-01'), to: toDay('2026-02-01') } }).when).toBe('end of the interval')
  })
})

describe('pane choices', () => {
  const placed = (id: string, pane: number, code: string): PlacedSeries => ({
    id, indicatorId: id, pane, ownScale: false, unit: originalUnit(info({ unit: { code, name: code, symbol: code } })),
  })
  const series = [placed('a', 0, 'mwh'), placed('b', 0, 'kg'), placed('c', 0, 'km'), placed('d', 1, 'mwh')]
  const layout = arrangePanes(series)
  it('name the pane a series is drawn in, counted from the top', () => {
    const shown = (id: string) => { const s = series.find((x) => x.id === id)!; return paneChoices(series, layout, id).find((c) => c.value === s.pane)!.label }
    expect(['a', 'b', 'c', 'd'].map(shown)).toEqual(['Pane 1', 'Pane 1', 'Pane 2, split from 1', 'Pane 3'])
  })
  it('offer every pane in use and one new one', () => {
    expect(paneChoices(series, layout, 'a')).toEqual([{ value: 0, label: 'Pane 1' }, { value: 1, label: 'Pane 3' }, { value: 2, label: 'New pane' }])
  })
  it('say that a hidden series is in no pane', () => {
    expect(paneChoices([...series, placed('e', 5, 'mwh')], layout, 'e').find((c) => c.value === 5)!.label).toBe('Not drawn')
  })
})

describe('times', () => {
  it('show seconds only where minutes do not tell them apart', () => {
    expect(instant('2026-12-30T03:03:08Z')).toBe('30 Dec 2026, 00:03 (Brasília)')
    expect(instantsApart('2026-12-30T03:03:08Z', '2026-12-30T04:00:00Z')).toEqual(['30 Dec 2026, 00:03 (Brasília)', '30 Dec 2026, 01:00 (Brasília)'])
    expect(instantsApart('2026-12-30T03:03:08Z', '2026-12-30T03:03:41Z')).toEqual(['30 Dec 2026, 00:03:08 (Brasília)', '30 Dec 2026, 00:03:41 (Brasília)'])
    expect(instantsApart('2026-12-30T03:03:08.100Z', '2026-12-30T03:03:08.200Z')).toEqual(['30 Dec 2026, 00:03:08.100 (Brasília)', '30 Dec 2026, 00:03:08.200 (Brasília)'])
  })
})

it('says what differs between two versions, and that the rest is the same', () => {
  const one = { value: '5.5', kind: 'OBSERVED', stage: 'UNSPECIFIED', missingReason: null } as const
  expect(whatChanged(one, { ...one, kind: 'ESTIMATED' })).toBe('Kind: Observed, now Estimated. The value and release stage are the same.')
  expect(whatChanged(one, { ...one, value: '5.6', stage: 'FINAL' })).toBe('Value: 5.5, now 5.6. Release stage: Not stated, now Final. The kind is the same.')
  expect(whatChanged(one, one)).toBe('The value, kind and release stage are the same.')
  expect(whatChanged({ ...one, value: '5.50' }, one)).toBe('The value, kind and release stage are the same.')
})

describe('absent periods', () => {
  const income = [...monthly('2019-10-01', [1, 2], 3), ...monthly('2022-04-01', [3], 3)]
  it('are counted', () => {
    expect(absences(income, 'QUARTERLY')).toEqual([{ start: toDay('2020-04-01'), end: toDay('2022-03-31'), periods: 8 }])
    expect(absences([daily('2026-12-01', 1), daily('2026-12-21', 1)], 'BUSINESS_DAILY')).toEqual([{ start: toDay('2026-12-02'), end: toDay('2026-12-20'), periods: null }])
  })
  it('are written on the chart when there is room', () => {
    const texts: string[] = []
    const nothing = () => {}
    const ctx = { beginPath: nothing, moveTo: nothing, lineTo: nothing, stroke: nothing, setLineDash: nothing, fillRect: nothing, measureText: () => ({ width: 60 }), fillText: (t: string) => { texts.push(t) } }
    const { gaps } = buildPath(applyTransform(info({ frequency: 'QUARTERLY' }), income, { kind: 'original' }).points, 'QUARTERLY')
    const draw = (pixelsPerDay: number) => drawGaps(ctx as unknown as Context, gaps, { origin: income[0]!.start, x0: 0, pixelsPerDay }, 1000, 190, { number: 2, color: 'blue', ink: 'black', surface: 'white' })
    draw(0.5)
    expect(texts).toEqual(['2 no record'])
    draw(0.05)
    expect(texts).toHaveLength(1)
  })
})
