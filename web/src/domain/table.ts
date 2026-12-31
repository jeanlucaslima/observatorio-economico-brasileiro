import { periodLabel, toIso, type Period } from './calendar'
import type { PlottedPoint, Point, SeriesOrigin } from './types'

export interface TableRow extends Period {
  /** Aligned with the columns. Null where a series has no such period. */
  cells: (PlottedPoint | null)[]
}

/**
 * One row for every distinct period, latest first. A month and the quarter containing it are different
 * periods, so they get different rows instead of a match the data does not state.
 */
export function buildRows(columns: readonly (readonly PlottedPoint[])[], within: Period | null): TableRow[] {
  const rows = new Map<string, TableRow>()
  columns.forEach((points, column) => {
    for (const p of points) {
      if (within && (p.end < within.start || p.start > within.end)) continue
      const key = `${p.start} ${p.end}`
      let row = rows.get(key)
      if (!row) rows.set(key, row = { start: p.start, end: p.end, cells: columns.map(() => null) })
      row.cells[column] = p
    }
  })
  return [...rows.values()].sort((a, b) => b.start - a.start || b.end - a.end)
}

export interface CsvSeries {
  /** DERIVED if the recorded values are our own calculation. */
  origin: SeriesOrigin
  internalId: string
  title: string
  unit: string
  shownAs: string
  shownUnit: string
  /** Null for original values. */
  calculation: { formula: string; reference: string | null } | null
  /** The dates the values were asked for. Null for the latest. */
  asOf: string | null
  recordedBy: string | null
  recorded: readonly Point[]
  shown: readonly PlottedPoint[]
}

/** Tells Excel that the file is UTF-8. Other readers skip it. */
const BYTE_ORDER_MARK = '\uFEFF'

/** One line per series and period, with the recorded value untouched next to the calculated one. */
export function toCsv(series: readonly CsvSeries[]): string {
  const lines = [['series', 'title', 'period', 'period_start', 'period_end', 'recorded_value', 'recorded_unit', 'kind', 'stage',
    'missing_reason', 'known_from_usually_our_retrieval_date', 'shown_as', 'calculation', 'calculation_reference',
    'shown_value', 'shown_unit', 'shown_kind', 'shown_stage', 'as_of', 'recorded_by', 'recorded_value_origin']]
  for (const s of series) {
    const shown = new Map(s.shown.map((p) => [p.start, p]))
    for (const p of s.recorded) {
      const calculated = shown.get(p.start)
      const value = calculated?.value ?? null
      lines.push([s.internalId, s.title, periodLabel(p), toIso(p.start), toIso(p.end), p.text ?? '', s.unit, p.kind, p.stage,
        p.missingReason ?? '', p.knownFrom, s.shownAs, s.calculation?.formula ?? '', s.calculation?.reference ?? '',
        calculated?.text ?? (value === null ? '' : String(value)),
        s.shownUnit, value === null ? '' : calculated!.kind, value === null ? '' : calculated!.stage,
        s.asOf ?? '', s.recordedBy ?? '', s.origin])
    }
  }
  return `${BYTE_ORDER_MARK}${lines.map((l) => l.map(quote).join(',')).join('\r\n')}\r\n`
}

function quote(text: string): string {
  return /[",\r\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text
}
