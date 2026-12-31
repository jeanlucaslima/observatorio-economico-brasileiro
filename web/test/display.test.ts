import { describe, expect, it } from 'vitest'
import { calendarOf, calendarTimes, clampRange, dashOf, sliceFor, thin, xOf } from '../src/chart/geometry'
import { toDay } from '../src/domain/calendar'
import { groupRepeated } from '../src/domain/repeated'
import { buildPath } from '../src/domain/gaps'
import { readAt } from '../src/domain/readout'
import { buildRows, toCsv } from '../src/domain/table'
import { applyTransform } from '../src/domain/transform'
import type { Frequency, Point } from '../src/domain/types'
import { EXAMPLES, openExample } from '../src/workflows/examples'
import { TRANSFORMATION } from '../src/domain/wording'
import { deserialize, serialize } from '../src/domain/workspace'
import { daily, info, missing, monthly, point } from './fixtures'

const original = (points: Point[]) => applyTransform(info(), points, { kind: 'original' }).points

describe('time axis', () => {
  const days = [daily('2026-01-05', 1), daily('2026-01-06', 1), daily('2026-03-17', 1)]
  const years = [point('2024-01-01', '2024-12-31', 1), point('2025-01-01', '2025-12-31', 1)]
  const calendar = calendarOf([days, years])!

  it('has one step for every day, whatever the series contain', () => {
    const times = calendarTimes(calendar)
    expect(times).toHaveLength(toDay('2026-03-17') - toDay('2024-01-01') + 1)
    expect(new Set(times.slice(1).map((t, i) => t - times[i]!))).toEqual(new Set([86_400]))
  })
  it('ends with the last period, not with its start', () => {
    expect(calendarOf([years])!.to).toBe(toDay('2025-12-31'))
    expect(calendarOf([[]])).toBeNull()
  })
  it('puts dates at distances proportional to the time between them', () => {
    const scale = { origin: calendar.from, x0: -40, pixelsPerDay: 0.37 }
    const x = (iso: string) => xOf(scale, toDay(iso))
    const perDay = (a: string, b: string) => (x(b) - x(a)) / (toDay(b) - toDay(a))
    expect(perDay('2026-01-05', '2026-01-06')).toBeCloseTo(0.37)
    expect(perDay('2024-01-01', '2025-01-01')).toBeCloseTo(0.37)
    expect(perDay('2026-01-06', '2026-03-17')).toBeCloseTo(0.37)
  })
  it('clips a range to the data, and gives none if they do not meet', () => {
    const range = (from: string, to: string) => clampRange({ from: toDay(from), to: toDay(to) }, calendar)
    expect(range('2020-01-01', '2025-01-01')).toEqual({ from: calendar.from, to: toDay('2025-01-01') })
    expect(range('1950-01-01', '1960-01-01')).toBeNull()
    expect(range('2030-01-01', '2031-01-01')).toBeNull()
    expect([clampRange(null, calendar), clampRange({ from: 0, to: 1 }, null)]).toEqual([null, null])
  })
  it('includes a neighbour on each side of what is visible', () => {
    const months = monthly('2026-01-01', [1, 2, 3, 4, 5, 6])
    expect(sliceFor(months, toDay('2026-03-05'), toDay('2026-03-20'))).toEqual([1, 4])
  })
  it('keeps every extreme when it thins a dense line', () => {
    const points = Array.from({ length: 1000 }, (_, i) => ({ x: i / 100, y: i === 555 ? 99 : i === 556 ? -99 : i % 3 }))
    const kept = thin(points)
    expect(kept.length).toBeLessThanOrEqual(40)
    expect(kept.map((p) => p.y)).toEqual(expect.arrayContaining([99, -99]))
    expect(kept.every((p, i) => i === 0 || p.x >= kept[i - 1]!.x)).toBe(true)
  })
  it('draws every uncertain value differently from an observed one', () => {
    expect(dashOf(point('2026-01-01', '2026-01-31', 1))).toBe('solid')
    expect(dashOf(point('2026-01-01', '2026-01-31', 1, { stage: 'PROVISIONAL' }))).toBe('provisional')
    expect(dashOf(point('2026-01-01', '2026-01-31', 1, { kind: 'FORECAST', stage: 'PROVISIONAL' }))).toBe('forecast')
  })
})

