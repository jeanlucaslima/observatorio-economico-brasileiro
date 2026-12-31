import { useMemo, useRef, useState } from 'react'
import type { Evidence } from '../api/series'
import type { SeriesView } from '../app/view'
import { shownAs } from '../domain/adjust'
import { periodLabel, type Day } from '../domain/calendar'
import { noValueText, valueText } from '../domain/readout'
import { buildRows, toCsv } from '../domain/table'
import { choiceLabel, choiceOf } from '../domain/transform'
import type { PlottedPoint } from '../domain/types'
import { originalUnit } from '../domain/units'
import { internalId } from '../domain/workspace'
import { markLetters, markText } from '../domain/wording'
import { Swatch } from './ChartArea'

const ROW = 26

interface Props {
  views: readonly SeriesView[]
  range: { from: Day; to: Day } | null
  evidence: Evidence
  onInspect(id: string, day: Day): void
}

export function DataTable({ views, range, evidence, onInspect }: Props) {
  const [onlyRange, setOnlyRange] = useState(true)
  const [top, setTop] = useState(0)
  const [height, setHeight] = useState(400)
  const scroller = useRef<HTMLDivElement>(null)
  const shown = useMemo(() => views.filter((v) => v.entry.visible), [views])
  const within = onlyRange && range ? { start: range.from, end: range.to } : null
  const rows = useMemo(() => buildRows(shown.map((v) => v.transformed.points), within),
    [shown, within?.start, within?.end])
  if (!shown.length) return <p className="empty">Add a series or show a hidden one to see its values here.</p>
  const first = Math.max(0, Math.floor(top / ROW) - 10)
  const visible = rows.slice(first, first + Math.ceil(height / ROW) + 20)
  const mixed = new Set(shown.map((v) => v.history.info.frequency)).size > 1

  const download = () => {
    const csv = toCsv(shown.map((v) => ({
      internalId: internalId(v.entry.id), title: v.history.info.title, origin: v.history.info.origin, unit: originalUnit(v.history.info).label,
      shownAs: shownAs(v.entry.adjust, v.history.info, choiceLabel(choiceOf(v.entry.transform), v.history.info), v.entry.transform.kind === 'original'), shownUnit: v.transformed.unit.label,
      calculation: v.transformed.calculation, recorded: v.history.points, shown: v.transformed.points,
      asOf: evidence.asOf, recordedBy: v.history.recordedBy,
    })))
    const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }))
    const link = Object.assign(document.createElement('a'), { href: url, download: 'observatorio.csv' })
    link.click()
    URL.revokeObjectURL(url)
  }

  return (
    <div className="data">
      <div className="data-bar">
        <span>{rows.length.toLocaleString('en-US')} periods, latest first</span>
        <label><input type="checkbox" checked={onlyRange} onChange={(e) => setOnlyRange(e.target.checked)} /> Only the visible range</label>
        <button type="button" onClick={download}>Download complete histories as CSV</button>
        <span className="note">
          e estimated, f forecast, s scheduled, p provisional.{mixed && ' Each period has its own row: months are not matched to quarters or days.'}
        </span>
      </div>
      <div
        className="data-scroll" ref={scroller} tabIndex={0} role="region" aria-label="Observations"
        onScroll={(e) => { setTop(e.currentTarget.scrollTop); setHeight(e.currentTarget.clientHeight) }}
      >
        <table aria-rowcount={rows.length + 1}>
          <thead>
            <tr>
              <th>Period</th>
              {shown.map((v) => (
                <th key={v.entry.id} title={v.history.info.title}><Swatch view={v} />{v.history.info.title}<small>{v.transformed.unit.label}</small>{v.transformed.calculation && <small title={v.transformed.calculation.formula}>Calculated{v.transformed.calculation.reference && `. Reference: ${v.transformed.calculation.reference}`}</small>}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {first > 0 && <tr style={{ height: first * ROW }} aria-hidden><td colSpan={shown.length + 1} /></tr>}
            {visible.map((row, i) => (
              <tr key={`${row.start} ${row.end}`} aria-rowindex={first + i + 2}>
                <th scope="row">{periodLabel(row)}</th>
                {row.cells.map((p, c) => (
                  <td key={c}>{p && <Cell point={p} onInspect={() => onInspect(shown[c]!.entry.id, p.start)} />}</td>
                ))}
              </tr>
            ))}
            {first + visible.length < rows.length && (
              <tr style={{ height: (rows.length - first - visible.length) * ROW }} aria-hidden><td colSpan={shown.length + 1} /></tr>
            )}
          </tbody>
        </table>
      </div>
    </div>
  )
}

function Cell({ point, onInspect }: { point: PlottedPoint; onInspect(): void }) {
  const value = valueText(point)
  const letters = value === null ? '' : markLetters(point.kind, point.stage)
  const why = value === null ? noValueText(point) : markText(point.kind, point.stage)
  return (
    <button type="button" onClick={onInspect} title={why ?? undefined}>
      {value ?? <em>{(point.missingReason ?? (point.note ? 'not calculated' : point.kind)).toLowerCase().replaceAll('_', ' ')}</em>}
      <sup>{letters}</sup>
    </button>
  )
}
