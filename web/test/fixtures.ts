import { addMonths, toDay } from '../src/domain/calendar'
import type { MissingReason, Point, SeriesInfo } from '../src/domain/types'

export function info(change: Partial<SeriesInfo> = {}): SeriesInfo {
  return {
    id: 'U2VyaWVzOng=', externalCode: 'x', title: 'X', origin: 'STATED', frequency: 'MONTHLY', transformation: 'NONE',
    unit: { code: 'brl-million', name: 'Millions of reais', symbol: 'R$ mi' }, dimensions: [],
    indicator: { id: 'i', code: 'i', name: 'I', producer: null },
    dataset: { id: 'd', code: 'd', title: 'D', publisher: null },
    ...change,
  }
}

export function point(start: string, end: string, value: number, change: Partial<Point> = {}): Point {
  return {
    start: toDay(start), end: toDay(end), text: String(value), value, kind: 'OBSERVED', stage: 'UNSPECIFIED',
    missingReason: null, knownFrom: '2026-12-30', revisionCount: 1, ...change,
  }
}

export function missing(start: string, end: string, missingReason: MissingReason): Point {
  return { ...point(start, end, 0), text: null, value: null, kind: 'MISSING', missingReason }
}

export function daily(date: string, value: number): Point {
  return point(date, date, value)
}

/** Consecutive months from `start`. */
export function monthly(start: string, values: number[], months = 1): Point[] {
  return values.map((value, i) => {
    const from = addMonths(toDay(start), i * months)!
    return { ...point(start, start, value), start: from, end: addMonths(from, months)! - 1 }
  })
}