describe('readout', () => {
  const read = (points: Point[], iso: string, frequency: Frequency = 'MONTHLY') => {
    const shown = original(points)
    return readAt({ points: shown, outside: null }, buildPath(shown, frequency).gaps, frequency, toDay(iso))
  }
  it('labels a value with the period containing the day', () => {
    expect(read([point('2026-07-01', '2026-09-30', 1234.5)], '2026-08-20', 'QUARTERLY')).toEqual({ period: 'Q3 2026', value: '1,234.5', exact: '1,234.5', detail: null })
  })
  it('tells apart the reasons for having no value', () => {
    const points = [...monthly('2026-01-01', [1]), missing('2026-02-01', '2026-02-28', 'SUPPRESSED'), ...monthly('2026-05-01', [5])]
    expect(read(points, '2026-02-10').detail).toMatch(/withheld/)
    expect(read(points, '2026-03-10').detail).toBe('No record for this period')
    expect(read(points, '2025-12-31').detail).toBe('Starts Jan 2026')
    expect(read(points, '2026-06-01').detail).toBe('Ends May 2026')
    expect(read([daily('2026-12-24', 1), daily('2026-12-28', 1)], '2026-12-26', 'BUSINESS_DAILY').detail).toMatch(/weekend/)
  })
  it('tells the end of a chosen interval from the end of the data', () => {
    const t = applyTransform(info(), monthly('2026-01-01', [1, 2, 3, 4, 5]),
      { kind: 'percent', basis: { type: 'interval', from: toDay('2026-02-01'), to: toDay('2026-04-01') } })
    const detail = (iso: string) => readAt(t, [], 'MONTHLY', toDay(iso)).detail
    expect(detail('2026-01-10')).toBe('Outside the chosen interval, which starts Feb 2026')
    expect(detail('2026-05-10')).toBe('Outside the chosen interval, which ends Apr 2026')
  })
  it('gives a short value for reading and the exact one beside it', () => {
    const p = { ...point('2026-01-01', '2026-01-31', 1), text: '193321.39472490305', value: 193321.39472490305 }
    expect(read([p], '2026-01-05')).toMatchObject({ value: '193,321.4', exact: '193,321.39472490305' })
  })
  it('names an unusual kind and stage', () => {
    expect(read([point('2026-01-01', '2026-01-31', 1, { kind: 'FORECAST', stage: 'PROVISIONAL' })], '2026-01-01').detail).toBe('Forecast, provisional')
  })
})

describe('table', () => {
  const quarter = original([point('2026-01-01', '2026-03-31', 9)])
  const months = original(monthly('2026-01-01', [1, 2, 3]))
  it('never matches a month with a quarter', () => {
    const rows = buildRows([months, quarter], null)
    expect(rows.map((r) => r.cells.map((c) => c?.value ?? null))).toEqual([[3, null], [2, null], [null, 9], [1, null]])
  })
  it('keeps periods that reach into the range', () => {
    expect(buildRows([quarter], { start: toDay('2026-02-01'), end: toDay('2026-02-02') })).toHaveLength(1)
  })
  it('exports the recorded text next to the calculation, its base and the evidence dates', () => {
    const recorded = [{ ...monthly('2026-01-01', [1.5])[0]!, text: '1.500' }, missing('2026-02-01', '2026-02-28', 'SUPPRESSED')]
    const { points: shown, unit, calculation } = applyTransform(info(), recorded, { kind: 'rebase', reference: toDay('2026-01-01') })
    const csv = toCsv([{
      internalId: 'x', title: 'A, "b"', origin: 'DERIVED', unit: 'Reais', shownAs: 'Rebase', shownUnit: unit.label, recorded, shown, calculation,
      asOf: '2026-12-31', recordedBy: '2026-12-30T10:00:00Z',
    }])
    // Without the mark Excel reads UTF-8 as something else and breaks every accent.
    expect(csv.startsWith('\uFEFFseries,')).toBe(true)
    const [header, first, second] = csv.split('\r\n').map((l) => l.split(/,(?=(?:[^"]*"[^"]*")*[^"]*$)/))
    const row = Object.fromEntries(header!.map((name, i) => [name.replace('\uFEFF', ''), first![i]]))
    expect(row).toEqual({
      series: 'x', title: '"A, ""b"""', period: 'Jan 2026', period_start: '2026-01-01', period_end: '2026-01-31',
      recorded_value: '1.500', recorded_unit: 'Reais', kind: 'OBSERVED', stage: 'UNSPECIFIED', missing_reason: '',
      known_from_usually_our_retrieval_date: '2026-12-30', shown_as: 'Rebase',
      calculation: 'value ÷ value in the reference period × 100', calculation_reference: 'Jan 2026',
      shown_value: '100', shown_unit: '"Index, period of 1 Jan 2026 = 100"', shown_kind: 'OBSERVED', shown_stage: 'UNSPECIFIED',
      as_of: '2026-12-31', recorded_by: '2026-12-30T10:00:00Z', recorded_value_origin: 'DERIVED',
    })
    expect(second!.slice(5, 10)).toEqual(['', 'Reais', 'MISSING', 'UNSPECIFIED', 'SUPPRESSED'])
  })
})

it('counts repeated findings once', () => {
  const finding = (run: number, period: string | null) => ({ run, period })
  expect(groupRepeated([finding(3, null), finding(2, '2026-01-01'), finding(1, null)], (f) => f.period))
    .toEqual([{ item: finding(3, null), count: 2 }, { item: finding(2, '2026-01-01'), count: 1 }])
})

it('words published changes without claiming more than the record does', () => {
  expect(TRANSFORMATION.NONE).toBe('None recorded')
  expect(TRANSFORMATION.CHANGE_YEAR_TO_DATE).toBe('Year-to-date change, as published; the title says what it is compared with')
})

it.each(EXAMPLES)('example "$name" is a valid workspace', (example) => {
  const workspace = openExample(example, '2026-12-30')
  expect(deserialize(serialize(workspace))).toEqual(workspace)
  expect(new Set(workspace.series.map((s) => s.color)).size).toBe(workspace.series.length)
})
