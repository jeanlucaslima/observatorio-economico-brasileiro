import {
  addMonths, calendarPeriod, dayLabel, indexContaining, indexStartingAt, lastStartingBy, periodLabel, weekday,
  type Day,
} from './calendar'
import type { Frequency, PlottedPoint, Point, ReleaseStage, SeriesInfo, ValueKind } from './types'
import { originalUnit, unitNature, type DisplayUnit } from './units'
import { FREQUENCY } from './wording'

/** Display calculations. Dates are any day inside the period meant, so one date works for every frequency. */
export type Transform =
  | { kind: 'original' }
  | { kind: 'rebase'; reference: Day }
  /** `percent` divides by the base, `difference` subtracts it. */
  | { kind: 'percent' | 'difference'; basis: Basis }

export type Basis =
  | { type: 'previous' }
  | { type: 'year' }
  | { type: 'interval'; from: Day; to: Day }

export type Choice =
  | 'original' | 'rebase' | 'percent-interval' | 'percent-year' | 'percent-previous'
  | 'difference-interval' | 'difference-year' | 'difference-previous'

export const CHOICES: readonly Choice[] = [
  'original', 'rebase', 'percent-interval', 'percent-year', 'percent-previous',
  'difference-interval', 'difference-year', 'difference-previous',
]

export function choiceOf(transform: Transform): Choice {
  if (transform.kind === 'original' || transform.kind === 'rebase') return transform.kind
  return `${transform.kind}-${transform.basis.type}`
}

export function makeTransform(choice: Choice, reference: Day, interval: { from: Day; to: Day }): Transform {
  switch (choice) {
    case 'original': return { kind: 'original' }
    case 'rebase': return { kind: 'rebase', reference }
    case 'percent-interval': return { kind: 'percent', basis: { type: 'interval', ...interval } }
    case 'percent-year': return { kind: 'percent', basis: { type: 'year' } }
    case 'percent-previous': return { kind: 'percent', basis: { type: 'previous' } }
    case 'difference-interval': return { kind: 'difference', basis: { type: 'interval', ...interval } }
    case 'difference-year': return { kind: 'difference', basis: { type: 'year' } }
    case 'difference-previous': return { kind: 'difference', basis: { type: 'previous' } }
  }
}

export function choiceLabel(choice: Choice, series: SeriesInfo): string {
  const points = unitNature(series.unit.code) !== 'level'
  switch (choice) {
    case 'original': return 'Original values'
    case 'rebase': return 'Rebase to 100'
    case 'percent-interval': return '% change over an interval'
    case 'percent-year': return '% change on a year earlier'
    case 'percent-previous': return '% change on the previous period'
    case 'difference-interval': return points ? 'Percentage points over an interval' : 'Change over an interval'
    case 'difference-year': return points ? 'Percentage points on a year earlier' : 'Change on a year earlier'
    case 'difference-previous':
      return points ? 'Percentage points on the previous period' : 'Change on the previous period'
  }
}

/** Why `choice` makes no sense for this series, or null if it does. `points` may still be loading. */
export function unavailable(choice: Choice, series: SeriesInfo, points: readonly Point[] | null): string | null {
  if (choice === 'original') return null
  if (choice === 'rebase' || choice.startsWith('percent')) {
    if (series.transformation !== 'NONE') {
      return 'The recorded values are already changes, not levels. Compare them in percentage points.'
    }
    if (unitNature(series.unit.code) !== 'level') {
      return 'The values are percentages. A percent change of a percentage misleads; use percentage points.'
    }
    if (points?.some((p) => p.value !== null && p.value < 0)) {
      return 'The series has negative values, so a ratio between two of its values has no clear meaning.'
    }
  }
  if (series.transformation === 'CHANGE_YEAR_TO_DATE' && choice !== 'difference-year') {
    return 'Year-to-date changes restart every January. Only the same period of the year before is comparable.'
  }
  if (choice.endsWith('previous') && series.frequency === 'IRREGULAR') {
    return 'Periods are irregular, so the previous one is not at a fixed distance.'
  }
  if (series.frequency === 'HOURLY') return 'Sub-daily series are not calculated here.'
  return null
}

export interface Transformed {
  points: PlottedPoint[]
  unit: DisplayUnit
  /** Null for original values. */
  calculation: { formula: string; reference: string | null } | null
  /** Set if nothing could be calculated, for example because the reference period has no value. */
  problem: string | null
  /** For a calculation over an interval: on which sides of it there are records that are not shown. */
  outside: { before: boolean; after: boolean } | null
}

export function applyTransform(series: SeriesInfo, points: readonly Point[], transform: Transform): Transformed {
  if (transform.kind === 'original') {
    return { points: points.map(original), unit: originalUnit(series), calculation: null, problem: null, outside: null }
  }
  const reason = unavailable(choiceOf(transform), series, points)
  if (reason) {
    return { points: [], unit: originalUnit(series), calculation: null, problem: reason, outside: null }
  }
  if (transform.kind === 'rebase') return rebase(series, points, transform.reference)
  if (transform.basis.type === 'interval') {
    return overInterval(series, points, transform.kind, transform.basis.from, transform.basis.to)
  }
  return lagged(series, points, transform.kind, transform.basis.type)
}

