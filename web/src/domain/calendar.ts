import type { Frequency } from './types'

/** Days since 1970-01-01. Periods are spans of whole days, so no time zone is involved. */
export type Day = number

export interface Period {
  start: Day
  end: Day
}

const MS_PER_DAY = 86_400_000
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
const WEEKDAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday']

export function toDay(iso: string): Day {
  const day = parseDay(iso)
  if (day === null) throw new Error(`Not a date: ${iso}`)
  return day
}

/** Null unless `iso` is a real date written YYYY-MM-DD. */
export function parseDay(iso: string): Day | null {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(iso)) return null
  const ms = Date.parse(`${iso}T00:00:00Z`)
  if (Number.isNaN(ms)) return null
  const day = ms / MS_PER_DAY
  // Date.parse accepts 2023-02-30 in some engines and moves it.
  return toIso(day) === iso ? day : null
}

export function toIso(day: Day): string {
  return new Date(day * MS_PER_DAY).toISOString().slice(0, 10)
}

export function parts(day: Day): { year: number; month: number; date: number } {
  const d = new Date(day * MS_PER_DAY)
  return { year: d.getUTCFullYear(), month: d.getUTCMonth(), date: d.getUTCDate() }
}

export function dayOf(year: number, month: number, date: number): Day {
  return Date.UTC(year, month, date) / MS_PER_DAY
}

export function weekday(day: Day): string {
  return WEEKDAYS[new Date(day * MS_PER_DAY).getUTCDay()]!
}

/** The same day of the month `months` later. Null if that month has no such day. */
export function addMonths(day: Day, months: number): Day | null {
  const { year, month, date } = parts(day)
  const moved = dayOf(year, month + months, date)
  return parts(moved).date === date ? moved : null
}

/**
 * Where the next period starts if none is skipped. Null where the frequency does not say:
 * business days depend on a holiday calendar we do not hold, irregular series have no rule.
 */
export function nextStart(frequency: Frequency, start: Day): Day | null {
  switch (frequency) {
    case 'DAILY': return start + 1
    case 'WEEKLY': return start + 7
    case 'MONTHLY': return addMonths(start, 1)
    case 'QUARTERLY': return addMonths(start, 3)
    case 'YEARLY': return addMonths(start, 12)
    default: return null
  }
}

/** The calendar period of a regular frequency that contains `day`. Null where there is no such rule. */
export function calendarPeriod(frequency: Frequency, day: Day): Period | null {
  const { year, month } = parts(day)
  const months = { MONTHLY: 1, QUARTERLY: 3, YEARLY: 12 }[frequency as string]
  if (months !== undefined) {
    const first = Math.floor(month / months) * months
    return { start: dayOf(year, first, 1), end: dayOf(year, first + months, 1) - 1 }
  }
  if (frequency === 'DAILY' || frequency === 'BUSINESS_DAILY') return { start: day, end: day }
  return null
}

export function dayLabel(day: Day): string {
  const { year, month, date } = parts(day)
  return `${date} ${MONTHS[month]} ${year}`
}

/** Names a period by its real span: "Q3 2026" only if it is that quarter. */
export function periodLabel(period: Period): string {
  const { start, end } = period
  if (start === end) return dayLabel(start)
  const a = parts(start)
  if (calendarPeriod('YEARLY', start)!.start === start && calendarPeriod('YEARLY', start)!.end === end) {
    return `${a.year}`
  }
  const quarter = calendarPeriod('QUARTERLY', start)!
  if (quarter.start === start && quarter.end === end) return `Q${a.month / 3 + 1} ${a.year}`
  const month = calendarPeriod('MONTHLY', start)!
  if (month.start === start && month.end === end) return `${MONTHS[a.month]} ${a.year}`
  return `${dayLabel(start)} to ${dayLabel(end)}`
}

/** Index of the last item starting on or before `day`, or -1. Items are ordered by start. */
export function lastStartingBy(items: readonly Period[], day: Day): number {
  let low = 0
  let high = items.length
  while (low < high) {
    const mid = (low + high) >> 1
    if (items[mid]!.start <= day) low = mid + 1
    else high = mid
  }
  return low - 1
}

/** Index of the item whose period contains `day`, or -1. Never a neighbour. */
export function indexContaining(items: readonly Period[], day: Day): number {
  const i = lastStartingBy(items, day)
  return i >= 0 && items[i]!.end >= day ? i : -1
}

export function indexStartingAt(items: readonly Period[], start: Day): number {
  const i = lastStartingBy(items, start)
  return i >= 0 && items[i]!.start === start ? i : -1
}
