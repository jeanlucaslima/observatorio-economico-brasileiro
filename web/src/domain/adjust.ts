import { addMonths, indexStartingAt, nextStart, parts, periodLabel, type Day } from './calendar'
import { applyTransform, leastCertain, leastFinal, type Transform, type Transformed } from './transform'
import type { Point, SeriesInfo } from './types'
import { originalUnit, unitNature } from './units'

/** What is done to the values before the transform: first `real`, then `sum`. */
export interface Adjust {
  /** Sum of the last 12 months or 4 quarters. */
  sum: boolean
  /** At the prices of the last month the IPCA index is held for. */
  real: boolean
}

export const UNADJUSTED: Adjust = { sum: false, real: false }

/** IPCA, monthly index, December 1993 = 100. */
export const DEFLATOR = 'ibge-sidra-1737-2266'

const MONTHS_IN: Partial<Record<SeriesInfo['frequency'], number>> = { MONTHLY: 1, QUARTERLY: 3, YEARLY: 12 }

/** The record has no field for "already real", so the names are all there is to go by. */
const REAL = /\breal\b|\b(at|in|em|a) [^,\n]*\b(prices|preços)|constant|deflat|deflac/i
const NOT_REAL = /\breal estate\b|\b(current|market|basic) prices\b|\bpreços (correntes|de mercado|básicos)/gi
/** Values that already cover several periods. */
const ACCUMULATED = /\b(accumulated|cumulative|acumulad[oa]s?|year[- ]to[- ]date|since the|moving)\b/i

/** Units of things that can be added up over time. Units that only stocks have in the catalog are left out. */
const SUMMABLE = new Set([
  'count', 'thousand-count', 'people', 'companies', 'benefits', 'head', 'thousand-dozens', 'mwh', 'kg',
  'thousand-tonnes', 'thousand-litres', 'cubic-metres', 'thousand-cubic-metres',
])
const MONEY = /^(brl|usd|eur)(-(thousand|million|billion))?(-1995|-latest-(month|year)-prices)?$/

export const REAL_LABEL = 'Adjusted for inflation (IPCA)'

export function sumLabel({ frequency }: SeriesInfo): string {
  return `Sum of the last ${frequency === 'QUARTERLY' ? '4 quarters' : '12 months'} (flows only)`
}

/** Why `real` makes no sense for this series, or null if it does. */
export function realUnavailable(series: SeriesInfo): string | null {
  const names = `${series.title}\n${series.indicator.name}`
  if (!/^brl(-(thousand|million|billion))?$/.test(series.unit.code) || series.transformation !== 'NONE') {
    return 'Only amounts in reais at current prices can be adjusted for inflation.'
  }
  if (REAL.test(names.replace(NOT_REAL, ''))) return 'By its name the series is already adjusted for inflation.'
  if (ACCUMULATED.test(names)) return 'Each value covers several periods, so no single price index belongs to it.'
  if (!MONTHS_IN[series.frequency]) {
    return 'The IPCA index is monthly. Only monthly, quarterly and yearly amounts can be adjusted for inflation.'
  }
  return null
}

/** Why `sum` makes no sense for this series, or null if it may. Nothing recorded tells flows from stocks. */
export function sumUnavailable(series: SeriesInfo): string | null {
  if (series.frequency !== 'MONTHLY' && series.frequency !== 'QUARTERLY') {
    return 'Only monthly and quarterly values are summed over a year.'
  }
  const { code } = series.unit
  if (series.transformation !== 'NONE' || unitNature(code) !== 'level' || !(SUMMABLE.has(code) || MONEY.test(code))) {
    return 'Only amounts and counts can be summed, not indices, rates, shares, prices or changes.'
  }
  if (ACCUMULATED.test(`${series.title}\n${series.indicator.name}`)) {
    return 'Each value covers several periods already, so a sum would count some of them twice.'
  }
  return null
}

/** Describes both steps for the CSV file, for example "Adjusted for inflation (IPCA), then …". */
export function shownAs(adjust: Adjust, series: SeriesInfo, transform: string, original: boolean): string {
  const steps = [adjust.real && REAL_LABEL, adjust.sum && sumLabel(series)].filter((s) => s !== false)
  return [...steps, ...(original && steps.length ? [] : [transform])].join(', then ')
}

/** The monthly index, why it is not there, or null while nothing needs it. */
export type Deflator = { points: readonly Point[]; problem: null } | { points: null; problem: string } | null

export interface Adjusted {
  /** What the transform was applied to. Without a value and with a note where the adjustment gives none. */
  prepared: readonly Point[]
  transformed: Transformed
}

