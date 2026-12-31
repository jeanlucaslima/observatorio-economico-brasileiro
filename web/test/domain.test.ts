import { describe, expect, it } from 'vitest'
import {
  addMonths, calendarPeriod, indexContaining, nextStart, parseDay, periodLabel, toDay, toIso,
} from '../src/domain/calendar'
import { formatAxis, formatComputed, groupDigits, shorten, toNumber } from '../src/domain/decimal'
import { buildPath } from '../src/domain/gaps'
import { arrangePanes, paneForNew, panesByUnit, type PlacedSeries } from '../src/domain/layout'
import { originalUnit } from '../src/domain/units'
import { deserialize, EMPTY, newSeries, serialize, seriesId, type Workspace } from '../src/domain/workspace'
import { applyTransform } from '../src/domain/transform'
import type { Frequency, Transformation } from '../src/domain/types'
import { daily, info, missing, monthly, point } from './fixtures'

describe('calendar', () => {
  it('round-trips dates, also before 1970', () => {
    for (const iso of ['1940-07-01', '1969-12-31', '1970-01-01', '2024-02-29', '2026-12-30']) {
      expect(toIso(toDay(iso))).toBe(iso)
    }
  })
  it('rejects dates that do not exist', () => {
    for (const iso of ['2023-02-30', '2026-13-01', '2026-1-1', '', 'x']) expect(parseDay(iso)).toBeNull()
  })
  it('has no same day a year before 29 February', () => {
    expect(addMonths(toDay('2024-02-29'), -12)).toBeNull()
    expect(toIso(addMonths(toDay('2025-01-01'), -12)!)).toBe('2024-01-01')
  })
  it('knows the next period only where the frequency fixes it', () => {
    expect(toIso(nextStart('QUARTERLY', toDay('2025-10-01'))!)).toBe('2026-01-01')
    expect(nextStart('BUSINESS_DAILY', 0)).toBeNull()
    expect(nextStart('IRREGULAR', 0)).toBeNull()
  })
  it('labels a period by its real span', () => {
    const span = (start: string, end: string) => periodLabel({ start: toDay(start), end: toDay(end) })
    expect(span('2026-07-01', '2026-09-30')).toBe('Q3 2026')
    expect(span('2026-07-01', '2026-07-31')).toBe('Jul 2026')
    expect(span('2026-01-01', '2026-12-31')).toBe('2026')
    expect(span('2026-12-30', '2026-12-30')).toBe('30 Dec 2026')
    expect(span('2026-12-19', '2026-12-25')).toBe('19 Dec 2026 to 25 Dec 2026')
  })
  it('finds the period containing a day, never a neighbour', () => {
    const points = [...monthly('2026-01-01', [1, 2]), ...monthly('2026-04-01', [4])]
    expect(indexContaining(points, toDay('2026-02-28'))).toBe(1)
    expect(indexContaining(points, toDay('2026-03-01'))).toBe(-1)
    expect(indexContaining(points, toDay('2026-04-30'))).toBe(2)
    expect(indexContaining(points, toDay('2026-05-01'))).toBe(-1)
    expect(indexContaining(points, toDay('2025-12-31'))).toBe(-1)
  })
  it('gives calendar quarters', () => {
    const q = calendarPeriod('QUARTERLY', toDay('2026-08-15'))!
    expect([toIso(q.start), toIso(q.end)]).toEqual(['2026-07-01', '2026-09-30'])
  })
})

describe('decimal text', () => {
  it('groups digits and keeps every one of them', () => {
    expect(groupDigits('1234567.500')).toBe('1,234,567.500')
    expect(groupDigits('-0.10')).toBe('-0.10')
    expect(groupDigits('12345678901234567890.123456789')).toBe('12,345,678,901,234,567,890.123456789')
    expect(groupDigits('1E+3')).toBe('1E+3')
  })
  it('reads numbers without turning nothing into zero', () => {
    expect(toNumber(null)).toBeNull()
    expect(toNumber('')).toBeNull()
    expect(toNumber('1E+3')).toBe(1000)
  })
  it('labels axes without binary noise', () => {
    expect(formatAxis(0.1 + 0.2)).toBe('0.3')
    expect(formatAxis(45_600_000)).toBe('45.6M')
  })
  it('shortens long decimals for reading and leaves short ones alone', () => {
    expect(shorten('193321.39472490305')).toBe('193,321.4')
    expect(shorten('5.434312345')).toBe('5.434')
    expect(shorten('0.0000000076183412')).toBe('7.618e-9')
    expect(['5.4321', '1234567.89', '-12345678901', '0.10'].map(shorten)).toEqual(['5.4321', '1,234,567.89', '-12,345,678,901', '0.10'])
  })
  it('never shows a small value as zero', () => {
    expect(formatComputed(7.6183e-9)).toBe('7.618e-9')
    expect(formatAxis(-7.6183e-9)).toBe('-7.62e-9')
    expect(formatComputed(0)).toBe('0')
  })
})

