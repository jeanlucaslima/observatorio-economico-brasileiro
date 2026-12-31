import { lastStartingBy, type Day } from './calendar'
import type { PlottedPoint, Point } from './types'

/**
 * The last `years` before today, or before the last recorded period if that is earlier. Forecast and scheduled
 * periods stay in view to the right, up to as much time as is shown of the past.
 */
export function presetRange(
  years: number, series: readonly (readonly (Point | PlottedPoint)[])[], today: Day,
): { from: Day; to: Day } | null {
  const held = series.filter((points) => points.length)
  if (!held.length) return null
  const first = Math.min(...held.map((points) => points[0]!.start))
  const end = Math.max(...held.map((points) => points.at(-1)!.end))
  const recorded = held.flatMap((points) =>
    points.slice(0, lastStartingBy(points, today) + 1).findLast((p) => p.kind !== 'FORECAST' && p.kind !== 'SCHEDULED')?.end ?? [])
  const anchor = recorded.length ? Math.min(today, Math.max(...recorded)) : Math.min(today, end)
  const length = Math.round(years * 365.25)
  // With only future periods held, today lies before all of them.
  if (anchor <= first) return { from: first, to: Math.min(end, first + length) }
  return { from: Math.max(first, anchor - length), to: Math.min(end, anchor + length) }
}
