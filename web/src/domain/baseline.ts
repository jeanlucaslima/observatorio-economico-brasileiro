import type { Day } from './calendar'
import type { Choice } from './transform'
import type { Point } from './types'

interface Range {
  from: Day
  to: Day
}

/** Only a ratio needs a base above zero. A difference can start anywhere. */
export function needsPositiveBase(choice: Choice): boolean {
  return choice === 'rebase' || choice === 'percent-interval'
}

export function firstValue(points: readonly Point[], within: Range, positive: boolean): Point | undefined {
  return points.find((p) => p.start >= within.from && p.start <= within.to && p.value !== null && (!positive || p.value > 0))
}

/**
 * One base for several series: the latest of their first usable values in view, because every series needs a
 * value there. `setBy` names the series that forces the others to a later period than their own first one.
 */
export function commonBase(
  series: readonly { title: string; points: readonly Point[] }[], within: Range, positive: boolean,
): { day: Day; setBy: string | null } | null {
  const firsts = series.flatMap(({ title, points }) => {
    const point = firstValue(points, within, positive)
    return point ? [{ title, point }] : []
  })
  if (!firsts.length) return null
  const latest = firsts.reduce((a, b) => (b.point.start > a.point.start ? b : a))
  const day = latest.point.start
  return { day, setBy: firsts.some((f) => f.point.end < day) ? latest.title : null }
}