function original(p: Point): PlottedPoint {
  return {
    start: p.start, end: p.end, value: p.value, kind: p.kind, stage: p.stage,
    missingReason: p.missingReason, note: p.note ?? null, text: p.text,
  }
}

function rebase(series: SeriesInfo, points: readonly Point[], reference: Day): Transformed {
  const unit: DisplayUnit = {
    key: `rebase:${reference}`,
    label: `Index, period of ${dayLabel(reference)} = 100`,
    symbol: 'index',
    caution: null,
  }
  const base = referencePoint(series, points, reference, true)
  const calculation = {
    formula: 'value ÷ value in the reference period × 100',
    reference: base.point ? periodLabel(base.point) : dayLabel(reference),
  }
  if (!base.point) return { points: [], unit, calculation, problem: base.problem, outside: null }
  const b = base.point
  return { points: points.map((p) => derive(p, b, (v, r) => (v / r) * 100)), unit, calculation, problem: null, outside: null }
}

function overInterval(
  series: SeriesInfo, points: readonly Point[], kind: 'percent' | 'difference', from: Day, to: Day,
): Transformed {
  const { unit, scale } = changeUnit(series, kind, `since:${from}`, `since the period of ${dayLabel(from)}`)
  const base = referencePoint(series, points, from, kind === 'percent')
  const calculation = {
    formula: kind === 'percent'
      ? '(value ÷ value in the first period − 1) × 100'
      : `value − value in the first period${scale === 100 ? ', × 100' : ''}`,
    reference: `${base.point ? periodLabel(base.point) : dayLabel(from)}, shown until ${dayLabel(to)}`,
  }
  const failed = (problem: string): Transformed => ({ points: [], unit, calculation, problem, outside: null })
  if (from >= to) return failed('The interval must end after it starts.')
  if (!base.point) return failed(base.problem)
  const b = base.point
  const inside = points.filter((p) => p.start >= b.start && p.start <= to)
  return {
    points: inside.map((p) => derive(p, b, change(kind, scale))), unit, calculation, problem: null,
    outside: { before: points[0]!.start < b.start, after: points.at(-1)!.start > to },
  }
}

function lagged(
  series: SeriesInfo, points: readonly Point[], kind: 'percent' | 'difference', type: 'previous' | 'year',
): Transformed {
  const { unit, scale } = type === 'year'
    ? changeUnit(series, kind, 'year', 'on a year earlier')
    : changeUnit(series, kind, `previous:${series.frequency}`, `on the previous period (${FREQUENCY[series.frequency].toLowerCase()})`)
  const calculate = change(kind, scale)
  const base = type === 'year' ? 'value a year earlier' : 'value in the previous period'
  const result = points.map((p, i): PlottedPoint => {
    if (p.value === null) return derive(p, p, calculate)
    const j = type === 'year' ? yearEarlier(series.frequency, points, p.start) : previous(series.frequency, points, i)
    const b = j >= 0 ? points[j]! : null
    if (!b || b.value === null) {
      return without(p, b ? `no value in ${periodLabel(b)} to compare with` : nothingFor(series.frequency, type, p.start))
    }
    if (kind === 'percent' && b.value <= 0) return without(p, `the value in ${periodLabel(b)} is zero`)
    return derive(p, b, calculate)
  })
  return {
    points: result,
    unit,
    calculation: {
      formula: kind === 'percent' ? `(value ÷ ${base} − 1) × 100` : `value − ${base}${scale === 100 ? ', × 100' : ''}`,
      reference: referenceRule(series.frequency, type),
    },
    problem: result.some((p) => p.value !== null) ? null : 'No period has a value to compare with.',
    outside: null,
  }
}

function nothingFor(frequency: Frequency, type: 'previous' | 'year', start: Day): string {
  if (type === 'previous') return 'nothing recorded for the previous period'
  return frequency === 'BUSINESS_DAILY'
    ? `nothing recorded in the ${BUSINESS_REACH} days up to ${dayLabel(dateYearEarlier(start))}`
    : 'nothing recorded for the same period a year earlier'
}

function referenceRule(frequency: Frequency, type: 'previous' | 'year'): string {
  if (type === 'year') {
    if (frequency === 'BUSINESS_DAILY') {
      return `the last recorded day on or before the same date a year earlier, at most ${BUSINESS_REACH} days back`
    }
    return frequency === 'WEEKLY' ? 'the week 52 weeks earlier' : 'the same calendar period one year earlier'
  }
  return frequency === 'BUSINESS_DAILY'
    ? `the last recorded day before it, at most ${BUSINESS_REACH} days back`
    : 'the calendar period just before it'
}

/** How far a business day may lie from its base. Weekends and holidays explain no longer distance. */
const BUSINESS_REACH = 7

