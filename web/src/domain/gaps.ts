import { nextStart, type Day, type Period } from './calendar'
import type { Frequency, MissingReason, PlottedPoint } from './types'

/** Longest distance between two business days that weekends and holidays explain. */
const BUSINESS_GAP_DAYS = 7

/**
 * Why there is no value over a span of days.
 * - a `MissingReason`: the source reports the period without a value
 * - `AMBIGUOUS`: several versions may have been current
 * - `NOT_CALCULATED`: the calculation has no base there
 * - `ABSENT`: nothing at all is recorded, and the frequency says something should be
 */
export type GapReason = MissingReason | 'AMBIGUOUS' | 'NOT_CALCULATED' | 'ABSENT'

export interface Gap {
  start: Day
  end: Day
  reason: GapReason
}

export interface Path {
  /** Points that have a value. */
  drawn: (PlottedPoint & { value: number })[]
  /** `joined[i]` is true if nothing is missing between drawn points i-1 and i. */
  joined: boolean[]
  gaps: Gap[]
}

export function buildPath(points: readonly PlottedPoint[], frequency: Frequency): Path {
  const drawn: Path['drawn'] = []
  const joined: boolean[] = []
  const gaps: Gap[] = []
  let missingSince = false
  let previous: PlottedPoint | null = null
  for (const p of points) {
    if (previous && !follows(frequency, previous.start, p.start) && frequency !== 'IRREGULAR') {
      gaps.push({ start: previous.end + 1, end: p.start - 1, reason: 'ABSENT' })
    }
    previous = p
    if (p.value === null) {
      const reason = p.missingReason ?? (p.kind === 'AMBIGUOUS' ? 'AMBIGUOUS' : p.note ? 'NOT_CALCULATED' : 'NOT_STATED')
      gaps.push({ start: p.start, end: p.end, reason })
      missingSince = true
      continue
    }
    const last = drawn.at(-1)
    joined.push(last !== undefined && !missingSince && follows(frequency, last.start, p.start))
    drawn.push(p as PlottedPoint & { value: number })
    missingSince = false
  }
  return { drawn, joined, gaps }
}

export interface Absence extends Period {
  /** Null if the frequency does not say how many periods there should be. */
  periods: number | null
}

/** Stretches inside a history for which nothing at all is recorded. */
export function absences(points: readonly Period[], frequency: Frequency): Absence[] {
  const result: Absence[] = []
  points.forEach((p, i) => {
    const before = points[i - 1]
    if (!before || frequency === 'IRREGULAR' || follows(frequency, before.start, p.start)) return
    let periods: number | null = 0
    for (let next = nextStart(frequency, before.start); next !== p.start; next = nextStart(frequency, next)) {
      if (next === null || next > p.start) { periods = null; break }
      periods++
    }
    result.push({ start: before.end + 1, end: p.start - 1, periods })
  })
  return result
}

/** Irregular series never join: their frequency does not say whether anything lies in between. */
function follows(frequency: Frequency, a: Day, b: Day): boolean {
  if (frequency === 'BUSINESS_DAILY') return b - a <= BUSINESS_GAP_DAYS
  return nextStart(frequency, a) === b
}
