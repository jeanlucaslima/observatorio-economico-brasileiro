import { useState } from 'react'
import { useHover } from '../app/hover'
import type { HistoryState } from '../app/useHistories'
import { DEFLATOR_ID, type SeriesView } from '../app/view'
import { REAL_LABEL, realUnavailable, sumLabel, sumUnavailable, type Adjust } from '../domain/adjust'
import { parseDay, periodLabel, toDay, toIso, type Day } from '../domain/calendar'
import { todayInBrazil } from '../domain/instant'
import { paneChoices, type PaneLayout } from '../domain/layout'
import { headline, readAt, shortText, valueText } from '../domain/readout'
import { choiceLabel, choiceOf, CHOICES, unavailable, type Choice, type Transform } from '../domain/transform'
import { COLOR_COUNT, internalId, type WorkspaceSeries } from '../domain/workspace'
import { FREQUENCY, FRESHNESS, markText } from '../domain/wording'
import { seriesColor } from './ChartArea'
import type { Freshness } from './Inspector'

interface Props {
  series: readonly WorkspaceSeries[]
  views: readonly SeriesView[]
  layout: readonly PaneLayout[]
  /** True if the evidence is restricted by dates the user chose. */
  pinned: boolean
  /** Only of the series whose facts were opened. Asking for all of them would cost too much. */
  freshness: ReadonlyMap<string, Freshness>
  histories: ReadonlyMap<string, HistoryState>
  inspected: string | null
  onChange(id: string, change: Partial<WorkspaceSeries>): void
  onChoose(id: string, choice: Choice): void
  onMove(id: string, by: -1 | 1): void
  onRemove(id: string): void
  onRetry(id: string): void
  onInspect(id: string): void
}

/** Legend, readout and controls of every series in the workspace. */
export function SeriesTable({ series, views, layout, pinned, freshness, histories, inspected, ...on }: Props) {
  const byId = new Map(views.map((v) => [v.entry.id, v]))
  return (
    <table className="series">
      <thead>
        <tr>
          <th><span className="hidden">Colour and visibility</span></th><th>Series</th><th>Value</th><th>Shown as</th><th>Pane</th>
          <th>Drawing</th><th><span className="hidden">Order and removal</span></th>
        </tr>
      </thead>
      <tbody>
        {series.map((entry, i) => {
          const view = byId.get(entry.id)
          const state = histories.get(entry.id)
          const title = view?.history.info.title ?? internalId(entry.id)
          return (
            <tr key={entry.id} className={entry.visible ? '' : 'off'} aria-current={inspected === entry.id || undefined}>
              <td className="look">
                <span className="number">{i + 1}</span>
                <ColorPicker value={entry.color} title={title} onPick={(color) => on.onChange(entry.id, { color })} />
                <input type="checkbox" checked={entry.visible} aria-label={`Show ${title}`} onChange={(e) => on.onChange(entry.id, { visible: e.target.checked })} />
              </td>
              <td className="name">
                <button type="button" className="link" onClick={() => on.onInspect(entry.id)}>{title}</button>
                {view && <small>{view.history.info.dataset.publisher}, {FREQUENCY[view.history.info.frequency].toLowerCase()}, {view.transformed.unit.label}</small>}
              </td>
              <td className="value">
                {view && <Value view={view} pinned={pinned} />}
                {view && entry.adjust.real && histories.get(DEFLATOR_ID)?.status === 'error' && (
                  <button type="button" onClick={() => on.onRetry(DEFLATOR_ID)}>Load the index again</button>
                )}
                {freshness.has(entry.id) && !['UP_TO_DATE', 'NOT_YET_DUE'].includes(freshness.get(entry.id)!) && (
                  <small>Freshness: {FRESHNESS[freshness.get(entry.id)!].toLowerCase()}</small>
                )}
                {state?.status === 'loading' && <span role="status">Loading</span>}
                {state?.status === 'error' && (
                  <span className="problem" role="alert">{state.message} <button type="button" onClick={() => on.onRetry(entry.id)}>Load again</button></span>
                )}
              </td>
              <td className="transform">
                {view && <TransformControls view={view} onChoose={(c) => on.onChoose(entry.id, c)} onChange={(transform) => on.onChange(entry.id, { transform })} onAdjust={(adjust) => on.onChange(entry.id, { adjust })} />}
              </td>
              <td className="pane">
                <select aria-label={`Pane of ${title}`} value={entry.pane} onChange={(e) => on.onChange(entry.id, { pane: Number(e.target.value) })}>
                  {paneChoices(series, layout, entry.id).map(({ value, label }) => <option key={value} value={value}>{label}</option>)}
                </select>
                <label title="Do not share a scale with series of the same unit">
                  <input type="checkbox" checked={entry.ownScale} onChange={(e) => on.onChange(entry.id, { ownScale: e.target.checked })} /> Own scale
                </label>
              </td>
              <td className="style">
                <select aria-label={`Drawing of ${title}`} value={entry.style} onChange={(e) => on.onChange(entry.id, { style: e.target.value as 'line' | 'steps' })}>
                  <option value="line">Line</option>
                  <option value="steps">Steps</option>
                </select>
              </td>
              <td className="order">
                <button type="button" disabled={i === 0} aria-label={`Move ${title} up`} onClick={() => on.onMove(entry.id, -1)}>↑</button>
                <button type="button" disabled={i === series.length - 1} aria-label={`Move ${title} down`} onClick={() => on.onMove(entry.id, 1)}>↓</button>
                <button type="button" aria-label={`Remove ${title}`} onClick={() => on.onRemove(entry.id)}>×</button>
              </td>
            </tr>
          )
        })}
      </tbody>
    </table>
  )
}

