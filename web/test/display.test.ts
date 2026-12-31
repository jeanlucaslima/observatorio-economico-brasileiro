import { describe, expect, it } from 'vitest'
import { calendarOf, calendarTimes, dashOf, sliceFor, thin, xOf } from '../src/chart/geometry'
import { toDay } from '../src/domain/calendar'
import { groupRepeated } from '../src/domain/repeated'
import { buildPath } from '../src/domain/gaps'
import { readAt } from '../src/domain/readout'
import { buildRows, toCsv } from '../src/domain/table'
import { applyTransform } from '../src/domain/transform'
import type { Frequency, Point } from '../src/domain/types'
import { EXAMPLES, openExample } from '../src/workflows/examples'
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
    return readAt(shown, buildPath(shown, frequency).gaps, frequency, toDay(iso))
  }
  it('labels a value with the period containing the day', () => {
    expect(read([point('2026-07-01', '2026-09-30', 1234.5)], '2026-08-20', 'QUARTERLY')).toEqual({ period: 'Q3 2026', value: '1,234.5', detail: null })
  })
  it('tells apart the reasons for having no value', () => {
    const points = [...monthly('2026-01-01', [1]), missing('2026-02-01', '2026-02-28', 'SUPPRESSED'), ...monthly('2026-05-01', [5])]
    expect(read(points, '2026-02-10').detail).toMatch(/withheld/)
    expect(read(points, '2026-03-10').detail).toBe('No record for this period')
    expect(read(points, '2025-12-31').detail).toBe('Starts Jan 2026')
    expect(read(points, '2026-06-01').detail).toBe('Ends May 2026')
    expect(read([daily('2026-12-24', 1), daily('2026-12-28', 1)], '2026-12-26', 'BUSINESS_DAILY').detail).toMatch(/weekend/)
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
  it('exports the recorded text next to the calculated value', () => {
    const recorded = [{ ...monthly('2026-01-01', [1.5])[0]!, text: '1.500' }, missing('2026-02-01', '2026-02-28', 'SUPPRESSED')]
    const csv = toCsv([{ internalId: 'x', title: 'A, "b"', unit: 'Reais', shownAs: 'Rebase', shownUnit: 'Index', recorded, shown: applyTransform(info(), recorded, { kind: 'rebase', reference: toDay('2026-01-01') }).points }])
    const lines = csv.split('\r\n')
    expect(lines[1]).toBe('x,"A, ""b""",Jan 2026,2026-01-01,2026-01-31,1.500,Reais,OBSERVED,UNSPECIFIED,,2026-12-30,Rebase,100,Index,OBSERVED,UNSPECIFIED')
    expect(lines[2]).toContain(',,Reais,MISSING,UNSPECIFIED,SUPPRESSED,')
  })
})

it('counts repeated findings once', () => {
  const finding = (run: number, period: string | null) => ({ run, period })
  expect(groupRepeated([finding(3, null), finding(2, '2026-01-01'), finding(1, null)], (f) => f.period))
    .toEqual([{ item: finding(3, null), count: 2 }, { item: finding(2, '2026-01-01'), count: 1 }])
})

it.each(EXAMPLES)('example "$name" is a valid workspace', (example) => {
  const workspace = openExample(example, '2026-12-30')
  expect(deserialize(serialize(workspace))).toEqual(workspace)
  expect(new Set(workspace.series.map((s) => s.color)).size).toBe(workspace.series.length)
})
