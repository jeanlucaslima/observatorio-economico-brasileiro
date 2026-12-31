import type { Day } from './calendar'

export type Frequency =
  | 'HOURLY' | 'DAILY' | 'BUSINESS_DAILY' | 'WEEKLY' | 'MONTHLY' | 'QUARTERLY' | 'YEARLY' | 'IRREGULAR'

export type Transformation =
  | 'NONE' | 'CHANGE_ON_PREVIOUS_PERIOD' | 'CHANGE_OVER_12_MONTHS' | 'CHANGE_YEAR_TO_DATE'

export type ValueKind = 'OBSERVED' | 'SCHEDULED' | 'FORECAST' | 'ESTIMATED' | 'MISSING' | 'AMBIGUOUS'
export type ReleaseStage = 'UNSPECIFIED' | 'PROVISIONAL' | 'FINAL'
export type MissingReason = 'NOT_STATED' | 'UNAVAILABLE' | 'SUPPRESSED' | 'WITHDRAWN' | 'INCOMPLETE_INPUTS'
/** Whether the publisher states a series, or the Observatório calculates it. */
export type SeriesOrigin = 'STATED' | 'DERIVED'

export interface Unit {
  code: string
  name: string
  symbol: string
}

export interface Dimension {
  dimension: string
  scheme: string
  code: string
  label: string
}

export interface SeriesInfo {
  id: string
  externalCode: string
  title: string
  origin: SeriesOrigin
  frequency: Frequency
  transformation: Transformation
  unit: Unit
  dimensions: Dimension[]
  indicator: { id: string; code: string; name: string; producer: string | null }
  dataset: { id: string; code: string; title: string; publisher: string | null }
}

/** One recorded period. `text` is the value exactly as the server sent it; `value` is only for drawing. */
export interface Point {
  start: Day
  end: Day
  text: string | null
  value: number | null
  kind: ValueKind
  stage: ReleaseStage
  missingReason: MissingReason | null
  knownFrom: string
  revisionCount: number
  /** Only after an adjustment: why it gives no value here. */
  note?: string
}

/** One period as displayed, original or calculated. */
export interface PlottedPoint {
  start: Day
  end: Day
  value: number | null
  kind: ValueKind
  stage: ReleaseStage
  missingReason: MissingReason | null
  /** Why a calculation gives no value here. Null for original values. */
  note: string | null
  /** The recorded value's own text. Null for calculated values. */
  text: string | null
}
