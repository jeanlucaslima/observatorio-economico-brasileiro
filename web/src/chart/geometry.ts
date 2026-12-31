import type { Day, Period } from '../domain/calendar'
import { lastStartingBy } from '../domain/calendar'

/**
 * The time axis. Lightweight Charts gives every known time the same width, whatever the time between them.
 * The chart therefore gets one empty point for every calendar day, so equal time takes equal width.
 */
export interface Calendar {
  from: Day
  to: Day
}

export function calendarOf(series: readonly (readonly Period[])[]): Calendar | null {
  let from = Infinity
  let to = -Infinity
  for (const points of series) {
    if (!points.length) continue
    from = Math.min(from, points[0]!.start)
    to = Math.max(to, points.at(-1)!.end)
  }
  return from <= to ? { from, to } : null
}

/** The part of `range` that has data. Null, which means everything, if there is no such part. */
export function clampRange(range: Calendar | null, calendar: Calendar | null): Calendar | null {
  if (!range || !calendar) return null
  const from = Math.max(range.from, calendar.from)
  const to = Math.min(range.to, calendar.to)
  return from < to ? { from, to } : null
}

/** One time per day, in the seconds the library expects. */
export function calendarTimes(calendar: Calendar): number[] {
  return Array.from({ length: calendar.to - calendar.from + 1 }, (_, i) => (calendar.from + i) * 86_400)
}

/**
 * The points of the hidden series that spans the time axis. All are empty but the last: the library lets nobody
 * scroll past the last point with data, so periods without a value at the end could not be reached.
 */
export function timeline(calendar: Calendar): { time: number; value?: number }[] {
  return calendarTimes(calendar).map((time, i, all) => (i === all.length - 1 ? { time, value: 0 } : { time }))
}

/** Maps days to pixels. A period covers the pixels from its first day up to the day after its last. */
export interface Scale {
  origin: Day
  /** Pixel of `origin`. */
  x0: number
  pixelsPerDay: number
}

export function xOf(scale: Scale, day: Day): number {
  return scale.x0 + (day - scale.origin) * scale.pixelsPerDay
}

/** First and one past the last index needed to draw between two days, with one neighbour on each side. */
export function sliceFor(points: readonly Period[], from: Day, to: Day): [number, number] {
  const first = Math.max(0, lastStartingBy(points, from) - 1)
  const last = Math.min(points.length, lastStartingBy(points, to) + 2)
  return [first, Math.max(first, last)]
}

export interface XY {
  x: number
  y: number
}

/** Keeps the first, lowest, highest and last point of every pixel column, so no extreme disappears. */
export function thin(points: readonly XY[]): XY[] {
  const result: XY[] = []
  let i = 0
  while (i < points.length) {
    const column = Math.floor(points[i]!.x)
    let end = i
    let low = i
    let high = i
    while (end < points.length && Math.floor(points[end]!.x) === column) {
      if (points[end]!.y < points[low]!.y) low = end
      if (points[end]!.y > points[high]!.y) high = end
      end++
    }
    for (const k of [...new Set([i, Math.min(low, high), Math.max(low, high), end - 1])]) result.push(points[k]!)
    i = end
  }
  return result
}

/** How a value's kind and stage look. Shape and dash say the kind, a hollow marker says provisional. */
export type Dash = 'solid' | 'provisional' | 'estimated' | 'forecast' | 'scheduled'

export const DASHES: Record<Dash, number[]> = {
  solid: [], provisional: [5, 2], estimated: [8, 4], forecast: [2, 3], scheduled: [9, 3, 2, 3],
}

/** From certain to uncertain, in the order in which calculated values take over the kind of their inputs. */
const CERTAINTY: readonly Dash[] = ['solid', 'provisional', 'estimated', 'scheduled', 'forecast']

export function lessCertain(a: Dash, b: Dash): Dash {
  return CERTAINTY.indexOf(a) >= CERTAINTY.indexOf(b) ? a : b
}

export function dashOf(p: { kind: string; stage: string }): Dash {
  switch (p.kind) {
    case 'ESTIMATED': return 'estimated'
    case 'FORECAST': return 'forecast'
    case 'SCHEDULED': return 'scheduled'
    default: return p.stage === 'PROVISIONAL' ? 'provisional' : 'solid'
  }
}
