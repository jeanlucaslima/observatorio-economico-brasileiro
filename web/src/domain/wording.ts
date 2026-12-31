import type { GapReason } from './gaps'
import type { Frequency, ReleaseStage, Transformation, ValueKind } from './types'

export const FREQUENCY: Record<Frequency, string> = {
  HOURLY: 'Hourly', DAILY: 'Daily', BUSINESS_DAILY: 'Business days', WEEKLY: 'Weekly',
  MONTHLY: 'Monthly', QUARTERLY: 'Quarterly', YEARLY: 'Yearly', IRREGULAR: 'Irregular',
}

export const TRANSFORMATION: Record<Transformation, string> = {
  NONE: 'None recorded',
  CHANGE_ON_PREVIOUS_PERIOD: 'Change on the previous period, as published',
  CHANGE_OVER_12_MONTHS: 'Change over 12 months, as published',
  CHANGE_YEAR_TO_DATE: 'Year-to-date change, as published; the title says what it is compared with',
}

export const KIND: Record<ValueKind, string> = {
  OBSERVED: 'Observed', SCHEDULED: 'Scheduled', FORECAST: 'Forecast', ESTIMATED: 'Estimated',
  MISSING: 'Missing', AMBIGUOUS: 'Ambiguous',
}

export const KIND_MEANING: Record<ValueKind, string> = {
  OBSERVED: 'Measured, or in force, for a period that had ended or was current when retrieved.',
  SCHEDULED: 'Already decided and announced for a future period.',
  FORECAST: 'A prediction.',
  ESTIMATED: 'Inferred by the source instead of measured.',
  MISSING: 'The source reports the period without a value, or has withdrawn it, or we could not calculate one.',
  AMBIGUOUS: 'Several differing versions may have been current. The evidence does not settle which.',
}

export const GAP: Record<GapReason, string> = {
  NOT_STATED: 'Missing, the source gives no reason',
  UNAVAILABLE: 'Unavailable: the source says no value exists',
  SUPPRESSED: 'Suppressed: a value exists but is withheld',
  WITHDRAWN: 'Withdrawn: a value was published and then removed',
  INCOMPLETE_INPUTS: 'Not calculated by us: some of the inputs are missing',
  AMBIGUOUS: 'Ambiguous: several versions may have been current',
  NOT_CALCULATED: 'Not calculated: a value it needs is missing',
  ABSENT: 'Absent: we hold no record for these periods',
}

export const DERIVED = 'Calculated by the Observatório'

export const STAGE: Record<ReleaseStage, string> = { UNSPECIFIED: 'Not stated', PROVISIONAL: 'Provisional', FINAL: 'Final' }

/** One letter for tables, where a colour alone would not do. */
export const KIND_LETTER: Partial<Record<ValueKind, string>> = { ESTIMATED: 'e', FORECAST: 'f', SCHEDULED: 's' }

/** "Estimated, provisional", or null for an ordinary observed value. */
export function markText(kind: ValueKind, stage: ReleaseStage): string | null {
  const words = [
    kind === 'OBSERVED' || kind === 'MISSING' ? null : KIND[kind],
    stage === 'PROVISIONAL' ? 'Provisional' : null,
  ].filter((w) => w !== null)
  return words.length ? words.map((w, i) => (i ? w.toLowerCase() : w)).join(', ') : null
}

export function markLetters(kind: ValueKind, stage: ReleaseStage): string {
  return (KIND_LETTER[kind] ?? '') + (stage === 'PROVISIONAL' ? 'p' : '')
}

export const ORIGIN = {
  FIRST_RECORD: 'First record of this period.',
  SOURCE_CHANGE: 'The source served something different, read by the same version of our code. The publisher changed the figure, as a revision or a correction.',
  REINTERPRETATION: "The same file was read again by a newer version of our code: our reading changed, not the publisher's figure.",
  INPUT_CHANGE: 'We calculated it again by the same method, because an input was revised or the set of inputs changed.',
  METHOD_CHANGE: 'We calculated it by another method, or another version of it.',
  UNDETERMINED: 'Both the source data and our code differ, or the evidence is not enough to tell what changed.',
} as const

export const FRESHNESS = {
  UP_TO_DATE: 'Up to date', NOT_YET_DUE: 'Next release not yet due', UPSTREAM_DELAYED: 'Publisher is late',
  SYNC_REQUIRED: 'We need to fetch again', SYNC_FAILED: 'Our last fetch failed', READING_REJECTED: 'We refused what we read', UNKNOWN: 'Unknown',
} as const

export const BASIS = {
  ONLY_KNOWN_VERSION: 'No other version is known.',
  AUTHORITATIVE_ORDER: 'The source says this version replaced the others.',
  INFERRED_ORDER: 'It appears last in the evidence we have.',
  AMBIGUOUS: 'The evidence does not settle which version was current.',
} as const

export function knownFromText(date: string, basis: string | null): string {
  switch (basis) {
    case 'PUBLISHED': return `Public on ${date}, as shown by the source`
    case 'SOURCE_MODIFIED': return `Last modified by the source on ${date}`
    case 'RETRIEVED': return `First retrieved by us on ${date}. It may have been public earlier.`
    default: return `Known from ${date}; how we know is not recorded`
  }
}