/** The value under the crosshair, or the latest one while there is no crosshair. */
function Value({ view, pinned }: { view: SeriesView; pinned: boolean }) {
  const hover = useHover()
  const { unit, problem } = view.transformed
  if (problem) return <span className="problem">{problem}</span>
  if (!view.history.points.length) return <span className="problem">Nothing recorded{pinned && ' under the chosen dates'}</span>
  if (!hover) {
    const shown = headline(view.transformed, view.path, toDay(todayInBrazil()))
    if (!shown) return <span>No values</span>
    const { point, when, notes } = shown
    const mark = markText(point.kind, point.stage)
    return (
      <>
        <b title={valueText(point) ?? undefined}>{shortText(point)}</b> {unit.symbol}
        <small>{periodLabel(point)}, {when}{mark && <em>{mark}</em>}{notes.map((n) => <em key={n}>{n}</em>)}</small>
      </>
    )
  }
  const r = readAt(view.transformed, view.path.gaps, view.history.info.frequency, hover.day)
  return <><b title={r.exact ?? undefined}>{r.value ?? '–'}</b> {r.value !== null && unit.symbol}<small>{r.period}{r.detail && <em>{r.detail}</em>}</small></>
}

function TransformControls({ view, onChoose, onChange, onAdjust }: {
  view: SeriesView; onChoose(c: Choice): void; onChange(t: Transform): void; onAdjust(a: Adjust): void
}) {
  const { info } = view.history
  const { adjust, transform } = view.entry
  const steps = [
    { key: 'real', label: REAL_LABEL, reason: realUnavailable(info) },
    { key: 'sum', label: sumLabel(info), reason: sumUnavailable(info) },
  ] as const
  const basis = transform.kind === 'percent' || transform.kind === 'difference' ? transform.basis : null
  const { calculation } = view.transformed
  const refused = CHOICES.map((c) => ({ choice: c, reason: unavailable(c, info, view.prepared) }))
  const reasons = new Set([...steps, ...refused].flatMap((r) => r.reason ?? []))
  return (
    <>
      {steps.map(({ key, label, reason }) => (
        // One that is already on can always be turned off.
        <label key={key} title={reason ?? undefined}>
          <input
            type="checkbox" aria-label={`${label}, ${info.title}`} checked={adjust[key]} disabled={reason !== null && !adjust[key]}
            onChange={(e) => onAdjust({ ...adjust, [key]: e.target.checked })}
          /> {label}
        </label>
      ))}
      <select aria-label={`Calculation for ${info.title}`} value={choiceOf(transform)} onChange={(e) => onChoose(e.target.value as Choice)}>
        {refused.map(({ choice, reason }) => (
          <option key={choice} value={choice} disabled={reason !== null}>{choiceLabel(choice, info)}{reason ? ' (not meaningful)' : ''}</option>
        ))}
      </select>
      {reasons.size > 0 && (
        <details className="why">
          <summary>Why some are off</summary>
          {[...reasons].map((r) => <p key={r}>{r}</p>)}
        </details>
      )}
      {transform.kind === 'rebase' && (
        <label>Reference <DateInput value={transform.reference} label={`Reference date for ${info.title}`} onCommit={(reference) => onChange({ kind: 'rebase', reference })} /></label>
      )}
      {basis?.type === 'interval' && (transform.kind === 'percent' || transform.kind === 'difference') && (
        <span className="interval">
          <DateInput value={basis.from} label={`Interval start for ${info.title}`} onCommit={(from) => onChange({ kind: transform.kind, basis: { ...basis, from } })} /> to{' '}
          <DateInput value={basis.to} label={`Interval end for ${info.title}`} onCommit={(to) => onChange({ kind: transform.kind, basis: { ...basis, to } })} />
        </span>
      )}
      {calculation && (
        <small className="formula">
          Calculated for display, not a recorded value: {calculation.formula}.{calculation.reference && ` Reference: ${calculation.reference}.`}
        </small>
      )}
    </>
  )
}

/** Commits only real dates, so typing a year digit by digit changes nothing until it is complete. */
export function DateInput({ value, label, onCommit }: { value: Day; label: string; onCommit(day: Day): void }) {
  const [draft, setDraft] = useState<string | null>(null)
  const commit = () => {
    const day = draft === null ? null : parseDay(draft)
    if (day !== null && day !== value && day > -40_000 && day < 80_000) onCommit(day)
    setDraft(null)
  }
  return (
    <input
      type="date" aria-label={label} value={draft ?? toIso(value)} onChange={(e) => setDraft(e.target.value)} onBlur={commit}
      onKeyDown={(e) => { if (e.key === 'Enter') commit() }}
    />
  )
}

const COLOR_NAMES = ['Blue', 'Orange', 'Aqua', 'Yellow', 'Magenta', 'Green', 'Violet', 'Red', 'Ink']

function ColorPicker({ value, title, onPick }: { value: number; title: string; onPick(color: number): void }) {
  const [open, setOpen] = useState(false)
  return (
    <span className="colors" onKeyDown={(e) => { if (e.key === 'Escape') setOpen(false) }}>
      <button type="button" className="dot" style={{ background: seriesColor(value) }} aria-expanded={open} aria-label={`Colour of ${title}: ${COLOR_NAMES[value]}`} onClick={() => setOpen(!open)} />
      {open && (
        <span className="palette" role="group" aria-label="Colours">
          {Array.from({ length: COLOR_COUNT }, (_, c) => (
            <button key={c} type="button" className="dot" style={{ background: seriesColor(c) }} aria-label={COLOR_NAMES[c]} aria-pressed={c === value} onClick={() => { onPick(c); setOpen(false) }} />
          ))}
        </span>
      )}
    </span>
  )
}
