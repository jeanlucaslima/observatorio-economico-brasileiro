import { dayLabel, indexContaining, periodLabel, toIso, type Day } from './calendar'
import { formatComputed, groupDigits, shorten } from './decimal'
import type { Gap } from './gaps'
import type { Transformed } from './transform'
import type { Frequency, PlottedPoint } from './types'
import { GAP, markText } from './wording'

export interface Readout {
  /** The period the value belongs to, which may be much longer than the day asked about. */
  period: string | null
  /** Short enough to read at a glance. */
  value: string | null
  /** Every recorded digit. */
  exact: string | null
  /** Kind and stage if not ordinary, or why there is no value. */
  detail: string | null
}

/** With every recorded digit. */
export function valueText(p: PlottedPoint): string | null {
  if (p.text !== null) return groupDigits(p.text)
  return p.value === null ? null : formatComputed(p.value)
}

export function shortText(p: PlottedPoint): string | null {
  return p.text === null ? valueText(p) : shorten(p.text)
}

export function noValueText(p: PlottedPoint): string {
  if (p.note) return `Not calculated: ${p.note}`
  return GAP[p.missingReason ?? (p.kind === 'AMBIGUOUS' ? 'AMBIGUOUS' : 'NOT_STATED')]
}

/** What a series says about `day`: the value of the period containing it, or the reason there is none. */
export function readAt(
  { points, outside }: Pick<Transformed, 'points' | 'outside'>, gaps: readonly Gap[], frequency: Frequency, day: Day,
): Readout {
  const p = points[indexContaining(points, day)]
  if (p) {
    const exact = valueText(p)
    return { period: periodLabel(p), value: shortText(p), exact, detail: exact === null ? noValueText(p) : markText(p.kind, p.stage) }
  }
  const nothing = (detail: string): Readout => ({ period: null, value: null, exact: null, detail })
  const first = points[0]
  if (!first) return nothing('No values')
  if (day < first.start) return nothing(`${outside?.before ? 'Outside the chosen interval, which starts' : 'Starts'} ${periodLabel(first)}`)
  const last = points.at(-1)!
  if (day > last.end) return nothing(`${outside?.after ? 'Outside the chosen interval, which ends' : 'Ends'} ${periodLabel(last)}`)
  if (gaps.some((g) => g.start <= day && day <= g.end)) return nothing('No record for this period')
  return nothing(frequency === 'BUSINESS_DAILY'
    ? `No value for ${dayLabel(day)}: a weekend, a holiday or not published`
    : `No period covers ${toIso(day)}`)
}