/** `real`, then `sum`, then `transform`. The unit, formula and reference describe all of it. */
export function applyAdjusted(
  series: SeriesInfo, points: readonly Point[], adjust: Adjust, deflator: Deflator, transform: Transform,
): Adjusted {
  if (!adjust.real && !adjust.sum) return { prepared: points, transformed: applyTransform(series, points, transform) }
  const failed = (problem: string): Adjusted => ({
    prepared: [], transformed: { points: [], unit: originalUnit(series), calculation: null, problem, outside: null },
  })
  const reason = (adjust.real ? realUnavailable(series) : null) ?? (adjust.sum ? sumUnavailable(series) : null)
  if (reason) return failed(reason)

  const steps: string[] = []
  const references: string[] = []
  let prepared = points
  let key = ''
  let label = ''
  if (adjust.real) {
    if (!deflator?.points) return failed(deflator?.problem ?? 'The IPCA index is not loaded.')
    const base = deflator.points.findLast(hasIndex)
    if (!base) return failed('No IPCA index is held under the chosen dates, so nothing can be adjusted for inflation.')
    const months = MONTHS_IN[series.frequency]!
    const month = monthName(base.start)
    prepared = points.map((p) => deflate(p, deflator.points, base, months))
    steps.push(`value × IPCA index of ${month} ÷ ${months === 1 ? 'IPCA index of the same month' : `mean IPCA index of the ${months} months of the period`}`)
    references.push(`prices of ${month}, by the IPCA index ${DEFLATOR}`)
    key += `:prices:${base.start}`
    label += `, at prices of ${month}`
  }
  if (adjust.sum) {
    const [count, noun] = series.frequency === 'QUARTERLY' ? [4, 'quarters'] as const : [12, 'months'] as const
    prepared = prepared.map((_, i) => sumUpTo(prepared, i, count, noun, series.frequency))
    steps.push(`sum of the ${count} ${noun} up to and including the period`)
    key += `:sum:${count}`
    label += `, sum of ${count} ${noun}`
  }

  const result = applyTransform(series, prepared, transform)
  if (transform.kind !== 'original') {
    if (!result.calculation) return { prepared, transformed: result }
    steps.push(result.calculation.formula)
    if (result.calculation.reference) references.push(result.calculation.reference)
  }
  const nothing = points.length > 0 && prepared.every((p) => p.value === null)
  return {
    prepared,
    transformed: {
      ...result,
      unit: {
        ...result.unit, key: result.unit.key + key, label: result.unit.label + label,
        // At one month's prices, "some possibly at constant prices" is no longer in doubt.
        caution: result.unit.caution && adjust.real ? 'same unit, different things measured' : result.unit.caution,
      },
      calculation: { formula: steps.join('; then '), reference: references.join('; ') || null },
      problem: nothing ? `No period has everything the calculation needs.${latestNote(prepared)}` : result.problem,
    },
  }
}

function latestNote(points: readonly Point[]): string {
  const last = points.findLast((p) => p.note)
  return last ? ` ${periodLabel(last)}: ${last.note}.` : ''
}

function hasIndex(p: Point): p is Point & { value: number } {
  return p.value !== null && p.value > 0
}

function deflate(p: Point, index: readonly Point[], base: Point & { value: number }, months: number): Point {
  if (p.value === null) return p
  if (p.end !== addMonths(p.start, months)! - 1) return without(p, 'the period is not a calendar month, quarter or year')
  const used: Point[] = [base]
  let sum = 0
  for (let m = 0; m < months; m++) {
    const start = addMonths(p.start, m)!
    const of = index[indexStartingAt(index, start)]
    if (!of || !hasIndex(of)) return without(p, `no IPCA index for ${monthName(start)}`)
    used.push(of)
    sum += of.value
  }
  return calculated(p, p.value * base.value / (sum / months), used)
}

function sumUpTo(
  points: readonly Point[], i: number, count: number, noun: string, frequency: SeriesInfo['frequency'],
): Point {
  const p = points[i]!
  if (p.value === null) return p
  const months = MONTHS_IN[frequency]!
  const used: Point[] = []
  let sum = 0
  for (let back = count - 1; back >= 0; back--) {
    const start = addMonths(p.start, -back * months)
    const of = start === null ? undefined : points[indexStartingAt(points, start)]
    if (!of) return without(p, `one of the ${count} ${noun} is not recorded`)
    // Moving quarters recorded every month overlap, so a sum of them would count months twice.
    if (nextStart(frequency, of.start) !== of.end + 1) return without(p, `the periods are not calendar ${noun}`)
    if (of.value === null) return without(p, `no value in ${periodLabel(of)}, one of the ${count} ${noun}`)
    used.push(of)
    sum += of.value
  }
  return calculated(p, sum, used)
}

function without(p: Point, note: string): Point {
  return { ...p, value: null, text: null, note }
}

/** No more certain than the least certain of the values used. */
function calculated(p: Point, value: number, used: readonly Point[]): Point {
  return {
    ...p, value, text: null,
    kind: used.reduce((kind, u) => leastCertain(kind, u.kind), p.kind),
    stage: used.reduce((stage, u) => leastFinal(stage, u.stage), p.stage),
  }
}

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December']

function monthName(day: Day): string {
  const { year, month } = parts(day)
  return `${MONTHS[month]} ${year}`
}
