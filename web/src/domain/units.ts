import type { SeriesInfo } from './types'

/**
 * - `rate`: already a percentage. Differences are percentage points; percent changes are not offered.
 * - `fraction`: a share written as 0.54. Differences are percentage points after multiplying by 100.
 * - `level`: anything else, including indices.
 */
export type UnitNature = 'rate' | 'fraction' | 'level'

const RATES = new Set(['percent', 'percent-per-year', 'percent-per-month', 'percent-per-day', 'percentage-points'])
const FRACTIONS = new Set(['fraction-of-gdp', 'fraction-of-total'])

export function unitNature(code: string): UnitNature {
  if (RATES.has(code)) return 'rate'
  if (FRACTIONS.has(code)) return 'fraction'
  return 'level'
}

/** What an axis measures. Series share an axis only if their keys are equal. */
export interface DisplayUnit {
  key: string
  label: string
  symbol: string
  /** True if the unit does not say what it counts or what it is a share of. */
  generic: boolean
}

export const PERCENT: DisplayUnit = { key: 'unit:percent', label: 'Percent', symbol: '%', generic: true }
export const PERCENTAGE_POINTS: DisplayUnit = {
  key: 'unit:percentage-points', label: 'Percentage points', symbol: 'p.p.', generic: false,
}

export function originalUnit(series: SeriesInfo): DisplayUnit {
  const { code, name, symbol } = series.unit
  if (code === 'percent') return PERCENT
  if (code === 'percentage-points') return PERCENTAGE_POINTS
  // "Index, base as defined by the source" names no base, so two of them are comparable only within an indicator.
  if (code === 'index' || code === 'ratio') {
    return { key: `unit:${code}:${series.indicator.id}`, label: name, symbol, generic: true }
  }
  return { key: `unit:${code}`, label: name, symbol, generic: FRACTIONS.has(code) || code === 'count' }
}