describe('gaps', () => {
  const path = (points: ReturnType<typeof monthly>, frequency: Parameters<typeof buildPath>[1]) =>
    buildPath(applyTransform(info({ frequency }), points, { kind: 'original' }).points, frequency)

  it('breaks at a missing period and says why', () => {
    const points = [...monthly('2026-01-01', [1]), missing('2026-02-01', '2026-02-28', 'SUPPRESSED'), ...monthly('2026-03-01', [3, 4])]
    const { joined, gaps, drawn } = path(points, 'MONTHLY')
    expect(joined).toEqual([false, false, true])
    expect(gaps).toEqual([{ start: toDay('2026-02-01'), end: toDay('2026-02-28'), reason: 'SUPPRESSED' }])
    expect(drawn.map((p) => p.value)).toEqual([1, 3, 4])
  })
  it('tells absent periods from missing ones', () => {
    const { joined, gaps } = path([...monthly('2026-01-01', [1]), ...monthly('2026-04-01', [4])], 'MONTHLY')
    expect(joined).toEqual([false, false])
    expect(gaps).toEqual([{ start: toDay('2026-02-01'), end: toDay('2026-03-31'), reason: 'ABSENT' }])
  })
  it('lets weekends and holidays pass on business days, but not longer silences', () => {
    const { joined } = path([daily('2026-12-24', 1), daily('2026-12-28', 2), daily('2026-12-29', 3), daily('2027-01-07', 4)], 'BUSINESS_DAILY')
    expect(joined).toEqual([false, true, true, false])
  })
  it('never joins irregular periods', () => {
    const { joined, gaps } = path(monthly('2026-01-01', [1, 2]), 'IRREGULAR')
    expect(joined).toEqual([false, false])
    expect(gaps).toEqual([])
  })
})

describe('layout', () => {
  const placed = (id: string, pane: number, code: string, ownScale = false): PlacedSeries => ({
    id, indicatorId: id, pane, ownScale, unit: originalUnit(info({ unit: { code, name: code, symbol: code } })),
  })
  it('shares an axis only between equal units, right side first', () => {
    const [pane] = arrangePanes([placed('a', 0, 'mwh'), placed('b', 0, 'brl'), placed('c', 0, 'mwh')])
    expect(pane!.axes.map((a) => [a.side, a.seriesIds])).toEqual([['right', ['a', 'c']], ['left', ['b']]])
  })
  it('sends a third unit to a pane of its own', () => {
    const panes = arrangePanes([placed('a', 0, 'mwh'), placed('b', 0, 'brl'), placed('c', 0, 'usd'), placed('d', 1, 'kg')])
    expect(panes.map((p) => [p.overflow, p.axes.flatMap((a) => a.seriesIds)])).toEqual([
      [false, ['a', 'b']], [true, ['c']], [false, ['d']],
    ])
  })
  it('flags an axis whose unit does not say what each series is a share of', () => {
    const [pane] = arrangePanes([placed('a', 0, 'percent'), placed('b', 0, 'percent')])
    expect(pane!.axes[0]).toMatchObject({ label: 'percent', caution: 'same unit, different things measured' })
    expect(arrangePanes([placed('a', 0, 'mwh'), placed('b', 0, 'mwh')])[0]!.axes[0]!.caution).toBeNull()
    expect(arrangePanes([placed('a', 0, 'index-2010-100'), placed('b', 0, 'index-2010-100')])[0]!.axes[0]!.caution).toMatch(/different things/)
    expect(arrangePanes([placed('a', 0, 'brl-million'), placed('b', 0, 'brl-million')])[0]!.axes[0]!.caution).toMatch(/current and others at constant prices/)
  })
  it('keeps percent and percent per year apart', () => {
    expect(arrangePanes([placed('a', 0, 'percent'), placed('b', 0, 'percent-per-year')])[0]!.axes).toHaveLength(2)
  })
  it('keeps published changes apart from levels and from changes over another time', () => {
    const percent = (id: string, transformation: Transformation, frequency: Frequency = 'MONTHLY') => ({
      ...placed(id, 0, 'percent'), unit: originalUnit(info({ frequency, transformation, unit: { code: 'percent', name: 'Percent', symbol: '%' } })),
    })
    const axes = arrangePanes([
      percent('level', 'NONE'), percent('month', 'CHANGE_ON_PREVIOUS_PERIOD'), percent('quarter', 'CHANGE_ON_PREVIOUS_PERIOD', 'QUARTERLY'),
      percent('year', 'CHANGE_OVER_12_MONTHS'), percent('year too', 'CHANGE_OVER_12_MONTHS'), percent('ytd', 'CHANGE_YEAR_TO_DATE'),
    ]).flatMap((p) => p.axes)
    expect(axes.map((a) => [a.label, a.seriesIds.length])).toEqual([
      ['Percent', 1], ['Percent, change on the previous period (monthly)', 1], ['Percent, change on the previous period (quarterly)', 1],
      ['Percent, change over 12 months', 2], ['Percent, year-to-date change', 1],
    ])
  })
  it('gives a series its own scale on request', () => {
    expect(arrangePanes([placed('a', 0, 'mwh'), placed('b', 0, 'mwh', true)])[0]!.axes).toHaveLength(2)
  })
  it('places a new series with its unit, otherwise alone', () => {
    const existing = [placed('a', 0, 'mwh'), placed('b', 1, 'brl')]
    expect(paneForNew(existing, originalUnit(info({ unit: { code: 'brl', name: '', symbol: '' } })), [0, 1])).toBe(1)
    expect(paneForNew(existing, originalUnit(info({ unit: { code: 'kg', name: '', symbol: '' } })), [0, 1])).toBe(2)
    // Pane 4 belongs to a series still loading, whose unit is not known yet.
    expect(paneForNew(existing, originalUnit(info({ unit: { code: 'kg', name: '', symbol: '' } })), [0, 1, 4])).toBe(5)
    expect(paneForNew([], originalUnit(info()), [0])).toBe(1)
    expect(panesByUnit([placed('a', 5, 'mwh'), placed('b', 5, 'brl'), placed('c', 9, 'mwh')])).toEqual([0, 1, 0])
  })
})

