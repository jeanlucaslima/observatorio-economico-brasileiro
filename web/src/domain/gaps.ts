import { nextStart, type Day } from './calendar'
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
      // On business days a calculation without a base is like a day without a quote, judged by distance below.
      if (reason === 'NOT_CALCULATED' && frequency === 'BUSINESS_DAILY') continue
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

/** Irregular series never join: their frequency does not say whether anything lies in between. */
function follows(frequency: Frequency, a: Day, b: Day): boolean {
  if (frequency === 'BUSINESS_DAILY') return b - a <= BUSINESS_GAP_DAYS
  return nextStart(frequency, a) === b
}