/** 28 February for 29 February. */
function dateYearEarlier(day: Day): Day {
  return addMonths(day, -12) ?? addMonths(day - 1, -12)!
}

/** Lags follow the calendar, not the position in the list, so a gap gives no value instead of a wrong one. */
function yearEarlier(frequency: Frequency, points: readonly Point[], start: Day): number {
  if (frequency === 'BUSINESS_DAILY') {
    // The same date is a weekend in most years, so an exact match would leave out every fourth day or so.
    const target = dateYearEarlier(start)
    const i = lastStartingBy(points, target)
    return i >= 0 && target - points[i]!.start <= BUSINESS_REACH ? i : -1
  }
  const target = frequency === 'WEEKLY' ? start - 364 : addMonths(start, -12)
  return target === null ? -1 : indexStartingAt(points, target)
}

function previous(frequency: Frequency, points: readonly Point[], i: number): number {
  const start = points[i]!.start
  if (frequency === 'BUSINESS_DAILY') {
    const before = points[i - 1]
    return before && start - before.start <= BUSINESS_REACH ? i - 1 : -1
  }
  const months = { MONTHLY: 1, QUARTERLY: 3, YEARLY: 12 }[frequency as string]
  const target = months ? addMonths(start, -months) : start - (frequency === 'WEEKLY' ? 7 : 1)
  return target === null ? -1 : indexStartingAt(points, target)
}

/** A change since 2015 and one since 2020 are different measures, so key and label both say what the base is. */
function changeUnit(
  series: SeriesInfo, kind: 'percent' | 'difference', base: string, words: string,
): { unit: DisplayUnit; scale: number } {
  if (kind === 'percent') {
    return { unit: { key: `unit:percent:${base}`, label: `Percent change ${words}`, symbol: '%', caution: null }, scale: 1 }
  }
  const nature = unitNature(series.unit.code)
  if (nature !== 'level') {
    return {
      unit: { key: `unit:percentage-points:${base}`, label: `Percentage points ${words}`, symbol: 'p.p.', caution: null },
      scale: nature === 'fraction' ? 100 : 1,
    }
  }
  const own = originalUnit(series)
  return { unit: { ...own, key: `difference:${own.key}:${base}`, label: `Change ${words}, ${own.label}` }, scale: 1 }
}

function change(kind: 'percent' | 'difference', scale: number) {
  return (value: number, base: number) => (kind === 'percent' ? (value / base - 1) * 100 : (value - base) * scale)
}

/** The period containing `day`. Says what is wrong instead of picking a neighbour. */
function referencePoint(
  series: SeriesInfo, points: readonly Point[], day: Day, divides: boolean,
): { point: Point & { value: number }; problem: null } | { point: null; problem: string } {
  const i = indexContaining(points, day)
  const point = points[i]
  if (point && point.value !== null) {
    if (divides && point.value <= 0) {
      return { point: null, problem: `The value in ${periodLabel(point)} is not above zero, so nothing can be divided by it.` }
    }
    return { point: point as Point & { value: number }, problem: null }
  }
  const period = point ?? calendarPeriod(series.frequency, day)
  const name = period ? periodLabel(period) : dayLabel(day)
  const onWeekday = series.frequency === 'BUSINESS_DAILY' ? ` (a ${weekday(day)})` : ''
  return { point: null, problem: `No value for the reference period, ${name}${onWeekday}.${nearest(points, day)}` }
}

function nearest(points: readonly Point[], day: Day): string {
  const i = lastStartingBy(points, day)
  const before = points.slice(0, i + 1).findLast((p) => p.value !== null && p.end < day)
  const after = points.slice(i + 1).find((p) => p.value !== null)
  const names = [before, after].filter((p) => p !== undefined).map((p) => periodLabel(p))
  return names.length ? ` The nearest with a value: ${names.join(' and ')}.` : ''
}

function without(p: Point, note: string): PlottedPoint {
  return { ...original(p), value: null, text: null, note }
}

/** A calculated value is no more certain than its least certain input. */
function derive(p: Point, base: Point, calculate: (value: number, base: number) => number): PlottedPoint {
  if (p.value === null || base.value === null) return { ...original(p), text: null }
  const value = calculate(p.value, base.value)
  return {
    start: p.start, end: p.end, value: Number.isFinite(value) ? value : null,
    kind: leastCertain(p.kind, base.kind), stage: leastFinal(p.stage, base.stage),
    missingReason: null, note: null, text: null,
  }
}

const CERTAINTY: readonly ValueKind[] = ['OBSERVED', 'ESTIMATED', 'SCHEDULED', 'FORECAST']

export function leastCertain(a: ValueKind, b: ValueKind): ValueKind {
  return CERTAINTY.indexOf(a) >= CERTAINTY.indexOf(b) ? a : b
}

export function leastFinal(a: ReleaseStage, b: ReleaseStage): ReleaseStage {
  if (a === 'PROVISIONAL' || b === 'PROVISIONAL') return 'PROVISIONAL'
  return a === 'FINAL' && b === 'FINAL' ? 'FINAL' : 'UNSPECIFIED'
}
