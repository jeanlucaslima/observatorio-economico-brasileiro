import { dayLabel, indexContaining, periodLabel, toIso, type Day } from './calendar'
import { formatComputed, groupDigits } from './decimal'
import type { Gap } from './gaps'
import type { Frequency, PlottedPoint } from './types'
import { GAP, markText } from './wording'

export interface Readout {
  /** The period the value belongs to, which may be much longer than the day asked about. */
  period: string | null
  value: string | null
  /** Kind and stage if not ordinary, or why there is no value. */
  detail: string | null
}

export function valueText(p: PlottedPoint): string | null {
  if (p.text !== null) return groupDigits(p.text)
  return p.value === null ? null : formatComputed(p.value)
}

export function noValueText(p: PlottedPoint): string {
  if (p.note) return `Not calculated: ${p.note}`
  return GAP[p.missingReason ?? (p.kind === 'AMBIGUOUS' ? 'AMBIGUOUS' : 'NOT_STATED')]
}

/** What a series says about `day`: the value of the period containing it, or the reason there is none. */
export function readAt(points: readonly PlottedPoint[], gaps: readonly Gap[], frequency: Frequency, day: Day): Readout {
  const p = points[indexContaining(points, day)]
  if (p) {
    const value = valueText(p)
    return { period: periodLabel(p), value, detail: value === null ? noValueText(p) : markText(p.kind, p.stage) }
  }
  const nothing = (detail: string): Readout => ({ period: null, value: null, detail })
  const first = points[0]
  if (!first) return nothing('No values')
  if (day < first.start) return nothing(`Starts ${periodLabel(first)}`)
  if (day > points.at(-1)!.end) return nothing(`Ends ${periodLabel(points.at(-1)!)}`)
  if (gaps.some((g) => g.start <= day && day <= g.end)) return nothing('No record for this period')
  return nothing(frequency === 'BUSINESS_DAILY'
    ? `No value for ${dayLabel(day)}: a weekend, a holiday or not published`
    : `No period covers ${toIso(day)}`)
}
