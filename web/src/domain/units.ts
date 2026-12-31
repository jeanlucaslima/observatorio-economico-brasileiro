import type { SeriesInfo } from './types'
import { FREQUENCY } from './wording'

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
  /** What to say when different indicators share this unit, or null if the unit says all there is to say. */
  caution: string | null
}

const DIFFERENT = 'same unit, different things measured'
const PRICES = `${DIFFERENT}, some possibly at current and others at constant prices`

/** Time a published change covers. A month's change and a year's change are not on one scale, though both are percent. */
function publishedChange({ transformation, frequency }: SeriesInfo): { key: string; words: string } | null {
  switch (transformation) {
    case 'NONE': return null
    case 'CHANGE_ON_PREVIOUS_PERIOD':
      return { key: `previous:${frequency}`, words: `change on the previous period (${FREQUENCY[frequency].toLowerCase()})` }
    case 'CHANGE_OVER_12_MONTHS': return { key: 'year', words: 'change over 12 months' }
    case 'CHANGE_YEAR_TO_DATE': return { key: 'year-to-date', words: 'year-to-date change' }
  }
}

export function originalUnit(series: SeriesInfo): DisplayUnit {
  const { code, name, symbol } = series.unit
  // "Index, base as defined by the source" names no base, so two of them are comparable only within an indicator.
  const own = code === 'index' || code === 'ratio' ? `:${series.indicator.id}` : ''
  const change = publishedChange(series)
  return {
    key: `unit:${code}${own}${change ? `:${change.key}` : ''}`,
    label: change ? `${name}, ${change.words}` : name,
    symbol,
    caution: cautionFor(code),
  }
}

function cautionFor(code: string): string | null {
  if (/^(brl|usd|eur)(-(thousand|million|billion))?$/.test(code)) return PRICES
  const vague = code === 'percent' || code === 'count' || code === 'ratio' || FRACTIONS.has(code)
  return vague || /^(index|brl|usd|eur)(-|$)/.test(code) ? DIFFERENT : null
}