describe('workspace', () => {
  const id = seriesId('bcb-sgs-1')
  const full: Workspace = {
    ...EMPTY,
    name: 'Câmbio',
    range: { from: toDay('2020-01-01'), to: toDay('2026-12-30') },
    asOf: '2026-12-30',
    series: [{ ...newSeries(EMPTY, id, 0), transform: { kind: 'percent', basis: { type: 'interval', from: toDay('2020-01-01'), to: toDay('2021-01-01') } } }],
  }
  it('survives a round trip', () => {
    expect(deserialize(serialize(full))).toEqual(full)
  })
  it('refuses what is not a workspace', () => {
    for (const text of ['', '{', 'null', '[]', '{"version":2,"series":[]}', '{"version":1}']) expect(deserialize(text)).toBeNull()
  })
  it('drops invalid parts', () => {
    const read = deserialize(JSON.stringify({
      version: 1, name: 3, asOf: '2026-13-01', recordedBy: 'yesterday', range: { from: '2026-01-01', to: '2025-01-01' }, paneHeights: [-1],
      series: [{ id: 'nope' }, { id, color: 99, pane: -1, transform: { kind: 'rebase', reference: 'x' } }, { id }],
    }))
    expect(read).toEqual({ ...EMPTY, series: [{ ...newSeries(EMPTY, id, 0) }] })
  })
  it('opens a workspace saved before adjustments existed, and trusts nothing in a later one', () => {
    const adjust = (raw: object) => deserialize(JSON.stringify({ version: 1, series: [{ id, ...raw }] }))!.series[0]!.adjust
    expect(adjust({})).toEqual({ sum: false, real: false })
    for (const raw of [null, 'real', 1, [true], { sum: 1, real: 'true' }]) expect(adjust({ adjust: raw })).toEqual({ sum: false, real: false })
    expect(adjust({ adjust: { sum: true, real: 'yes', evil: 1 } })).toEqual({ sum: true, real: false })
    const saved = { ...full, series: [{ ...full.series[0]!, adjust: { sum: true, real: true } }] }
    expect(deserialize(serialize(saved))).toEqual(saved)
  })
  it('accepts only the canonical ID of a series', () => {
    const accepted = (raw: string) => deserialize(JSON.stringify({ version: 1, series: [{ id: raw }] })) !== null
    expect(accepted(id)).toBe(true)
    const padded = seriesId('bcb-sgs-10')
    expect(padded).toMatch(/=$/)
    expect([padded, padded.replace(/=+$/, ''), `${id.slice(0, 6)} ${id.slice(6)}`, `${id}\n`, btoa('Series:'), btoa('Series:a b'), btoa('Indicator:a')].map(accepted))
      .toEqual([true, false, false, false, false, false, false])
  })
  it('gives each new series a free colour', () => {
    const one = { ...EMPTY, series: [newSeries(EMPTY, id, 0)] }
    expect(newSeries(one, 'x', 0).color).toBe(1)
  })
})

it('fixtures hold what they say', () => {
  expect(point('2026-01-01', '2026-01-31', 1.5).text).toBe('1.5')
})
